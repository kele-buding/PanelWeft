package org.panelweft.persistence;

import org.sqlite.SQLiteErrorCode;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.panelweft.persistence.StorageException.Reason.*;

/** Serializes changes of ownership while allowing the old project to stay open during handover. */
public final class SqliteProjectStorage implements ProjectStorage, ProjectTransactions, AutoCloseable {
    private final ProjectDatabase database;
    private final Map<UUID, OpenProject> projects = new ConcurrentHashMap<>();
    private final ExecutorService lifecycle = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("project-lifecycle").factory());

    public SqliteProjectStorage(List<Migration> migrations) {
        this(migrations, versions -> {});
    }

    /** The domain modules validate their existing snapshots before any upgrade runs. */
    public SqliteProjectStorage(List<Migration> migrations, Consumer<Map<String, Integer>> verifyExisting) {
        database = new ProjectDatabase(migrations, verifyExisting);
    }

    public static Sql sql() {
        return Sql.current();
    }

    /** Probe a candidate's identity and creation evidence without creating or migrating a database. */
    public static <T> T inspect(Path directory, Supplier<T> work) {
        return checked(() -> {
            try (var db = ProjectDatabase.connect(ProjectDirectory.checkedDatabase(directory), true)) {
                return Sql.transaction(db, false, () -> {
                    ProjectDatabase.validate(db, null);
                    return work.get();
                }, value -> false);
            }
        });
    }

    /** Only an existing, still empty, exclusively locked target can disprove an INDEXED creation. */
    public static void withEmptyDirectory(Path directory, Runnable recovery) {
        checked(() -> {
            try (var ignored = ProjectDirectory.acquire(directory, true, false)) {
                recovery.run();
            }
            return null;
        });
    }

    public CompletionStage<Void> create(UUID project, Path directory, Runnable entering, Runnable initialize) {
        return schedule(() -> {
            requireAvailable(project);
            boolean committed = false;
            try (var dir = ProjectDirectory.acquire(directory, true, true)) {
                entering.run();
                dir.initialize();
                try (var db = ProjectDatabase.connect(dir.database(), false)) {
                    database.create(db, dir, project, initialize);
                    committed = true;
                    ProjectDatabase.checkpoint(db);
                }
            } catch (IOException | SQLException | RuntimeException e) {
                if (committed) {
                    throw new StorageException(COMMIT_UNKNOWN);
                }
                throw e;
            }
            return null;
        });
    }

    @Override
    public CompletionStage<Void> openExclusive(UUID project, Path directory) {
        return schedule(() -> {
            requireAvailable(project);
            var dir = ProjectDirectory.acquire(directory, false, false);
            try {
                database.check(dir, project, false);
                projects.put(project, new OpenProject(dir));
            } catch (SQLException | RuntimeException e) {
                dir.close();
                throw e;
            }
            return null;
        });
    }

    private void requireAvailable(UUID project) {
        if (projects.containsKey(project)) {
            throw new StorageException(BUSY);
        }
    }

    @Override
    public CompletionStage<Void> migrate(UUID project) {
        return schedule(() -> {
            OpenProject opened = requireOpen(project);
            try {
                opened.prepare(database, project);
            } catch (IOException | SQLException | RuntimeException e) {
                projects.remove(project);
                opened.close();
                throw e;
            }
            return null;
        });
    }

    public void bind(UUID project, UUID session) {
        requireOpen(project).bind(session);
    }

    /** Recheck an interrupted session. The caller must gate new requests through domain recovery. */
    public CompletionStage<Void> refresh(UUID project, UUID session) {
        return schedule(() -> {
            requireOpen(project).refresh(database, project, session);
            return null;
        });
    }

    private OpenProject requireOpen(UUID project) {
        OpenProject opened = projects.get(project);
        if (opened == null) {
            throw new StorageException(SESSION_INVALID);
        }
        return opened;
    }

    @Override
    public <T> CompletionStage<T> read(UUID project, UUID session, Supplier<T> work) {
        return submit(project, session, false, work, value -> false);
    }

    @Override
    public <T> CompletionStage<T> write(UUID project, UUID session, Supplier<T> work, Predicate<T> commitIf) {
        return submit(project, session, true, work, commitIf);
    }

    private <T> CompletionStage<T> submit(UUID project, UUID session, boolean write, Supplier<T> work,
                                           Predicate<T> commitIf) {
        OpenProject opened = projects.get(project);
        if (opened == null || lifecycle.isShutdown() || Sql.inTransaction()) {
            return CompletableFuture.failedFuture(new StorageException(SESSION_INVALID));
        }
        return opened.submit(session, write, work, commitIf);
    }

    @Override
    public CompletionStage<Void> close(UUID project) {
        return schedule(() -> {
            OpenProject opened = projects.get(project);
            if (opened != null) {
                opened.checkpoint();
                projects.remove(project);
                opened.close();
            }
            return null;
        });
    }

    @Override
    public void close() {
        if (Sql.inTransaction()) {
            throw new IllegalStateException("cannot close from transaction");
        }
        lifecycle.close();
        StorageException failure = null;
        for (OpenProject opened : projects.values()) {
            try (opened) {
                opened.checkpoint();
            } catch (IOException | SQLException | StorageException e) {
                failure = new StorageException(PERSISTENCE_ERROR);
            }
        }
        projects.clear();
        if (failure != null) {
            throw failure;
        }
    }

    private CompletionStage<Void> schedule(StorageWork<Void> action) {
        if (Sql.inTransaction()) {
            return CompletableFuture.failedFuture(new StorageException(SESSION_INVALID));
        }
        try {
            return dispatch(() -> checked(action), lifecycle);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(new StorageException(SESSION_INVALID));
        }
    }

    static <T> CompletionStage<T> dispatch(Supplier<T> task, Executor pool) {
        // A continuation may close the project. It must not run on the very worker it drains.
        return CompletableFuture.supplyAsync(task, pool).whenCompleteAsync((result, error) -> {});
    }

    @FunctionalInterface
    private interface StorageWork<T> {
        T run() throws IOException, SQLException;
    }

    private static <T> T checked(StorageWork<T> work) {
        try {
            return work.run();
        } catch (AccessDeniedException | SecurityException e) {
            throw new StorageException(FORBIDDEN);
        } catch (NoSuchFileException e) {
            throw new StorageException(INVALID_PROJECT);
        } catch (SQLException e) {
            throw new StorageException(switch (SQLiteErrorCode.getErrorCode(e.getErrorCode() & 0xff)) {
                case SQLITE_NOTADB, SQLITE_CORRUPT -> INVALID_PROJECT;
                case SQLITE_BUSY, SQLITE_LOCKED -> BUSY;
                case SQLITE_READONLY, SQLITE_PERM, SQLITE_AUTH -> FORBIDDEN;
                default -> PERSISTENCE_ERROR;
            });
        } catch (IOException e) {
            throw new StorageException(PERSISTENCE_ERROR);
        }
    }
}

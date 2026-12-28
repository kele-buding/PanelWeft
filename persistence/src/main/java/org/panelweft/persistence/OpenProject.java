package org.panelweft.persistence;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.panelweft.persistence.StorageException.Reason.*;

/** Per-project resources are acquired before publishing the new session. */
final class OpenProject implements AutoCloseable {
    private final ProjectDirectory directory;
    private final ExecutorService reads = workers("project-read-", 2);
    private final ExecutorService writes = workers("project-write-", 1);
    private final BlockingQueue<Connection> readers = new ArrayBlockingQueue<>(2);
    private final ReentrantReadWriteLock transactions = new ReentrantReadWriteLock();
    private Connection writer;
    private volatile UUID session;
    private volatile boolean stopped;
    private volatile long generation;

    OpenProject(ProjectDirectory directory) {
        this.directory = directory;
    }

    private static ExecutorService workers(String prefix, int size) {
        return new ThreadPoolExecutor(size, size, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(128),
                Thread.ofPlatform().daemon().name(prefix, 0).factory());
    }

    synchronized void prepare(ProjectDatabase database, UUID project) throws IOException, SQLException {
        if (writer == null) {
            database.migrate(directory, project);
            connect();
        }
    }

    private void connect() throws SQLException {
        directory.verify();
        writer = ProjectDatabase.connect(directory.database(), false);
        ProjectDatabase.wal(writer);
        readers.add(ProjectDatabase.connect(directory.database(), true));
        readers.add(ProjectDatabase.connect(directory.database(), true));
    }

    synchronized void bind(UUID id) {
        if (stopped || writer == null || session != null) {
            throw new StorageException(SESSION_INVALID);
        }
        session = Objects.requireNonNull(id);
    }

    private void validate(UUID id, long submitted) {
        if (stopped || id == null || !id.equals(session) || submitted != generation) {
            throw new StorageException(SESSION_INVALID);
        }
    }

    <T> CompletionStage<T> submit(UUID id, boolean write, Supplier<T> work, Predicate<T> commitIf) {
        long submitted = generation;
        try {
            validate(id, submitted);
            return SqliteProjectStorage.dispatch(() -> {
                transactions.readLock().lock();
                try {
                    validate(id, submitted);
                    verifyDirectory();
                    return execute(write, work, value -> {
                        boolean commit = commitIf.test(value);
                        validate(id, submitted);
                        verifyDirectory();
                        return commit;
                    });
                } finally {
                    transactions.readLock().unlock();
                }
            }, write ? writes : reads);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(new StorageException(stopped ? SESSION_INVALID : BUSY));
        } catch (StorageException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private void verifyDirectory() {
        try {
            directory.verify();
        } catch (StorageException e) {
            stopped = true;
            throw e;
        }
    }

    private <T> T execute(boolean write, Supplier<T> work, Predicate<T> commitIf) {
        Connection db = write ? writer : readers.remove();
        try {
            return Sql.transaction(db, write, work, commitIf);
        } catch (StorageException e) {
            if (e.reason() == COMMIT_UNKNOWN) {
                stopped = true;
            }
            throw e;
        } finally {
            if (!write) readers.add(db);
        }
    }

    /** Discard uncertain connections and invalidate all queued work without releasing the project lock. */
    void refresh(ProjectDatabase database, UUID project, UUID id) throws SQLException {
        if (id == null || !id.equals(session)) {
            throw new StorageException(SESSION_INVALID);
        }
        stopped = true;
        generation++;
        transactions.writeLock().lock();
        try {
            disconnect();
            directory.verify();
            database.check(directory, project, true);
            connect();
            stopped = false;
        } finally {
            transactions.writeLock().unlock();
        }
    }

    /** A busy checkpoint must not invalidate the session that the application still owns. */
    void checkpoint() throws SQLException {
        boolean wasStopped = stopped;
        stopped = true;
        transactions.writeLock().lock();
        try {
            if (writer != null && !writer.isClosed()) {
                ProjectDatabase.checkpoint(writer);
            }
        } catch (RuntimeException | SQLException e) {
            stopped = wasStopped;
            throw e;
        } finally {
            transactions.writeLock().unlock();
        }
    }

    private void disconnect() throws SQLException {
        try (var db = writer) {
            writer = null;
            SQLException failure = null;
            for (Connection reader; (reader = readers.poll()) != null;) {
                try {
                    reader.close();
                } catch (SQLException e) {
                    failure = e;
                }
            }
            if (failure != null) throw failure;
        }
    }

    @Override
    public void close() throws IOException, SQLException {
        stopped = true;
        writes.close();
        reads.close();
        try (directory) {
            disconnect();
        }
    }
}

package org.panelweft.app;

import java.awt.Desktop;
import java.io.*;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.nio.channels.Channels;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.function.Consumer;
import org.panelweft.api.*;
import org.panelweft.generation.workspace.ServicePreferences;
import org.panelweft.app.OutputFiles.Evidence;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;
import static org.panelweft.app.OutputFiles.*;

/** App-owned output grants. The renderer receives an existing, empty temporary file, never a directory grant. */
final class OutputPlatform implements ServicePreferences, AutoCloseable {
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("panelweft-output").factory());
    private final ServiceProfiles services;
    private final Supplier<Optional<Context>> active;
    private final Path journal;
    private final Map<UUID, Grant> grants = new HashMap<>();
    private final Map<Path, String> directories = new HashMap<>();
    private boolean paused;
    private int operations;

    OutputPlatform(Path home, Supplier<Optional<Context>> active) {
        this(home, active, NativeVault::load);
    }

    OutputPlatform(Path home, Supplier<Optional<Context>> active, Supplier<NativeCredentialStore.Vault> vault) {
        services = new ServiceProfiles(home, new NativeCredentialStore(vault));
        this.active = active;
        this.journal = home.toAbsolutePath().normalize().resolve("output-recovery");
    }

    CredentialStore credentials() { return services; }

    void onSettingsChanged(Consumer<ServiceSetting> listener) { services.onChange(listener); }

    private record Grant(Session session, OutputTarget target, String directory, String temporary, Evidence previous,
                         OutputLock owner) {}
    private interface Task<T> { Result<T> run(Path project) throws IOException; }

    private synchronized <T> CompletionStage<Result<T>> submit(Session session, Task<T> task) {
        if (paused || worker.isShutdown()) return completedFuture(fail(Code.RESOURCE_BUSY));
        // Cancelling a reply must never cancel the worker's accounting or strand a new grant.
        var reply = new CompletableFuture<Result<T>>();
        operations++;
        try {
            worker.execute(() -> run(session, task, reply));
        } catch (RejectedExecutionException closing) {
            operations--;
            return completedFuture(fail(Code.RESOURCE_BUSY));
        }
        return reply;
    }

    private <T> void run(Session session, Task<T> task, CompletableFuture<Result<T>> reply) {
        Result<T> result;
        try {
            if (reply.isDone()) return;
            var current = active.get().filter(c -> c.session().equals(session));
            result = current.isEmpty() ? fail(Code.SESSION_INVALID)
                    : task.run(current.get().project().directory().toRealPath());
            if (result.value() instanceof OutputTarget grant) {
                if (!reply.complete(result)) discard(session, grant);
                return;
            }
        } catch (AccessDeniedException | SecurityException denied) {
            result = fail(Code.FORBIDDEN);
        } catch (NoSuchFileException | FileAlreadyExistsException changed) {
            result = fail(Code.STATE_CONFLICT);
        } catch (IOException | RuntimeException error) {
            result = fail(Code.PERSISTENCE_ERROR);
        } catch (Error error) {
            reply.completeExceptionally(error);
            throw error;
        } finally {
            synchronized (this) { operations--; }
        }
        reply.complete(result);
    }

    synchronized boolean pauseIfIdle() {
        if (paused || operations != 0 || !grants.isEmpty()) return false;
        paused = true;
        return true;
    }

    synchronized void resume() { paused = false; }

    synchronized void forget(Session session) {
        directories.clear();
    }

    @Override public CompletionStage<Result<Path>> exportDirectory(Session session) {
        return submit(session, project -> {
            var path = project.resolve("exports");
            if (Files.notExists(path, NOFOLLOW_LINKS)) Files.createDirectory(path);
            return authorize(project, path);
        });
    }

    /** Only the app window may supply a user-picked external directory. */
    CompletionStage<Result<Path>> authorizeDirectory(Session session, Path selected) {
        return submit(session, project -> authorize(project, selected.toAbsolutePath().normalize()));
    }

    private Result<Path> authorize(Path project, Path path) throws IOException {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) return fail(Code.FORBIDDEN);
        path = path.toRealPath();
        if (!path.equals(project.resolve("exports"))) {
            if (path.startsWith(project) || path.startsWith(journal.getParent().toRealPath())) return fail(Code.FORBIDDEN);
            for (Path p = path; p != null; p = p.getParent()) {
                if (Files.exists(p.resolve("panelweft.sqlite"), NOFOLLOW_LINKS)) return fail(Code.FORBIDDEN);
            }
        }
        if (!Files.isWritable(path)) return fail(Code.FORBIDDEN);
        String id = identity(path, true);
        if (!directories.containsKey(path)) recover(path, id);
        directories.put(path, id);
        return ok(path);
    }

    @Override public CompletionStage<Result<OutputTarget>> inspectOutput(Session session, Path target) {
        return submit(session, project -> {
            var parent = target.getParent();
            if (target.getFileName() == null || !validName(target.getFileName().toString())
                    || !target.equals(target.toAbsolutePath().normalize()) || !directories.containsKey(parent)
                    || !identity(parent, true).equals(directories.get(parent))) return fail(Code.FORBIDDEN);
            if (grants.values().stream().anyMatch(g -> g.target().path().equals(target))) {
                return fail(Code.RESOURCE_BUSY);
            }
            var previous = evidence(target);
            var stamp = UUID.randomUUID();
            var owner = OutputLock.acquire(journalDirectory(), stamp, true);
            try {
                if (previous != null) owner.retain(target, previous.identity());
                var temp = Files.createFile(parent.resolve(".panelweft-" + stamp + ".part"));
                var seen = new OutputTarget(target, previous != null, stamp, temp);
                var grant = new Grant(session, seen, directories.get(parent), identity(temp, false), previous, owner);
                try {
                    owner.retain(temp, grant.temporary());
                    tagTemporary(temp, stamp);
                    saveJournal(grant, null, null);
                } catch (IOException failure) {
                    removeTemporary(grant, false);
                    throw failure;
                }
                grants.put(stamp, grant);
                return ok(seen);
            } catch (IOException | RuntimeException failure) {
                owner.close();
                throw failure;
            }
        });
    }

    @Override public CompletionStage<Result<Unit>> publish(Session session, Path temporary,
                                                            OutputTarget seen, boolean overwrite) {
        return submit(session, project -> {
            var grant = grants.get(seen.stamp());
            if (grant == null || !session.equals(grant.session()) || !seen.equals(grant.target())
                    || !temporary.equals(seen.temporary())) return fail(Code.STATE_CONFLICT);
            if (seen.exists() && !overwrite) return fail(Code.FORBIDDEN);
            if (!grant.directory().equals(identity(temporary.getParent(), true))) return fail(Code.STATE_CONFLICT);
            var prepared = evidence(temporary);
            if (prepared == null || !prepared.identity().equals(grant.temporary()) || prepared.length() == 0) {
                return fail(Code.STATE_CONFLICT);
            }
            OutputLock.Publication lock;
            try {
                lock = OutputLock.Publication.acquire(seen.path(), grant.directory(), seen.stamp());
            } catch (FileAlreadyExistsException competing) {
                return fail(Code.RESOURCE_BUSY);
            }
            Result<Unit> outcome = null;
            try (lock) {
                saveJournal(grant, prepared, lock.identity());
                outcome = publishLocked(grant, prepared, lock);
            } catch (IOException cleanup) {
                if (outcome == null || outcome.status() == Status.FAILED) throw cleanup;
                outcome = fail(Code.PENDING);
            }
            if (outcome.status() == Status.FAILED) return outcome;
            grants.remove(seen.stamp());
            try (var owner = grant.owner()) {
                if (outcome.status() == Status.OK) Files.deleteIfExists(record(seen.stamp()));
                return outcome;
            } catch (IOException uncertain) {
                return fail(Code.PENDING);
            }
        });
    }

    private Result<Unit> publishLocked(Grant grant, Evidence prepared, OutputLock.Publication lock) throws IOException {
        var seen = grant.target();
        var temporary = seen.temporary();
        if (!lock.owned() || !prepared.equals(evidence(temporary)) || !Objects.equals(evidence(seen.path()), grant.previous())
                || !grant.directory().equals(identity(temporary.getParent(), true))) return fail(Code.STATE_CONFLICT);
        tagged(temporary, seen.stamp(), true);
        // Hashing a large existing target may take time. Recheck both directory entries after it.
        if (!lock.owned() || !grant.directory().equals(identity(temporary.getParent(), true))
                || !grant.temporary().equals(identity(temporary, false))
                || (seen.exists() && !grant.previous().identity().equals(identity(seen.path(), false)))) {
            return fail(Code.STATE_CONFLICT);
        }
        try {
            if (seen.exists()) {
                Files.move(temporary, seen.path(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } else {
                // Atomic create-if-absent. ATOMIC_MOVE alone can overwrite a concurrent creator on POSIX.
                Files.createLink(seen.path(), temporary);
            }
        } catch (FileAlreadyExistsException changed) {
            return fail(Code.STATE_CONFLICT);
        } catch (AtomicMoveNotSupportedException | UnsupportedOperationException unsupported) {
            return fail(Code.FORBIDDEN);
        } catch (IOException uncertain) {
            return fail(Code.PENDING);
        }
        try {
            if (!prepared.equals(evidence(seen.path(), !seen.exists()))
                    || !removeTemporary(grant, !seen.exists())) return fail(Code.PENDING);
            return ok(Unit.DONE);
        } catch (IOException | SecurityException uncertain) {
            return fail(Code.PENDING);
        }
    }

    @Override public CompletionStage<Result<Unit>> abandon(Session session, OutputTarget seen) {
        // An already requested release must run even when its caller stops waiting in the queue.
        return submit(session, project -> discard(session, seen)).thenApply(result -> result);
    }

    private Result<Unit> discard(Session session, OutputTarget seen) throws IOException {
        var grant = grants.get(seen.stamp());
        if (grant == null) return ok(Unit.DONE);
        if (!grant.session().equals(session) || !grant.target().equals(seen)) return fail(Code.FORBIDDEN);
        grants.remove(seen.stamp());
        try (var owner = grant.owner()) {
            if (!removeTemporary(grant, false)) return fail(Code.STATE_CONFLICT);
            Files.deleteIfExists(record(seen.stamp()));
            return ok(Unit.DONE);
        }
    }

    private static boolean removeTemporary(Grant grant, boolean publishedPair) throws IOException {
        var path = grant.target().temporary();
        if (!identity(path.getParent(), true).equals(grant.directory())) return false;
        if (Files.notExists(path, NOFOLLOW_LINKS)) return true;
        if (!identity(path, false, publishedPair).equals(grant.temporary())) return false;
        Files.delete(path);
        return true;
    }

    private Path journalDirectory() throws IOException {
        var path = journal.getParent().toRealPath().resolve(journal.getFileName());
        if (Files.notExists(path, NOFOLLOW_LINKS)) Files.createDirectory(path);
        identity(path, true);
        return path;
    }

    private Path record(UUID stamp) throws IOException { return journalDirectory().resolve(stamp + ".grant"); }

    private void saveJournal(Grant grant, Evidence prepared, String publication) throws IOException {
        var target = grant.target();
        var facts = new Properties();
        facts.setProperty("parent", spelling(target.path().getParent()));
        facts.setProperty("directory", grant.directory());
        facts.setProperty("temporary", grant.temporary());
        facts.setProperty("name", target.path().getFileName().toString());
        if (grant.previous() != null) facts.setProperty("previous", grant.previous().toString());
        if (prepared != null) facts.setProperty("ready", prepared.toString());
        if (publication != null) facts.setProperty("publication", publication);
        Path staging = Files.createTempFile(journalDirectory(), "writing-", ".tmp");
        try {
            try (var channel = FileChannel.open(staging, StandardOpenOption.WRITE, NOFOLLOW_LINKS)) {
                facts.store(Channels.newOutputStream(channel), null);
                channel.force(true);
            }
            Files.move(staging, record(target.stamp()), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failure) {
            Files.deleteIfExists(staging);
            throw failure;
        }
    }

    /** Recovery never republishes. Keep ambiguous files and their evidence for manual inspection. */
    private void recover(Path directory, String id) throws IOException {
        if (!Files.isDirectory(journal, NOFOLLOW_LINKS)) return;
        try (var entries = Files.newDirectoryStream(journalDirectory(), "*.grant")) {
            for (var file : entries) {
                var facts = new Properties();
                try {
                    var stamp = UUID.fromString(file.getFileName().toString().replace(".grant", ""));
                    if (!file.equals(record(stamp))) continue;
                    try (var ownership = OutputLock.acquire(file.getParent(), stamp, false)) {
                        identity(file, false);
                        if (Files.size(file) > 65536) continue;
                        try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                            facts.load(in);
                        }
                        if (!spelling(directory).equals(facts.getProperty("parent"))
                                || !validName(facts.getProperty("name"))
                                || !id.equals(facts.getProperty("directory"))) continue;
                        if (!id.equals(identity(directory, true))) continue;
                        var temp = directory.resolve(".panelweft-" + stamp + ".part");
                        var target = directory.resolve(facts.getProperty("name"));
                        OutputLock.Publication.removeOwned(publicationMarker(target, id),
                                facts.getProperty("publication"), stamp);
                        String ready = facts.getProperty("ready");
                        boolean staged = Files.exists(temp, NOFOLLOW_LINKS);
                        boolean pair = ready != null && staged && Files.exists(target, NOFOLLOW_LINKS)
                                && Files.isSameFile(temp, target);
                        if (ready != null) {
                            String actual = Objects.toString(evidence(target, pair), null);
                            if (!ready.equals(actual) && !Objects.equals(facts.getProperty("previous"), actual)) continue;
                            if (staged && !ready.equals(Objects.toString(evidence(temp, pair), null))) continue;
                        }
                        if (staged) {
                            if (!identity(temp, false, pair).equals(facts.getProperty("temporary"))) continue;
                            if (ready == null && !tagged(temp, stamp, false)) continue;
                            Files.delete(temp);
                        }
                        Files.delete(file);
                    }
                } catch (IOException | IllegalArgumentException ignored) {
                    // A malformed or inaccessible grant never authorizes deletion.
                }
            }
        }
    }

    @Override public CompletionStage<Result<Unit>> reveal(Session session, Path authorized) {
        return submit(session, project -> {
            if (!directories.containsKey(authorized) || !identity(authorized, true).equals(directories.get(authorized))
                    || !Desktop.isDesktopSupported()) return fail(Code.FORBIDDEN);
            Desktop.getDesktop().open(authorized.toFile());
            return ok(Unit.DONE);
        });
    }

    @Override public CompletionStage<Result<PlatformInfo>> capabilities() {
        return CompletableFuture.supplyAsync(() -> ok(new PlatformInfo(System.getProperty("os.name"),
                Desktop.isDesktopSupported(), services.available())), worker);
    }

    @Override public CompletionStage<Result<List<ServiceSetting>>> settings() {
        return services.settings();
    }

    @Override public CompletionStage<Result<ServiceSetting>> configure(ServiceSetting setting) {
        return services.configure(setting, null);
    }

    @Override public CompletionStage<Result<ServiceSetting>> configure(ServiceSetting setting, Parameters parameters) {
        return services.configure(setting, parameters);
    }

    @Override public String settingsWarning() { return services.warning(); }

    @Override public Parameters defaults(ServiceSetting setting) {
        return services.defaults(setting);
    }

    @Override public void close() {
        worker.close();
        grants.values().forEach(grant -> grant.owner().close());
        grants.clear();
        services.close();
    }
}

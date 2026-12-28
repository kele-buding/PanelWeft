package org.panelweft.core;

import org.panelweft.api.*;
import org.panelweft.core.ResourceLedger.Stored;
import org.panelweft.persistence.ProjectTransactions;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Per-workbench service. Files and decoding never run in a project transaction. */
public final class ResourceOperations implements ResourceService, AutoCloseable {
    private final ProjectTransactions transactions;
    private final Supplier<Optional<Context>> active;
    private final EventBus events;
    private final DecodeBudget budget;
    private final FileIdentity identity;
    private final Object publishing = new Object();
    private final Map<UUID, Handle> handles = new ConcurrentHashMap<>();
    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock(true);
    private final ExecutorService workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().daemon().name("project-images-", 0).factory());
    private volatile Session detached;
    private record CheckKey(Session session, ResourceId resource) {}
    private final Map<CheckKey, CompletionStage<Result<ImageInfo>>> pending = new HashMap<>();

    @FunctionalInterface
    public interface FileIdentity {
        String identify(Path path, boolean directory) throws IOException;
    }

    public ResourceOperations(ProjectTransactions transactions, Supplier<Optional<Context>> active,
                              EventBus events, FileIdentity identity) {
        this(transactions, active, events, DecodeBudget.SHARED, Objects.requireNonNull(identity));
    }

    ResourceOperations(ProjectTransactions transactions, Supplier<Optional<Context>> active, EventBus events) {
        this(transactions, active, events, DecodeBudget.SHARED);
    }

    ResourceOperations(ProjectTransactions transactions, Supplier<Optional<Context>> active,
                       EventBus events, DecodeBudget budget) {
        this(transactions, active, events, budget, ResourceFiles::basicIdentity);
    }

    private ResourceOperations(ProjectTransactions transactions, Supplier<Optional<Context>> active,
                               EventBus events, DecodeBudget budget, FileIdentity identity) {
        this.transactions = transactions;
        this.active = active;
        this.events = events;
        this.budget = budget;
        this.identity = identity;
    }

    static List<String> schema() { return ResourceLedger.schema(); }
    static void verify() { ResourceLedger.verify(); }
    public static void recover(Session session) { ResourceLedger.recover(session); }

    static Code reserve(long seq, Write write, Object intent) {
        return ResourceLedger.reserve(seq, write, intent);
    }

    static void finish(long seq, Status status) { ResourceLedger.finish(seq, status); }

    static Code protectDraft(Session session, DraftMark mark, AssetEdit edit) {
        return ResourceLedger.protectDraft(session, mark, edit);
    }

    static void releaseDraft(DraftId id, long through) {
        sql().update("DELETE FROM resource_hold WHERE purpose='DRAFT' AND holder=? AND generation<=?",
                id.value().toString(), through);
    }

    static Code holdExport(Session session, UUID lease, Collection<ResourceId> originals) {
        return ResourceLedger.holdExport(session, lease, originals);
    }

    static void dropExport(Session session, UUID lease) {
        ResourceLedger.drop(session, "EXPORT", lease);
    }

    private <T> T read(Session session, Supplier<T> task) {
        return transactions.read(session.project().value(), session.id().value(), task).toCompletableFuture().join();
    }

    private <T> T write(Session session, Supplier<T> task) {
        try {
            return transactions.write(session.project().value(), session.id().value(), task, v -> true)
                    .toCompletableFuture().join();
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof ResourceFiles.Failure expected) throw expected;
            throw failure;
        }
    }

    private boolean accepts(Session session) {
        return !session.equals(detached) && !workers.isShutdown()
                && active.get().map(Context::session).filter(session::equals).isPresent();
    }

    @FunctionalInterface
    private interface ImageTask<T> {
        Result<T> run(ResourceFiles files) throws IOException;
    }

    private <T> CompletionStage<Result<T>> schedule(Session session, ImageTask<T> task) {
        var answer = new CompletableFuture<Result<T>>();
        if (!accepts(session)) return CompletableFuture.completedFuture(fail(Code.SESSION_INVALID));
        try {
            workers.execute(() -> {
                Result<T> result;
                lifecycle.readLock().lock();
                try {
                    if (answer.isCancelled()) return;
                    if (!accepts(session)) {
                        result = fail(Code.SESSION_INVALID);
                    } else {
                        var root = active.get().orElseThrow().project().directory();
                        result = task.run(new ResourceFiles(root, budget, identity));
                    }
                } catch (ResourceFiles.Failure e) {
                    result = new Result<>(Status.FAILED, null, new Problem(e.code, e.getMessage(), "image",
                            UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
                } catch (AccessDeniedException | SecurityException denied) {
                    result = fail(Code.FORBIDDEN);
                } catch (IOException badFile) {
                    result = fail(Code.RESOURCE_UNREADABLE);
                } catch (RuntimeException e) {
                    result = storageFailure(e);
                } finally {
                    lifecycle.readLock().unlock();
                }
                dispatch(answer, session, result);
            });
        } catch (RejectedExecutionException full) {
            answer.complete(fail(workers.isShutdown() ? Code.SESSION_INVALID : Code.RESOURCE_BUSY));
        }
        return answer;
    }

    private <T> void dispatch(CompletableFuture<Result<T>> answer, Session session, Result<T> result) {
        // Deliver outside both the lifecycle lock and workers a continuation may need to drain.
        CompletableFuture.runAsync(() -> {
            if (!accepts(session) || !answer.complete(result)) {
                if (result.value() instanceof ImageHandle handle) handle.close();
                if (result.value() instanceof PreparedImage prepared) release(session, prepared.preparation());
                answer.complete(fail(Code.SESSION_INVALID));
            }
        });
    }

    @Override public CompletionStage<Result<PreparedImage>> prepare(Session session, Path authorizedFile) {
        return schedule(session, files -> {
            try (var stage = files.stage(authorizedFile)) {
                synchronized (publishing) {
                    for (var id : read(session, () -> ResourceLedger.duplicates(stage.digest()))) {
                        UUID holder = UUID.randomUUID();
                        var old = claim(session, id, holder, null);
                        if (old == null) continue;
                        try {
                            if (old.info().access() != Access.AVAILABLE || !files.sameBytes(stage, id)) continue;
                            return ok(write(session, () -> ResourceLedger.prepare(session, old, false, stage.mismatch())));
                        } catch (IOException unavailable) {
                            // Retain the old identity for its historical versions. Publish under a new UUID.
                        } finally {
                            unclaim(session, holder);
                        }
                    }
                    Stored published = files.publish(stage);
                    return ok(write(session, () -> ResourceLedger.prepare(session, published, true, stage.mismatch())));
                }
            }
        });
    }

    private Stored claim(Session session, ResourceId id, UUID holder, UUID lease) {
        return write(session, () -> {
            if (lease != null && !ResourceLedger.covers(session, id, lease)) {
                throw new ResourceFiles.Failure(Code.FORBIDDEN, "导出占用未覆盖此图");
            }
            var row = ResourceLedger.find(id);
            if (row != null) ResourceLedger.hold(session, id, "READ", holder);
            return row;
        });
    }

    private void unclaim(Session session, UUID holder) {
        write(session, () -> {
            ResourceLedger.drop(session, "READ", holder);
            return Unit.DONE;
        });
    }

    @Override public CompletionStage<Result<ImageInfo>> inspect(Query query, ResourceId id) {
        var key = new CheckKey(query.session(), id);
        synchronized (pending) {
            var check = pending.computeIfAbsent(key, ignored ->
                    schedule(query.session(), files -> inspect(files, query.session(), id)));
            check.whenComplete((result, error) -> {
                synchronized (pending) { pending.remove(key, check); }
            });
            return check.thenApply(result -> result);
        }
    }

    private Result<ImageInfo> inspect(ResourceFiles files, Session session, ResourceId id) {
        var result = observe(files, session, id, true);
        if (result.status() != Status.OK) return fail(result.problem().code());
        return ok(result.value().row().observed(result.value().access()));
    }

    /** Re-read immutable content outside a write transaction. Revalidate the raw snapshot and
     * graph revisions before committing the access metadata together with its issue deltas. */
    CompletionStage<Result<Unit>> verifyContent(Session session, Ref exact) {
        return schedule(session, files -> {
            while (accepts(session)) {
                var snapshot = read(session, () -> ContentCheck.read(exact));
                if (snapshot == null) return fail(Code.VERSION_MISSING);
                var observed = snapshot.access();
                if (snapshot.previous() == observed) return ok(Unit.DONE);
                var plan = DependencyPlan.content(transactions, session, exact, observed).toCompletableFuture().join();
                List<Event> changes = write(session, () -> {
                    if (!plan.current() || !snapshot.update(observed)) return null;
                    VersionWriter.advance();
                    return plan.commitResource(session);
                });
                if (changes == null) continue;
                for (var change : changes) events.publish(change);
                return ok(Unit.DONE);
            }
            return fail(Code.SESSION_INVALID);
        });
    }

    /** One resource at a time. Session handover can stop the scan between any two items. */
    public CompletionStage<Void> scan(Session session, List<Ref> suspects) {
        return CompletableFuture.runAsync(() -> {
            if (!accepts(session)) return;
            var versions = new LinkedHashSet<>(suspects);
            versions.addAll(read(session, () -> sql().query(
                    "SELECT asset_id,id FROM asset_version WHERE content_access<>'AVAILABLE'",
                    row -> LinkRepository.ref(row.getString(1), row.getString(2)))));
            for (var ref : versions) {
                if (!accepts(session)) return;
                verifyContent(session, ref).toCompletableFuture().join();
            }
            var images = read(session, () -> sql().query("SELECT id FROM resource WHERE retired=0 ORDER BY id",
                    row -> new ResourceId(UUID.fromString(row.getString(1)))));
            for (var id : images) {
                if (!accepts(session)) return;
                inspect(new Query(session, UUID.randomUUID()), id).toCompletableFuture().join();
            }
        });
    }

    record Observation(Stored row, Access access) {}

    /** A journalled RECHECK commits this observation with its issue records and receipt. */
    CompletionStage<Result<Observation>> observe(Session session, ResourceId id) {
        return schedule(session, files -> observe(files, session, id, false));
    }

    private Result<Observation> observe(ResourceFiles files, Session session, ResourceId id, boolean record) {
        UUID holder = UUID.randomUUID();
        var stored = claim(session, id, holder, null);
        if (stored == null) return fail(Code.RESOURCE_UNREADABLE);
        Access observed;
        try {
            try (var ignored = files.read(stored, null)) {
                observed = Access.AVAILABLE;
            } catch (IOException failure) {
                observed = files.verify(stored);
                if (observed == Access.UNCHECKED || observed != access(failure)) return fail(Code.RESOURCE_BUSY);
            }
            if (record) recordObservation(session, stored, observed);
            return ok(new Observation(stored, observed));
        } finally {
            unclaim(session, holder);
        }
    }

    private static Access access(IOException failure) {
        if (failure instanceof NoSuchFileException) return Access.MISSING;
        if (failure instanceof AccessDeniedException) return Access.DENIED;
        return Access.CORRUPT;
    }

    private void recordObservation(Session session, Stored row, Access observed) {
        if (row.info().access() == observed) return;
        while (true) {
            var plan = DependencyPlan.resource(transactions, session, row.info().id(), observed)
                    .toCompletableFuture().join();
            List<Event> notices = write(session, () -> {
                if (!plan.current()) return null;
                if (!updateAccess(row, observed)) return List.of();
                VersionWriter.advance();
                return plan.commitResource(session);
            });
            if (notices == null) continue;
            for (var notice : notices) {
                try {
                    events.publish(notice);
                } catch (RuntimeException ignored) {
                    // The committed change remains visible to the next query.
                }
            }
            return;
        }
    }

    static boolean updateAccess(Stored row, Access observed) {
        return sql().update("""
                UPDATE resource SET access=?,revision=revision+1,
                  failure_round=failure_round+CASE WHEN access IN ('AVAILABLE','UNCHECKED') AND ?<>'AVAILABLE'
                    THEN 1 ELSE 0 END WHERE id=? AND revision=? AND retired=0
                """, observed.name(), observed.name(), row.key(), row.revision()) == 1;
    }

    @Override public CompletionStage<Result<ImageHandle>> acquire(Query query, ReadImage request) {
        Session session = query.session();
        return schedule(session, files -> {
            UUID holder = UUID.randomUUID();
            var stored = claim(session, request.id(), holder, request.exportLease());
            if (stored == null) return fail(Code.RESOURCE_UNREADABLE);
            boolean handedOff = false;
            ResourceFiles.Image image = null;
            try {
                image = files.read(stored, request);
                recordObservation(session, stored, Access.AVAILABLE);
                Handle handle = new Handle(holder, session, stored.observed(Access.AVAILABLE), image);
                handles.put(holder, handle);
                handedOff = true;
                return ok(handle);
            } catch (IOException failure) {
                var confirmed = files.verify(stored);
                if (confirmed == Access.UNCHECKED || confirmed != access(failure)) return fail(Code.RESOURCE_BUSY);
                recordObservation(session, stored, confirmed);
                return fail(failure instanceof AccessDeniedException ? Code.FORBIDDEN : Code.RESOURCE_UNREADABLE);
            } finally {
                if (!handedOff) {
                    if (image != null) image.close();
                    unclaim(session, holder);
                }
            }
        });
    }

    @Override public CompletionStage<Result<Unit>> release(Session session, PreparationId prep) {
        return releaseHold(session, () -> ResourceLedger.release(session, prep));
    }

    @Override public CompletionStage<Result<Unit>> releaseExport(Session session, UUID lease) {
        return releaseHold(session, () -> {
            dropExport(session, lease);
            return ok(Unit.DONE);
        });
    }

    // Release is a session-bound metadata write. A full decode queue or a cancelled consumer
    // must not prevent cleanup once the caller has handed the lease back.
    private CompletionStage<Result<Unit>> releaseHold(Session session, Supplier<Result<Unit>> task) {
        if (!accepts(session)) return CompletableFuture.completedFuture(fail(Code.SESSION_INVALID));
        return transactions.write(session.project().value(), session.id().value(), task, result -> true)
                .handleAsync((result, error) -> error == null ? result : Results.storageFailure(error));
    }

    /** New commands only. A replay never calls this method or revalidates a consumed preparation. */
    CompletionStage<Result<Unit>> preflight(Session session, Object intent) {
        if (intent instanceof AssetEdit edit && !(edit.content() instanceof ImageContent) && edit.inputs().isEmpty())
            return CompletableFuture.completedFuture(ok(Unit.DONE));
        if (!(intent instanceof ImportImage || intent instanceof AssetEdit || intent instanceof ShotOrder
                || intent instanceof PageEdit || intent instanceof Swap || intent instanceof Collection<?>))
            return CompletableFuture.completedFuture(ok(Unit.DONE));
        return schedule(session, files -> {
            var ids = read(session, () -> selectedResources(intent));
            for (var id : ids) {
                var checked = inspect(files, session, id);
                if (checked.status() != Status.OK || checked.value().access() != Access.AVAILABLE) {
                    Code code = checked.status() == Status.OK ? Code.RESOURCE_UNREADABLE : checked.problem().code();
                    return fail(code);
                }
            }
            return ok(Unit.DONE);
        });
    }

    private static void additions(Set<Ref> refs, Ref base, Long revision, Collection<?> inputs) {
        if (inputs.isEmpty()) return;
        Set<Link> retained = base == null ? Set.of() : Set.copyOf(LinkRepository.links(base, revision));
        for (var input : inputs) {
            if (input instanceof Link link && !retained.contains(link)) refs.add(link.input());
        }
    }

    private static Set<ResourceId> selectedResources(Object intent) {
        var ids = new LinkedHashSet<ResourceId>();
        var refs = new LinkedHashSet<Ref>();
        if (intent instanceof ImportImage image) ids.add(image.ready());
        if (intent instanceof AssetEdit edit) {
            if (edit.content() instanceof ImageContent image) ids.add(image.resource());
            additions(refs, edit.base(), edit.baseLinkRevision(), edit.inputs());
        }
        if (intent instanceof ShotOrder order) {
            for (var member : order.members()) {
                var edit = member.edit();
                if (edit != null) additions(refs, member.base(), edit.baseLinkRevision(), edit.inputs());
            }
        }
        if (intent instanceof PageEdit page) page.layout().slots().forEach(slot -> refs.add(slot.frame()));
        if (intent instanceof Swap swap) swap.selected().forEach(change -> refs.add(change.replacement()));
        if (intent instanceof Collection<?> values) {
            for (Object value : values) if (value instanceof ResourceId id) ids.add(id);
            if (intent instanceof List<?> list && list.size() > 1 && list.getFirst() instanceof Ref base) {
                if (list.get(1) instanceof Ref target) {
                    refs.add(target);
                    for (var link : LinkRepository.links(target, 0)) {
                        if (link.use() == Use.PANEL) refs.add(link.input());
                    }
                }
                if (list.size() == 4 && list.get(1) instanceof Long revision && list.get(2) instanceof List<?> links) {
                    additions(refs, base, revision, links); // Correct effective links.
                }
            }
        }
        refs.remove(null);
        for (var ref : refs) {
            ids.addAll(sql().query("""
                    SELECT resource_id FROM asset_version WHERE asset_id=? AND id=? AND resource_id IS NOT NULL
                    """, row -> new ResourceId(UUID.fromString(row.getString(1))),
                    ref.asset().value().toString(), ref.version().value().toString()));
        }
        return ids;
    }

    /**
     * Drain file work, then let the project attempt its checkpoint and close. A busy checkpoint
     * leaves the previous session usable, including its open streams, preparations and export leases.
     * After a successful storage close, recover() retires these session rows at the next exclusive open.
     */
    public void detach(Session session, Runnable closeStorage) {
        lifecycle.writeLock().lock();
        try {
            closeStorage.run();
            detached = session;
            handles.values().forEach(Handle::invalidate);
        } finally {
            lifecycle.writeLock().unlock();
        }
    }

    // Final shutdown already owns the session. Its writer is still available for eager cleanup.
    void detach(Session session) {
        detach(session, () -> write(session, () -> {
            ResourceLedger.detach(session);
            return Unit.DONE;
        }));
    }

    @Override public void close() {
        workers.close();
        active.get().ifPresent(context -> detach(context.session()));
        handles.values().forEach(Handle::close);
    }

    private final class Handle implements ImageHandle {
        private final UUID holder;
        private final Session session;
        private final ImageInfo info;
        private ResourceFiles.Image image;
        private ImageStream stream;

        Handle(UUID holder, Session session, ImageInfo info, ResourceFiles.Image image) {
            this.holder = holder;
            this.session = session;
            this.info = info;
            this.image = image;
        }

        @Override public ImageInfo info() { return info; }

        @Override public synchronized InputStream stream() throws IOException {
            if (image == null || stream != null) throw new IOException("image handle unavailable");
            stream = new ImageStream(image.bytes());
            return stream;
        }

        private synchronized void invalidate() {
            if (image == null) return;
            if (stream != null) stream.close();
            image.close();
            image = null;
            handles.remove(holder);
        }

        @Override public synchronized void close() {
            if (image == null) return;
            invalidate();
            // A UI owner may close a stale handle. Release its hold without blocking that thread.
            transactions.write(session.project().value(), session.id().value(), () -> {
                ResourceLedger.drop(session, "READ", holder);
                return Unit.DONE;
            }, value -> true);
        }
    }

    private static final class ImageStream extends InputStream {
        private ByteArrayInputStream source;
        ImageStream(byte[] bytes) { source = new ByteArrayInputStream(bytes); }
        private ByteArrayInputStream source() throws IOException {
            if (source == null) throw new IOException("image handle closed");
            return source;
        }
        @Override public synchronized int read() throws IOException { return source().read(); }
        @Override public synchronized int read(byte[] bytes, int offset, int length) throws IOException {
            return source().read(bytes, offset, length);
        }
        @Override public synchronized void close() { source = null; }
    }
}

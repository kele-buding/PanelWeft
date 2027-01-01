package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.GenerationPort;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.candidate.RemoteImageDownloadService;
import org.panelweft.generation.candidate.ResponseLandingService;
import org.panelweft.generation.candidate.ResponseStore;
import org.panelweft.generation.provider.*;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.generation.store.*;
import org.panelweft.generation.task.DispatchOutcome;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.generation.task.GenerationPreview;
import org.panelweft.generation.task.SendIntentCoordinator;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.Location;
import org.panelweft.ui.ReceiptDelivery;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Disposable projects only. Observe the real participant on the caller's writer, never commit it separately. */
class CandidateIntegrationTest {
    @TempDir Path root;
    private ProjectRuntime runtime;
    private Path directory;
    private Session session;
    private Ref shot;
    private final GenerationRepository repository = new GenerationRepository();
    private final ObservedModule module = new ObservedModule();
    private DispatchOutcome response;

    private record State(CandidateRecord candidate, AttemptRecord attempt, TaskRecord task, boolean busy) {}
    private State state(TaskId task) {
        return new State(repository.findCandidate(session, task, 1, 1), repository.findAttempt(session, task, 1),
                repository.findTask(session, task), repository.hasOpenAttempt(session));
    }
    private State read(TaskId task) { return SqliteProjectStorage.inspect(directory, () -> state(task)); }

    /** Only adds observation and a deterministic barrier. Does not provide outcomes or run transactions. */
    private final class ObservedModule implements GenerationModule, CandidateParticipant, ResourceService {
        private ResourceService resources;
        volatile boolean swapBeforePrepare;

        @Override public CompletionStage<Result<PreparedImage>> prepare(Session scope, Path file) {
            if (swapBeforePrepare) {
                try {
                    assertTrue(ImageIO.write(new BufferedImage(3, 4, BufferedImage.TYPE_INT_RGB), "png", file.toFile()));
                } catch (java.io.IOException error) {
                    throw new AssertionError(error);
                }
            }
            return resources.prepare(scope, file);
        }
        @Override public CompletionStage<Result<ImageInfo>> inspect(Query query, ResourceId id) {
            return resources.inspect(query, id);
        }
        @Override public CompletionStage<Result<ImageHandle>> acquire(Query query, ReadImage image) {
            return resources.acquire(query, image);
        }
        @Override public CompletionStage<Result<Unit>> release(Session scope, PreparationId preparation) {
            return resources.release(scope, preparation);
        }
        @Override public CompletionStage<Result<Unit>> releaseExport(Session scope, java.util.UUID lease) {
            return resources.releaseExport(scope, lease);
        }

        final ProjectGeneration real = new ProjectGeneration();
        final AtomicInteger calls = new AtomicInteger();
        final CompletableFuture<State> attached = new CompletableFuture<>();
        final CompletableFuture<Void> proceed = new CompletableFuture<>();
        volatile boolean pause;
        volatile boolean beforeAcceptance;
        final CompletableFuture<Write> submitting = new CompletableFuture<>();
        final CompletableFuture<Void> accept = new CompletableFuture<>();
        ProjectTxSupport transactions;

        @Override public List<Migration> migrations() { return real.migrations(); }
        @Override public CandidateParticipant participant() { return this; }
        @Override public GenerationPort connect(Services services) {
            transactions = new ProjectTxSupport(services.transactions());
            resources = services.resources();
            var core = services.candidates();
            var gate = new CandidateService() {
                @Override public CompletionStage<Result<Receipt>> retain(Write write, Incoming item) {
                    if (!beforeAcceptance) return core.retain(write, item);
                    submitting.complete(write);
                    return accept.thenCompose(ignored -> core.retain(write, item));
                }
                @Override public CompletionStage<Result<Receipt>> adopt(Write write, Adoption item) {
                    return core.adopt(write, item);
                }
                @Override public CompletionStage<Result<Receipt>> clean(Write write, Cleanup item) {
                    return core.clean(write, item);
                }
            };
            return real.connect(new Services(services.transactions(), services.assets(), services.commands(),
                    this, gate, services.plans(), services.platform(), services.credentials(),
                    services.events(), services.context(), services.retainCheck()));
        }
        @Override public Result<Unit> attach(Write write, Incoming incoming) {
            calls.incrementAndGet();
            var result = real.participant().attach(write, incoming);
            if (result.status() == Status.OK) {
                attached.complete(state(incoming.task()));
                if (pause) waitFor(proceed);
            }
            return result;
        }
        @Override public Result<Unit> lock(Write write, CandidateCommand item) {
            return real.participant().lock(write, item);
        }
        @Override public Result<Unit> link(Write write, CandidateId id, Ref frame) {
            return real.participant().link(write, id, frame);
        }
        @Override public Result<Unit> markCleaned(Write write, Cleanup item) {
            return real.participant().markCleaned(write, item);
        }
    }

    @BeforeEach void open() {
        directory = root.resolve("project");
        runtime = ProjectRuntime.assemble(root.resolve("catalog"), module);
        var project = value(runtime.create(new CreateProject(new ProjectId(randomUUID()), id(), directory, "雨夜", null)));
        session = value(runtime.open(null, project.id(), directory)).session();
        var member = new ShotMember(new DraftId(randomUUID()), null, null, new AssetEdit(Kind.SHOT,
                null, null, "眺望", new TextContent("靠近灯塔", "", ""), List.of(), null, null, null));
        var edit = new Write(session, id(), null, new DraftMark(new DraftId(randomUUID()), 1), null);
        var receipt = value(runtime.structures().saveShots(edit, new ShotOrder(0, List.of(member), List.of(), null)));
        shot = receipt.versions().getFirst().saved();
        value(runtime.acknowledge(runtime.session(), receipt.key(), Status.OK));
    }

    @AfterEach void close() {
        module.accept.complete(null);
        module.proceed.complete(null);
        if (runtime != null) runtime.close();
    }

    private static <T> T waitFor(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(15, TimeUnit.SECONDS).join();
    }
    private static <T> T value(CompletionStage<Result<T>> stage) {
        var result = waitFor(stage);
        assertEquals(Status.OK, result.status(), () -> result.problem().code() + " " + result.problem().message());
        return result.value();
    }
    private <T> CompletionStage<Result<T>> run(Function<LocalGeneration, CompletionStage<Result<T>>> action) {
        return runtime.localGeneration().orElseThrow().execute(session, action);
    }
    private LocalGeneration directGeneration() {
        return value(run(local -> CompletableFuture.completedFuture(org.panelweft.core.Results.ok(local))));
    }
    private int calls() {
        return value(run(local -> CompletableFuture.completedFuture(org.panelweft.core.Results.ok(local.calls()))));
    }
    private static OperationId id() { return new OperationId(randomUUID()); }
    private Query query() { return new Query(session, randomUUID()); }
    private Write command(CandidateRecord row) { return new Write(session, row.retainOperationId(), null, null, null); }
    private OpKey key(CandidateRecord row) { return new OpKey(session.project(), Action.RETAIN, row.retainOperationId()); }
    private Result<Receipt> lookup(CandidateRecord row) {
        return value(runtime.commands().receipt(query(), key(row))).outcome();
    }
    private Incoming incoming(CandidateRecord row) {
        return new Incoming(row.taskId(), 1, 1, row.candidateId(), row.resourceId(), row.preparationId());
    }
    private GenerationPreview preview(String prompt) {
        var entry = new Location(View.GENERATE, session, shot.asset(), shot, null, null, null, null, null, null, null, null);
        var draft = new GenerationDraft(new TaskId(randomUUID()), List.of(), null, prompt,
                new Parameters(1, null, null, null), LocalGeneration.MOCK.endpoint().id());
        return value(run(local -> local.preview(entry, draft)));
    }
    private CandidateRecord prepare() {
        var preview = preview("雨夜");
        var task = value(run(local -> local.submit(preview, id())));
        assertEquals(TaskState.QUEUED, task.state());
        response = value(run(local -> local.dispatch(task.task())));
        assertEquals(1, response.images().size());
        var row = value(run(local -> local.land(response)));
        assertEquals(CandidateRecord.State.RETAIN_PENDING, row.state());
        assertNull(row.retainOperationId());
        assertEquals(Access.AVAILABLE, row.access());
        assertEquals(1, count("preparation WHERE state='HELD' AND id=? AND resource_id=?",
                row.preparationId().value().toString(), row.resourceId().value().toString()));
        return row;
    }
    private CompletionStage<Boolean> change(Supplier<Boolean> work) {
        return module.transactions.write(session, work, Boolean::booleanValue);
    }
    // Stop between B's persisted intent and the Core call to inspect the rollback before B cleanup.
    private CandidateRecord intent() {
        var row = prepare();
        var operation = id();
        assertTrue(waitFor(change(() -> repository.setRetainOperation(session, row.candidateId(), operation))));
        return read(row.taskId()).candidate();
    }
    private int count(String table, Object... args) {
        return SqliteProjectStorage.inspect(directory, () -> sql().query(
                "SELECT COUNT(*) FROM " + table, row -> row.getInt(1), args).getFirst());
    }
    private void ddl(String sql) throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("panelweft.sqlite").toUri());
             var statement = db.createStatement()) {
            statement.execute(sql);
        }
    }
    private void failOccupy() throws Exception {
        // This trigger is inert unless the same transaction can already see all three B writes.
        ddl("""
                CREATE TRIGGER fail_occupy AFTER INSERT ON resource_hold
                WHEN NEW.purpose='CANDIDATE' AND EXISTS (
                    SELECT 1 FROM gen_candidate c JOIN gen_task t ON c.task_id=t.task_id
                    JOIN gen_attempt a ON a.task_id=t.task_id AND a.attempt_no=c.attempt_no
                    WHERE c.candidate_id=NEW.holder AND c.resource_id=NEW.resource_id
                      AND c.state='AVAILABLE' AND c.retained_at IS NOT NULL
                      AND a.phase='CLOSED' AND a.delivery_state='READY'
                      AND t.state='SUCCEEDED' AND t.available_count=1)
                BEGIN SELECT RAISE(ABORT,'post-attach'); END""");
    }
    private void assertAvailable(State state) {
        assertEquals(CandidateRecord.State.AVAILABLE, state.candidate().state());
        assertNotNull(state.candidate().retainedAt());
        assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, state.attempt().remoteOutcome());
        assertEquals(AttemptRecord.Phase.CLOSED, state.attempt().phase());
        assertEquals(AttemptRecord.DeliveryState.READY, state.attempt().deliveryState());
        assertEquals(TaskState.SUCCEEDED, state.task().state());
        assertEquals(1, state.task().availableCount());
        assertFalse(state.busy());
    }
    private void assertSingle(CandidateRecord row) {
        assertAvailable(read(row.taskId()));
        for (var table : List.of("gen_candidate", "gen_task", "gen_attempt", "gen_call", "gen_send_intent",
                "resource", "preparation", "operation WHERE action='RETAIN'",
                "receipt r JOIN operation o ON o.seq=r.op WHERE action='RETAIN'")) {
            assertEquals(1, count(table), table);
        }
        assertEquals(1, count("resource_hold WHERE purpose='CANDIDATE' AND holder=? AND resource_id=?",
                row.candidateId().value().toString(), row.resourceId().value().toString()));
        assertEquals(0, count("resource_hold WHERE purpose='PENDING'"));
        assertEquals(1, count("preparation WHERE state='CONSUMED' AND locked_op IS NULL AND id=?",
                row.preparationId().value().toString()));
        var result = lookup(row);
        assertEquals(Status.OK, result.status());
        assertEquals(key(row), result.value().key());
        assertEquals(List.of(row.candidateId().value()), result.value().objects());
        assertEquals(1, calls());
        assertEquals(1, module.calls.get());
    }
    private void assertOriginal(CandidateRecord row) throws Exception {
        byte[] png = response.images().getFirst().bytes();
        assertArrayEquals(png, Files.readAllBytes(directory.resolve(".generation-responses").resolve(row.tempRef())));
        try (var handle = value(runtime.resources().acquire(query(),
                new ReadImage(row.resourceId(), ReadUse.ORIGINAL, null, null, null)));
             var stream = handle.stream()) {
            assertEquals(row.resourceId(), handle.info().id());
            assertArrayEquals(png, stream.readAllBytes());
        }
    }
    private void assertFailed(State state) {
        assertEquals(CandidateRecord.State.RETAIN_FAILED, state.candidate().state());
        assertEquals(TaskState.FAILED, state.task().state());
        assertEquals(0, state.task().availableCount());
        assertEquals(AttemptRecord.Phase.CLOSED, state.attempt().phase());
        assertEquals(AttemptRecord.DeliveryState.UNRECOVERABLE, state.attempt().deliveryState());
        assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, state.attempt().remoteOutcome());
        assertFalse(state.busy());
        assertEquals(0, count("resource_hold WHERE purpose IN ('CANDIDATE','PENDING')"));
        assertEquals(0, count("operation o JOIN receipt r ON r.op=o.seq WHERE action='RETAIN'"));
        assertEquals(Status.FAILED, lookup(state.candidate()).status());
    }

    @Test void int01RetainCommitsImageParticipantAndReceiptOnce() throws Exception {
        var prepared = prepare();
        var view = value(run(local -> local.retain(prepared.candidateId())));
        var row = read(prepared.taskId()).candidate();
        assertEquals(prepared.preparationId(), row.preparationId());
        assertEquals(prepared.resourceId(), view.image());
        assertEquals(shot, view.source().shot());
        assertEquals(prepared.candidateId(), view.source().candidate());
        assertEquals(view, value(run(local -> local.retain(prepared.candidateId()))));
        assertSingle(row);
        assertOriginal(row);
    }

    enum Rejection { TASK, CANDIDATE, PREPARATION, RESOURCE, CLOSED, CANCELLED, FAILED_CANDIDATE }

    @ParameterizedTest @EnumSource(Rejection.class)
    void int02ParticipantRejectsInvalidIdentityOrState(Rejection reason) throws Exception {
        var previous = preview("清晨");
        var first = value(run(local -> local.generate(previous, id())));
        var untouched = read(first.source().task());
        var row = intent();
        TaskId task = row.taskId();
        CandidateId candidate = row.candidateId();
        var resource = row.resourceId();
        var preparation = row.preparationId();
        switch (reason) {
            case TASK -> task = new TaskId(randomUUID());
            case CANDIDATE -> candidate = new CandidateId(randomUUID());
            case PREPARATION -> preparation = value(runtime.resources().prepare(session,
                    directory.resolve(".generation-responses").resolve(row.tempRef()))).preparation();
            case RESOURCE -> {
                var file = root.resolve("other.png");
                assertTrue(ImageIO.write(new BufferedImage(12, 12, BufferedImage.TYPE_INT_RGB), "png", file.toFile()));
                var other = value(runtime.resources().prepare(session, file));
                assertNotEquals(resource, other.image().id());
                preparation = other.preparation();
                resource = other.image().id();
            }
            case CLOSED -> assertTrue(waitFor(change(() -> repository.updateDelivery(session, row.taskId(), 1,
                    AttemptRecord.Phase.DELIVERING, AttemptRecord.Phase.CLOSED, AttemptRecord.DeliveryState.READY,
                    Instant.now(), null, "已结束"))));
            case CANCELLED -> assertTrue(waitFor(cancel(row)));
            case FAILED_CANDIDATE -> assertTrue(waitFor(change(() -> repository.markCandidateRetainFailed(session,
                    row.candidateId(), row.retainOperationId(), "STATE_CONFLICT", "已结束"))));
        }
        var before = read(row.taskId());
        int seen = module.calls.get();
        var invalid = new Incoming(task, 1, 1, candidate, resource, preparation);
        var rejected = waitFor(runtime.candidates().retain(command(row), invalid));
        assertEquals(Code.STATE_CONFLICT, rejected.problem().code());
        assertEquals(seen + 1, module.calls.get(), "must reach the real participant");
        assertEquals(rejected, lookup(row));
        if (reason == Rejection.TASK || reason == Rejection.CANDIDATE
                || reason == Rejection.PREPARATION || reason == Rejection.RESOURCE) {
            var pending = value(runtime.pending(runtime.session())).stream()
                    .filter(item -> item.key().equals(key(row))).findFirst().orElseThrow();
            assertFalse(waitFor(module.real.applyRetain(session, pending, rejected)));
            assertEquals(Status.UNKNOWN, waitFor(run(local -> local.reconcileRetained(row.candidateId()))).status());
        }
        assertEquals(before, read(row.taskId()));
        assertEquals(1, count("resource_hold WHERE purpose='CANDIDATE'"));
        assertEquals(1, count("operation o JOIN receipt r ON r.op=o.seq WHERE action='RETAIN'"));
        assertEquals(0, count("resource_hold WHERE purpose='PENDING'"));
        var after = read(first.source().task());
        assertEquals(untouched.candidate(), after.candidate());
        assertEquals(untouched.attempt(), after.attempt());
        assertEquals(untouched.task(), after.task());
        assertEquals(2, calls());
    }

    @Test void int03CoreFaultAfterRealAttachRollsBackBeforeSeparateFailureCleanup() throws Exception {
        var row = intent();
        var before = read(row.taskId());
        failOccupy();
        var rejected = waitFor(runtime.candidates().retain(command(row), incoming(row)));
        assertEquals(Code.PERSISTENCE_ERROR, rejected.problem().code());
        assertAvailable(waitFor(module.attached));
        assertEquals(before, read(row.taskId()));
        assertTrue(before.busy());
        assertEquals(1, count("preparation WHERE state='HELD' AND locked_op IS NULL"));
        assertEquals(0, count("resource_hold WHERE purpose IN ('CANDIDATE','PENDING')"));
        assertEquals(0, count("operation o JOIN receipt r ON r.op=o.seq WHERE action='RETAIN'"));
        assertEquals(rejected, lookup(row));
        ddl("DROP TRIGGER fail_occupy");
        assertEquals(rejected.problem(), waitFor(run(local -> local.reconcileRetained(row.candidateId()))).problem());
        assertFailed(read(row.taskId()));
        assertEquals(1, count("preparation WHERE state='RELEASED'"));
        assertOriginal(row);
        assertEquals(1, calls());
    }

    @Test void int04SameKeyReturnsOriginalReceiptDifferentInputIsRejected() {
        var row = intent();
        var write = command(row);
        var result = value(runtime.candidates().retain(write, incoming(row)));
        var committed = read(row.taskId());
        assertEquals(result, value(runtime.candidates().retain(write, incoming(row))));
        var changed = new Incoming(row.taskId(), 1, 1, new CandidateId(randomUUID()),
                row.resourceId(), row.preparationId());
        var conflict = waitFor(runtime.candidates().retain(write, changed));
        assertEquals(Code.OPERATION_MISMATCH, conflict.problem().code());
        assertEquals(result, lookup(row).value());
        assertEquals(committed, read(row.taskId()));
        assertSingle(row);
    }

    @Test void int05LostCallerResponseUsesOriginalLookupAndRetriesOnlyAcknowledgement() throws Exception {
        var prepared = prepare();
        module.pause = true;
        var done = new CompletableFuture<Void>();
        var caller = run(local -> local.retain(prepared.candidateId()).whenComplete((v, error) -> done.complete(null)))
                .toCompletableFuture();
        var row = waitFor(module.attached).candidate();
        assertTrue(caller.cancel(false)); // Abandon the caller's wait only. Let the real transaction commit.
        module.proceed.complete(null);
        waitFor(done);
        assertTrue(caller.isCancelled());
        var pending = value(runtime.pending(runtime.session())).getFirst();
        assertEquals(key(row), pending.key());
        var delivery = new ReceiptDelivery(runtime.session(), key(row), runtime, runtime.commands(),
                Runnable::run, () -> true);
        var outcome = waitFor(delivery.lookup()).orElseThrow();
        assertEquals(lookup(row), outcome);
        assertTrue(waitFor(module.real.applyRetain(session, pending, outcome)));
        var applications = new AtomicInteger();
        ddl("""
                CREATE TRIGGER block_ack BEFORE UPDATE OF delivered ON operation
                WHEN NEW.action='RETAIN' BEGIN SELECT RAISE(ABORT,'ack'); END""");
        assertFalse(waitFor(delivery.deliver(r -> applications.incrementAndGet())));
        assertEquals(List.of(pending), value(runtime.pending(runtime.session())));
        ddl("DROP TRIGGER block_ack");
        assertTrue(waitFor(delivery.deliver(r -> applications.incrementAndGet())));
        assertTrue(value(runtime.pending(runtime.session())).isEmpty());
        assertEquals(1, applications.get());
        assertEquals(row, read(row.taskId()).candidate());
        assertSingle(row);
    }

    @Test void int06RecoverLocalPrepareAfterStorageFaultWithoutHoldingWindowOrResending() throws Exception {
        var preview = preview("临时存储故障");
        ddl("""
                CREATE TRIGGER fail_prepare BEFORE INSERT ON preparation
                BEGIN SELECT RAISE(ABORT,'prepare'); END""");
        assertEquals(Status.FAILED, waitFor(run(local -> local.generate(preview, id()))).status());
        var before = read(preview.taskId());
        assertEquals(CandidateRecord.State.TEMP_READY, before.candidate().state());
        assertEquals(AttemptRecord.DeliveryState.FAILED_RETRYABLE, before.attempt().deliveryState());
        assertEquals(1, calls());
        ddl("DROP TRIGGER fail_prepare");
        value(runtime.close(session));
        session = value(runtime.open(null, session.project(), directory)).session();
        var ready = value(run(local -> local.recoverPreparation(preview.taskId(), 1)));
        assertEquals(before.candidate().candidateId(), ready.candidateId());
        value(run(local -> local.retain(ready.candidateId())));
        assertAvailable(read(preview.taskId()));
        assertEquals(1, count("gen_call"));
        assertEquals(0, calls());
    }

    @Test void b24ReopenAfterFetchFailureRollbackRetainsOriginalCandidateOnce() throws Exception {
        var preview = preview("下载失败写回中断");
        var confirmation = id();
        var task = value(run(local -> local.submit(preview, confirmation))).task();
        var clock = Clock.systemUTC();
        var cache = new EndpointCapabilityCache();
        var guard = new CredentialGuard(runtime.credentials(), cache);
        var connections = new ConnectionService(cache, guard, setting -> fail("unexpected probe"), clock);
        var reference = new RemoteImage("https://example.invalid/mock.png", Media.PNG);
        var provider = new ImageProviderAdapter() {
            final AtomicInteger sends = new AtomicInteger();
            @Override public Mode mode() { return Mode.MOCK; }
            @Override public CompletionStage<ProviderResult> submit(ProviderRequest request, CredentialGuard ignored) {
                sends.incrementAndGet();
                return CompletableFuture.completedFuture(new ProviderResult(
                        SendIntentRecord.SendEvidence.PROVIDER_RESPONSE,
                        AttemptRecord.RemoteOutcome.SUCCEEDED, List.of(), "mock", null, 200, null, null,
                        null, null, null, 1, null, null, "MOCK", List.of(reference)));
            }
        };
        var sender = new SendIntentCoordinator(repository, module.transactions, runtime.platform(), runtime.queries(),
                connections, guard, provider, clock);
        value(run(local -> sender.dispatch(session, task)));
        var candidate = read(task).candidate().candidateId();

        var png = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(3, 4, BufferedImage.TYPE_INT_RGB), "png", png));
        var gets = new AtomicInteger();
        Supplier<RemoteImageDownloadService> downloads = () -> new RemoteImageDownloadService(repository,
                module.transactions, (url, media) -> {
                    assertEquals(reference.url(), url);
                    return CompletableFuture.completedFuture(gets.incrementAndGet() == 1
                            ? org.panelweft.core.Results.fail(Code.PROVIDER_UNAVAILABLE)
                            : org.panelweft.core.Results.ok(new RawImage(media, png.toByteArray())));
                }, new ResponseLandingService(repository, module.transactions, module,
                        new ResponseStore(directory.resolve(".generation-responses")), clock), clock);

        // Abort after markRemoteFetchFailed has cleared the claim in the same transaction.
        ddl("""
                CREATE TRIGGER refuse_fetch_failure BEFORE UPDATE OF delivery_state ON gen_attempt
                WHEN NEW.delivery_state='FAILED_RETRYABLE' BEGIN SELECT RAISE(ABORT,'delivery'); END""");
        var failed = waitFor(run(local -> downloads.get().download(session, task, 1)));
        assertEquals(Status.FAILED, failed.status());
        assertEquals(Code.PERSISTENCE_ERROR, failed.problem().code());
        var before = read(task);
        assertEquals(CandidateRecord.State.EXPECTED, before.candidate().state());
        assertEquals(AttemptRecord.DeliveryState.RETRIEVING, before.attempt().deliveryState());
        assertEquals(1, count("gen_remote_image WHERE fetch_claim IS NOT NULL AND last_fetch_error IS NULL"));
        ddl("DROP TRIGGER refuse_fetch_failure");

        var old = session;
        value(runtime.close(old));
        session = value(runtime.open(null, old.project(), directory)).session();
        assertNotEquals(old, session);
        assertEquals(before, read(task));
        var ready = value(run(local -> downloads.get().download(session, task, 1)));
        assertEquals(candidate, ready.candidateId());
        var view = value(run(local -> local.retain(candidate)));
        assertEquals(view, value(run(local -> local.retain(candidate))));
        var after = read(task);
        assertAvailable(after);
        assertEquals(confirmation, after.task().submitOperationId());
        assertEquals(confirmation, after.attempt().operationId());
        assertEquals(1, count("gen_remote_image WHERE fetch_attempt_count=2 "
                + "AND fetch_claim IS NULL AND fetched_at IS NOT NULL"));
        assertEquals(2, gets.get());
        assertEquals(1, provider.sends.get());
        assertEquals(0, calls());
        assertEquals(1, module.calls.get());
        for (var table : List.of("gen_call", "gen_candidate", "preparation", "operation WHERE action='RETAIN'")) {
            assertEquals(1, count(table), table);
        }
    }

    @Test void int06RestartBeforeOperationAllocationRechecksBytesWithoutNewInference() throws Exception {
        var row = prepare();
        value(runtime.close(session));
        runtime.close();
        runtime = ProjectRuntime.production(root.resolve("catalog"));
        session = value(runtime.open(null, session.project(), directory)).session();
        assertEquals(1, count("preparation WHERE state='RELEASED'"));
        assertEquals(Code.SESSION_INVALID, waitFor(run(local -> local.retain(row.candidateId()))).problem().code());
        var fresh = value(run(local -> local.recoverPreparation(row.taskId(), 1)));
        assertNotEquals(row.preparationId(), fresh.preparationId());
        assertEquals(row.candidateId(), fresh.candidateId());
        assertEquals(row.resourceId(), fresh.resourceId());
        assertNull(fresh.retainOperationId());
        assertEquals(fresh, value(run(local -> local.recoverPreparation(row.taskId(), 1))));
        value(run(local -> local.retain(row.candidateId())));
        assertAvailable(read(row.taskId()));
        assertOriginal(row);
        assertEquals(1, count("preparation WHERE state='CONSUMED'"));
        assertEquals(1, count("resource"));
        assertEquals(1, count("gen_call"));
        assertEquals(1, count("resource_hold WHERE purpose='CANDIDATE'"));
        assertEquals(0, calls());
    }

    @Test void int06UnknownRetainsProtectionUntilExclusiveRestartProvesRollback() throws Exception {
        var prepared = prepare();
        failOccupy();
        ddl("""
                CREATE TRIGGER block_terminal BEFORE UPDATE OF status ON operation
                WHEN NEW.action='RETAIN' AND NEW.status='FAILED' BEGIN SELECT RAISE(ABORT,'finish'); END""");
        assertEquals(Status.UNKNOWN, waitFor(run(local -> local.retain(prepared.candidateId()))).status());
        var unresolved = read(prepared.taskId());
        var row = unresolved.candidate();
        assertEquals(Status.UNKNOWN, lookup(row).status());
        assertEquals(Status.UNKNOWN, waitFor(run(local -> local.reconcileRetained(row.candidateId()))).status());
        assertEquals(Status.UNKNOWN, waitFor(run(local -> local.retain(row.candidateId()))).status());
        assertEquals(unresolved, read(row.taskId()));
        assertEquals(CandidateRecord.State.RETAIN_PENDING, row.state());
        assertTrue(unresolved.busy());
        assertEquals(1, count("preparation WHERE state='HELD' AND locked_op IS NOT NULL"));
        assertEquals(1, count("resource_hold WHERE purpose='PENDING'"));
        assertEquals(0, count("resource_hold WHERE purpose='CANDIDATE'"));
        assertEquals(1, calls());
        ddl("DROP TRIGGER block_terminal");
        ddl("DROP TRIGGER fail_occupy");
        value(runtime.close(session));
        runtime.close();
        runtime = ProjectRuntime.production(root.resolve("catalog"));
        session = value(runtime.open(null, session.project(), directory)).session();
        var failed = lookup(row);
        assertEquals(Status.FAILED, failed.status());
        assertEquals(1, count("preparation WHERE state='RELEASED'"));
        assertEquals(unresolved, read(row.taskId()));
        var pending = value(runtime.pending(runtime.session())).getFirst();
        assertEquals(key(row), pending.key());
        assertTrue(waitFor(runtime.localGeneration().orElseThrow().applyRetain(session, pending, failed)));
        var finalized = read(row.taskId());
        assertFailed(finalized);
        assertEquals(row.retainOperationId(), finalized.candidate().retainOperationId());
        assertOriginal(row);
        assertEquals(0, calls());
        assertEquals(1, count("gen_call"));
        assertEquals(1, count("resource"));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void int07DefinitiveFailureFreesSlotAndDoesNotInventRelease(boolean blockRelease) throws Exception {
        var prepared = prepare();
        failOccupy();
        if (blockRelease) ddl("""
                CREATE TRIGGER block_release BEFORE UPDATE OF state ON preparation
                WHEN NEW.state='RELEASED' BEGIN SELECT RAISE(ABORT,'release'); END""");
        var failed = waitFor(run(local -> local.retain(prepared.candidateId())));
        assertEquals(blockRelease ? Status.UNKNOWN : Status.FAILED, failed.status());
        var state = read(prepared.taskId());
        assertFailed(state);
        var row = state.candidate();
        var pending = value(runtime.pending(runtime.session())).getFirst();
        var original = lookup(row);
        if (blockRelease) {
            assertEquals(1, count("preparation WHERE state='HELD'"));
            assertFalse(waitFor(module.real.applyRetain(session, pending, original)));
            ddl("DROP TRIGGER block_release");
        }
        assertTrue(waitFor(module.real.applyRetain(session, pending, original)));
        assertEquals(1, count("preparation WHERE state='RELEASED'"));
        ddl("DROP TRIGGER fail_occupy");
        assertEquals(Code.STATE_CONFLICT, waitFor(run(local -> local.retain(row.candidateId()))).problem().code());
        assertEquals(state, read(row.taskId()));
        assertEquals(1, module.calls.get());
        assertEquals(1, calls());
        assertOriginal(row);
        var next = preview("下一次的独立构图");
        var other = value(run(local -> local.generate(next, id())));
        assertNotEquals(row.candidateId(), other.source().candidate());
        assertAvailable(read(next.taskId()));
        assertEquals(2, calls());
        assertEquals(2, count("gen_call"));
        assertEquals(1, count("resource_hold WHERE purpose='CANDIDATE'"));
        assertEquals(original, lookup(row));
    }

    @Test void int07PreAcceptanceRejectionHasNoTerminalReceiptOrCleanup() throws Exception {
        var row = prepare();
        ddl("""
                CREATE TRIGGER refuse BEFORE INSERT ON operation
                WHEN NEW.action='RETAIN' BEGIN SELECT RAISE(ABORT,'accept'); END""");
        var result = waitFor(run(local -> local.retain(row.candidateId())));
        assertEquals(Status.UNKNOWN, result.status());
        var before = read(row.taskId());
        assertNotNull(before.candidate().retainOperationId());
        assertEquals(Status.UNKNOWN, lookup(before.candidate()).status());
        assertTrue(before.busy());
        assertEquals(CandidateRecord.State.RETAIN_PENDING, before.candidate().state());
        assertEquals(1, count("preparation WHERE state='HELD' AND locked_op IS NULL"));
        assertEquals(0, count("operation WHERE action='RETAIN'"));
        assertEquals(0, module.calls.get());
        ddl("DROP TRIGGER refuse");
        assertEquals(Status.UNKNOWN, waitFor(run(local -> local.reconcileRetained(row.candidateId()))).status());
        assertEquals(before, read(row.taskId()));
        assertEquals(1, calls());
    }

    /** P1 cancellation UI is absent. Race B's real conditional task transition on the same project writer. */
    private CompletionStage<Boolean> cancel(CandidateRecord row) {
        return change(() -> repository.updateTaskStatus(session, row.taskId(), TaskState.RUNNING,
                TaskState.CANCELLED, Instant.now(), "取消已确认"));
    }

    @Test void int08ConcurrentRetainLookupCancelAndLateResponseAreSerialized() {
        var prepared = prepare();
        module.pause = true;
        var first = run(local -> local.retain(prepared.candidateId()));
        var tentative = waitFor(module.attached);
        assertAvailable(tentative);
        var row = tentative.candidate();
        var concurrent = run(local -> local.retain(row.candidateId()));
        var duplicate = runtime.candidates().retain(command(row), incoming(row));
        var cancellation = cancel(row);
        try {
            assertEquals(Status.UNKNOWN, lookup(row).status());
            assertEquals(Status.UNKNOWN, waitFor(run(local -> local.reconcileRetained(row.candidateId()))).status());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, read(row.taskId()).candidate().state());
            assertEquals(0, count("resource_hold WHERE purpose='CANDIDATE'"));
            assertEquals(Code.RESOURCE_BUSY, waitFor(runtime.reconcile(session)).problem().code());
            assertEquals(Code.STATE_CONFLICT, waitFor(runtime.close(session)).problem().code());
        } finally {
            module.proceed.complete(null);
        }
        assertEquals(value(first), value(concurrent));
        assertEquals(lookup(row).value(), value(duplicate));
        assertFalse(waitFor(cancellation));
        assertEquals(Status.FAILED, waitFor(run(local -> local.land(response))).status());
        assertEquals(tentative, read(row.taskId()));
        assertSingle(row);
    }

    @Test void int08DoubleConfirmationAndLateDispatchNeverRepeatInference() {
        var preview = preview("黄昏");
        var confirmation = id();
        var first = run(local -> local.submit(preview, confirmation));
        var second = run(local -> local.submit(preview, confirmation));
        assertEquals(value(first), value(second));
        var outcome = value(run(local -> local.dispatch(preview.taskId())));
        assertEquals(Code.STATE_CONFLICT, waitFor(runtime.close(session)).problem().code());
        var row = value(run(local -> local.land(outcome)));
        var result = value(run(local -> local.retain(row.candidateId())));
        assertEquals(result, value(run(local -> local.generate(preview, confirmation))));
        assertNotEquals(Status.OK, waitFor(run(local -> local.dispatch(preview.taskId()))).status());
        assertSingle(read(row.taskId()).candidate());
    }

    @Test void i09DirectWorkspaceOperationBlocksRecoveryAndCloseEvenAfterTheWaiterCancels() {
        var direct = directGeneration();
        var consent = new AtomicInteger();
        runtime.confirmDetach(() -> {
            consent.incrementAndGet();
            return CompletableFuture.completedFuture(org.panelweft.core.Results.ok(true));
        });
        module.beforeAcceptance = true;
        var first = preview("月下航行");
        var submitted = direct.generate(first, id());
        waitFor(module.submitting);
        try {
            assertTrue(submitted.toCompletableFuture().cancel(false));
            assertEquals(Code.RESOURCE_BUSY, waitFor(runtime.reconcile(session)).problem().code());
            assertEquals(Code.STATE_CONFLICT, waitFor(runtime.close(session)).problem().code());
            assertEquals(0, consent.get());
            assertSame(direct, directGeneration());
        } finally {
            module.accept.complete(null);
        }
        assertEquals(first.taskId(), value(submitted).source().task());
        var second = preview("日出航行");
        var task = value(direct.submit(second, id()));
        assertEquals(Code.STATE_CONFLICT, waitFor(runtime.generation().orElseThrow()
                .reconcile(session, task.task(), 2)).problem().code());
        assertEquals(TaskState.FAILED, value(runtime.generation().orElseThrow()
                .reconcile(session, task.task(), 1)).state());
        assertEquals(1, direct.calls());
        value(runtime.close(session));
        assertNotEquals(Status.OK, waitFor(direct.submit(second, id())).status());
    }

    @Test void i09FailedProjectLockThawsTheSameInstanceAndKeepsItsUnsentPreview() {
        var direct = directGeneration();
        var frozen = preview("潮汐");
        try (var other = ProjectRuntime.production(root.resolve("other-home"))) {
            var project = value(other.create(new CreateProject(new ProjectId(randomUUID()), id(),
                    root.resolve("locked"), "已打开", null)));
            var otherSession = value(other.open(null, project.id(), project.directory())).session();
            assertNotEquals(Status.OK, waitFor(runtime.open(session, project.id(), project.directory())).status());
            assertEquals(session, runtime.session().orElseThrow());
            assertSame(direct, directGeneration());
            assertEquals(frozen.taskId(), value(direct.generate(frozen, id())).source().task());
            assertEquals(1, direct.calls());
            assertNotEquals(Status.OK, waitFor(other.generation().orElseThrow()
                    .status(new Query(otherSession, randomUUID()), frozen.taskId())).status());
            value(other.close(otherSession));
        }
        value(runtime.close(session));
    }

    @Test void int08CancellationWinsWriterBeforeAttach() {
        var row = intent();
        var entered = new CompletableFuture<Void>();
        var proceed = new CompletableFuture<Void>();
        var cancellation = change(() -> {
            boolean won = repository.updateTaskStatus(session, row.taskId(), TaskState.RUNNING,
                    TaskState.CANCELLED, Instant.now(), "取消已确认");
            entered.complete(null);
            waitFor(proceed);
            return won;
        });
        waitFor(entered);
        var retain = runtime.candidates().retain(command(row), incoming(row));
        proceed.complete(null);
        assertTrue(waitFor(cancellation));
        assertEquals(Status.FAILED, waitFor(retain).status());
        assertEquals(TaskState.CANCELLED, read(row.taskId()).task().state());
        assertEquals(CandidateRecord.State.RETAIN_PENDING, read(row.taskId()).candidate().state());
        assertEquals(0, count("resource_hold WHERE purpose IN ('CANDIDATE','PENDING')"));
        var failure = lookup(row);
        assertEquals(Status.FAILED, failure.status());
        assertEquals(failure.problem(), waitFor(run(local -> local.reconcileRetained(row.candidateId()))).problem());
        var after = read(row.taskId());
        assertEquals(TaskState.CANCELLED, after.task().state());
        assertEquals(CandidateRecord.State.RETAIN_FAILED, after.candidate().state());
        assertFalse(after.busy());
        assertEquals(1, count("preparation WHERE state='RELEASED'"));
        assertEquals(1, calls());
    }

    private void refuseAcceptance() throws Exception {
        ddl("""
                CREATE TRIGGER refuse_retain BEFORE INSERT ON operation
                WHEN NEW.action='RETAIN' BEGIN SELECT RAISE(ABORT,'before acceptance'); END""");
    }

    @Test void int09OnlyExclusiveCheckCanResumeTheOriginalUnacceptedCommand() throws Exception {
        var row = prepare();
        refuseAcceptance();
        assertEquals(Status.UNKNOWN, waitFor(run(local -> local.retain(row.candidateId()))).status());
        var before = read(row.taskId());
        var intended = before.candidate();
        assertNotNull(intended.retainOperationId());
        assertEquals(Status.UNKNOWN, lookup(intended).status());
        assertTrue(before.busy());
        assertEquals(0, count("operation WHERE action='RETAIN'"));
        assertTrue(value(runtime.pending(runtime.session())).isEmpty());
        var blocked = preview("仍在占用");
        assertEquals(Code.RESOURCE_BUSY, waitFor(run(local -> local.submit(blocked, id()))).problem().code());
        assertEquals(Status.UNKNOWN, waitFor(runtime.reconcile(session)).status());
        assertEquals(before, read(row.taskId()));
        assertEquals(1, count("preparation WHERE state='HELD' AND locked_op IS NULL"));
        assertEquals(0, count("resource_hold WHERE purpose IN ('CANDIDATE','PENDING')"));
        ddl("DROP TRIGGER refuse_retain");
        value(runtime.reconcile(session));
        var after = read(row.taskId());
        value(runtime.reconcile(session));
        assertEquals(after, read(row.taskId()));
        assertEquals(intended.retainOperationId(), after.candidate().retainOperationId());
        assertEquals(row.preparationId(), after.candidate().preparationId());
        assertEquals(lookup(intended).value(), value(runtime.candidates().retain(command(intended), incoming(intended))));
        assertSingle(after.candidate());
        assertOriginal(after.candidate());
        var next = preview("另一次确认");
        value(run(local -> local.generate(next, id())));
        assertAvailable(read(next.taskId()));
        assertEquals(2, count("gen_call"));
    }

    @Test void int10ActiveBeforeAndAfterAcceptanceCannotBeDisplacedByRecovery() throws Exception {
        var row = prepare();
        module.beforeAcceptance = true;
        module.pause = true;
        var first = run(local -> local.retain(row.candidateId()));
        var write = waitFor(module.submitting);
        var before = read(row.taskId());
        assertEquals(write, command(before.candidate()));
        assertEquals(0, count("operation WHERE action='RETAIN'"));
        assertTrue(before.busy());
        assertEquals(Status.UNKNOWN, waitFor(run(local -> local.retain(row.candidateId()))).status());
        assertEquals(Code.RESOURCE_BUSY, waitFor(runtime.reconcile(session)).problem().code());
        assertEquals(before, read(row.taskId()));
        assertEquals(1, count("preparation WHERE state='HELD' AND locked_op IS NULL"));
        module.accept.complete(null);
        waitFor(module.attached);
        try {
            assertEquals(Code.RESOURCE_BUSY, waitFor(runtime.reconcile(session)).problem().code());
            assertEquals(1, count("operation WHERE action='RETAIN' AND status='UNKNOWN'"));
            assertEquals(1, count("preparation WHERE state='HELD' AND locked_op IS NOT NULL"));
            assertEquals(1, count("resource_hold WHERE purpose='PENDING'"));
            assertEquals(before, read(row.taskId()));
        } finally {
            module.proceed.complete(null);
        }
        assertEquals(row.candidateId(), value(first).source().candidate());
        value(runtime.reconcile(session));
        assertSingle(read(row.taskId()).candidate());
        assertOriginal(row);
    }

    private State interruptPreparedWrite() throws Exception {
        var preview = preview("准备结果未写回");
        var task = value(run(local -> local.submit(preview, id())));
        response = value(run(local -> local.dispatch(task.task())));
        ddl("""
                CREATE TRIGGER refuse_prepared BEFORE UPDATE OF state ON gen_candidate
                WHEN OLD.state='PREPARING' AND NEW.state='RETAIN_PENDING'
                BEGIN SELECT RAISE(ABORT,'lost delivery'); END""");
        assertEquals(Status.UNKNOWN, waitFor(run(local -> local.land(response))).status());
        var before = read(task.task());
        assertTrue(before.busy());
        assertEquals(TaskState.RUNNING, before.task().state());
        assertEquals(AttemptRecord.Phase.DELIVERING, before.attempt().phase());
        assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, before.attempt().remoteOutcome());
        assertEquals(CandidateRecord.State.PREPARING, before.candidate().state());
        assertNull(before.candidate().preparationId());
        assertNull(before.candidate().retainOperationId());
        assertEquals(1, count("gen_candidate WHERE preparation_session=?", session.id().value().toString()));
        assertEquals(1, count("preparation WHERE state='HELD' AND locked_op IS NULL"));
        assertEquals(0, count("operation WHERE action='RETAIN'"));
        assertEquals(1, calls());
        return before;
    }

    @Test void int14PreparedWriteRetryReusesTheExactDeliveredToken() throws Exception {
        var before = interruptPreparedWrite();
        var token = SqliteProjectStorage.inspect(directory, () ->
                sql().query("SELECT id FROM preparation", r -> r.getString(1)).getFirst());
        assertEquals(Status.UNKNOWN, waitFor(runtime.reconcile(session)).status());
        assertEquals(before, read(before.task().taskId()));
        assertEquals(1, count("preparation"));
        ddl("DROP TRIGGER refuse_prepared");
        value(runtime.reconcile(session));
        var saved = read(before.task().taskId()).candidate();
        assertEquals(before.candidate().candidateId(), saved.candidateId());
        assertEquals(token, saved.preparationId().value().toString());
        assertSingle(saved);
        assertOriginal(saved);
    }

    @Test void int15ConcurrentRecoveryAndCancelledWaiterCannotDetachTheWriter() throws Exception {
        var direct = directGeneration();
        var before = interruptPreparedWrite();
        ddl("DROP TRIGGER refuse_prepared");
        module.pause = true;
        var recovery = runtime.reconcile(session);
        var saved = waitFor(module.attached).candidate();
        try {
            assertTrue(recovery.toCompletableFuture().cancel(false));
            for (int i = 0; i < 3; i++) {
                assertEquals(Code.STATE_CONFLICT, waitFor(runtime.reconcile(session)).problem().code());
            }
            assertEquals(Code.RESOURCE_BUSY, waitFor(run(local -> local.retain(saved.candidateId()))).problem().code());
            assertEquals(Code.RESOURCE_BUSY, waitFor(direct.status(saved.taskId())).problem().code());
            assertEquals(Code.STATE_CONFLICT, waitFor(runtime.close(session)).problem().code());
            assertTrue(read(saved.taskId()).busy());
            assertEquals(1, count("preparation WHERE state='HELD' AND locked_op IS NOT NULL"));
            assertEquals(1, count("resource_hold WHERE purpose='PENDING'"));
            assertEquals(0, count("resource_hold WHERE purpose='CANDIDATE'"));
        } finally {
            module.proceed.complete(null);
        }
        value(recovery);
        value(runtime.reconcile(session));
        assertEquals(saved, read(saved.taskId()).candidate());
        assertEquals(before.candidate().candidateId(), saved.candidateId());
        assertSingle(saved);
        assertOriginal(saved);
    }

    @Test void int15ProjectSwitchCannotRecoverOrApplyAnOldSessionResponse() throws Exception {
        var before = interruptPreparedWrite();
        ddl("DROP TRIGGER refuse_prepared");
        var old = session;
        var other = value(runtime.create(new CreateProject(new ProjectId(randomUUID()), id(),
                root.resolve("other"), "隔离", null)));
        var next = value(runtime.open(old, other.id(), other.directory())).session();
        assertEquals(Code.SESSION_INVALID, waitFor(runtime.reconcile(old)).problem().code());
        value(runtime.reconcile(next));
        assertTrue(value(runtime.pending(runtime.session())).isEmpty());
        assertEquals(0, SqliteProjectStorage.inspect(other.directory(), () ->
                sql().query("SELECT COUNT(*) FROM gen_candidate", r -> r.getInt(1)).getFirst()));
        assertEquals(before, read(before.task().taskId()));
        session = value(runtime.open(next, old.project(), directory)).session();
        assertNotEquals(session, old);
        assertEquals(Code.SESSION_INVALID, waitFor(runtime.reconcile(old)).problem().code());
        assertEquals(Code.STATE_CONFLICT, waitFor(run(local -> local.land(response))).problem().code());
        value(runtime.reconcile(session));
        var after = read(before.task().taskId());
        assertAvailable(after);
        assertEquals(before.candidate().candidateId(), after.candidate().candidateId());
        assertOriginal(after.candidate());
        assertEquals(1, count("gen_call"));
        assertEquals(1, count("resource"));
        assertEquals(1, count("preparation WHERE state='RELEASED'"));
        assertEquals(1, count("preparation WHERE state='CONSUMED'"));
        assertEquals(1, count("resource_hold WHERE purpose='CANDIDATE'"));
        assertEquals(0, calls());
    }

    @ParameterizedTest @ValueSource(strings = {"missing", "short", "digest", "wrongCandidate"})
    void int15DamagedResponseAfterRestartClosesOnlyLocalDelivery(String damage) throws Exception {
        var before = interruptPreparedWrite();
        ddl("DROP TRIGGER refuse_prepared");
        value(runtime.close(session));
        var file = directory.resolve(".generation-responses").resolve(before.candidate().tempRef());
        var bytes = Files.readAllBytes(file);
        switch (damage) {
            case "missing" -> Files.delete(file);
            case "short" -> Files.write(file, new byte[]{1});
            case "digest" -> {
                bytes[bytes.length - 1] ^= 1;
                Files.write(file, bytes);
            }
            case "wrongCandidate" -> {
                var wrong = "response-" + randomUUID() + ".png";
                Files.copy(file, file.resolveSibling(wrong));
                ddl("UPDATE gen_candidate SET temp_ref='" + wrong + "'");
            }
        }
        session = value(runtime.open(null, session.project(), directory)).session();
        assertEquals(Code.RESOURCE_UNREADABLE, waitFor(runtime.reconcile(session)).problem().code());
        var after = read(before.task().taskId());
        assertFalse(after.busy());
        assertEquals(CandidateRecord.State.UNREADABLE, after.candidate().state());
        assertEquals(before.candidate().candidateId(), after.candidate().candidateId());
        assertEquals(TaskState.FAILED, after.task().state());
        assertEquals(AttemptRecord.Phase.CLOSED, after.attempt().phase());
        assertEquals(AttemptRecord.DeliveryState.UNRECOVERABLE, after.attempt().deliveryState());
        assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, after.attempt().remoteOutcome());
        assertEquals(1, count("preparation WHERE state='RELEASED'"));
        assertEquals(0, count("preparation WHERE state='HELD'"));
        assertEquals(0, count("operation WHERE action='RETAIN'"));
        assertEquals(0, count("resource_hold WHERE purpose IN ('CANDIDATE','PENDING')"));
        assertEquals(1, count("gen_call"));
        assertEquals(0, calls());
        value(runtime.reconcile(session));
        assertEquals(after, read(before.task().taskId()));
        var next = preview("可继续");
        value(run(local -> local.generate(next, id())));
        assertAvailable(read(next.taskId()));
    }

    @Test void int14LostWriterCanRefreshWithTheUndeliveredResponseStillProtected() throws Exception {
        var preview = preview("写入器中断");
        var task = value(run(local -> local.submit(preview, id())));
        response = value(run(local -> local.dispatch(task.task())));
        assertEquals(Code.RESOURCE_BUSY, waitFor(runtime.reconcile(session)).problem().code());
        assertEquals(Code.STATE_CONFLICT, waitFor(runtime.close(session)).problem().code());
        // SQLite itself aborts the transaction. JDBC cannot subsequently confirm rollback,
        // so persistence stops all connections until an exclusive refresh.
        ddl("""
                CREATE TRIGGER lose_writer BEFORE UPDATE OF state ON gen_candidate
                WHEN OLD.state='PREPARING' AND NEW.state='RETAIN_PENDING'
                BEGIN SELECT RAISE(ROLLBACK,'stop writer'); END""");
        assertEquals(Status.UNKNOWN, waitFor(run(local -> local.land(response))).status());
        assertEquals(Code.SESSION_INVALID, waitFor(runtime.pending(runtime.session())).problem().code());
        assertEquals(Code.STATE_CONFLICT, waitFor(runtime.close(session)).problem().code());
        var before = read(task.task());
        assertTrue(before.busy());
        assertEquals(CandidateRecord.State.PREPARING, before.candidate().state());
        assertEquals(1, count("preparation WHERE state='HELD'"));
        ddl("DROP TRIGGER lose_writer");
        value(runtime.reconcile(session));
        var row = read(task.task()).candidate();
        assertEquals(before.candidate().candidateId(), row.candidateId());
        assertSingle(row);
        assertOriginal(row);
        value(runtime.close(session));
    }

    @Test void int10AbandonedCoreWaitCannotPermanentlyBlockTheCoordinator() throws Exception {
        var row = intent();
        module.pause = true;
        var stage = runtime.candidates().retain(command(row), incoming(row));
        waitFor(module.attached);
        try {
            assertTrue(stage.toCompletableFuture().cancel(false));
            assertEquals(Code.RESOURCE_BUSY, waitFor(runtime.reconcile(session)).problem().code());
            assertTrue(read(row.taskId()).busy());
        } finally {
            module.proceed.complete(null);
        }
        assertEquals(key(row), value(stage).key());
        value(runtime.reconcile(session));
        assertSingle(row);
        assertOriginal(row);
    }

    @Test void int15ReplacementBetweenVerificationAndCoreReadCannotBecomeTheCandidate() throws Exception {
        var before = interruptPreparedWrite();
        ddl("DROP TRIGGER refuse_prepared");
        value(runtime.close(session));
        session = value(runtime.open(null, session.project(), directory)).session();
        module.swapBeforePrepare = true;
        value(runtime.reconcile(session));
        var rejected = read(before.task().taskId());
        assertFailed(rejected);
        assertEquals(Code.RESOURCE_UNREADABLE, lookup(rejected.candidate()).problem().code());
        assertEquals(before.candidate().downloadedSha256(), rejected.candidate().downloadedSha256());
        assertEquals(2, count("preparation WHERE state='RELEASED'"));
        assertEquals(1, count("gen_call"));
        assertEquals(0, calls());
        var original = SqliteProjectStorage.inspect(directory, () -> sql().query(
                "SELECT rel_path FROM resource WHERE sha256=?", r -> r.getString(1),
                before.candidate().downloadedSha256()).getFirst());
        assertArrayEquals(response.images().getFirst().bytes(), Files.readAllBytes(directory.resolve(original)));
    }

    @Test void int09InterruptedOldSessionCleanupCanRetryFromTheOriginalFailure() throws Exception {
        var row = intent();
        value(runtime.close(session));
        session = value(runtime.open(null, session.project(), directory)).session();
        var before = read(row.taskId());
        refuseAcceptance();
        assertNotEquals(Status.OK, waitFor(runtime.reconcile(session)).status());
        assertEquals(before, read(row.taskId()));
        assertEquals(Status.UNKNOWN, lookup(row).status());
        ddl("DROP TRIGGER refuse_retain");
        ddl("""
                CREATE TRIGGER block_cleanup BEFORE UPDATE OF state ON gen_candidate
                WHEN NEW.state='RETAIN_FAILED' BEGIN SELECT RAISE(ABORT,'cleanup'); END""");
        assertEquals(Status.UNKNOWN, waitFor(runtime.reconcile(session)).status());
        assertEquals(before, read(row.taskId()));
        var failed = lookup(row);
        assertEquals(Status.FAILED, failed.status());
        assertEquals(1, count("operation WHERE action='RETAIN'"));
        ddl("DROP TRIGGER block_cleanup");
        value(runtime.reconcile(session));
        assertFailed(read(row.taskId()));
        assertEquals(failed, lookup(row));
        assertEquals(1, count("operation WHERE action='RETAIN'"));
        assertEquals(1, count("gen_call"));
        assertEquals(0, calls());
        assertOriginal(row);
    }

    @Test void int17AdoptionLockAndLinkCommitOneGeneratedFrame() {
        var prepared = prepare();
        var view = value(run(local -> local.retain(prepared.candidateId())));
        var adoption = adoption(view);
        var write = new Write(session, id(), null, null, null);
        int beforeVersions = count("asset_version");

        var receipt = value(runtime.candidates().adopt(write, adoption));

        var adopted = read(prepared.taskId()).candidate();
        var saved = receipt.versions().getFirst().saved();
        assertEquals(CandidateRecord.State.ADOPTED, adopted.state());
        assertEquals(write.id(), adopted.adoptOperationId());
        assertEquals(saved.asset(), adopted.adoptedAssetId());
        assertEquals(saved.version(), adopted.adoptedVersionId());
        assertNotNull(adopted.adoptedAt());
        assertEquals(beforeVersions + 1, count("asset_version"));
        assertEquals(1, count("operation WHERE action='ADOPT'"));
        assertEquals(1, count("receipt r JOIN operation o ON o.seq=r.op WHERE o.action='ADOPT'"));
        assertEquals(receipt, value(runtime.candidates().adopt(write, adoption)));
        assertEquals(adopted, read(prepared.taskId()).candidate());
    }

    @Test void int17FailedLinkRollsBackCoreVersionAndLeavesCandidateAvailable() throws Exception {
        var prepared = prepare();
        var view = value(run(local -> local.retain(prepared.candidateId())));
        var adoption = adoption(view);
        var write = new Write(session, id(), null, null, null);
        var before = read(prepared.taskId());
        int beforeVersions = count("asset_version");
        ddl("""
                CREATE TRIGGER fail_adoption_link BEFORE UPDATE OF state ON gen_candidate
                WHEN NEW.state='ADOPTED' BEGIN SELECT RAISE(ABORT,'link'); END""");

        var failed = waitFor(runtime.candidates().adopt(write, adoption));

        assertNotEquals(Status.OK, failed.status());
        assertEquals(Code.PERSISTENCE_ERROR, failed.problem().code());
        assertEquals(before, read(prepared.taskId()));
        assertEquals(beforeVersions, count("asset_version"));
        assertEquals(1, count("operation WHERE action='ADOPT'"));
        assertEquals(0, count("receipt r JOIN operation o ON o.seq=r.op WHERE o.action='ADOPT'"));
        ddl("DROP TRIGGER fail_adoption_link");

        var receipt = value(runtime.candidates().adopt(
                new Write(session, id(), null, null, null), adoption));

        assertEquals(CandidateRecord.State.ADOPTED, read(prepared.taskId()).candidate().state());
        assertEquals(receipt.versions().getFirst().saved().asset(),
                read(prepared.taskId()).candidate().adoptedAssetId());
        assertEquals(beforeVersions + 1, count("asset_version"));
        assertEquals(2, count("operation WHERE action='ADOPT'"));
    }

    private static Adoption adoption(CandidateView view) {
        return new Adoption(view, "采用画格-" + view.source().candidate().value(),
                view.source().originalFrame(),
                view.source().inputs().stream().map(Link::input).toList(), "生成实际来源", "采用");
    }
}

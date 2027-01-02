package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.core.CandidateTransactions;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.GenerationPort;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.candidate.CandidateParticipantImpl;
import org.panelweft.generation.provider.*;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.generation.store.*;
import org.panelweft.generation.task.*;
import org.panelweft.persistence.Migration;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.core.Results.*;
import static org.panelweft.generation.LocalGeneration.MOCK;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Real Core, SQLite and image preparation. Both HTTP boundaries and credentials are strictly local. */
@Timeout(30)
class GenerationRuntimeTest {
    @TempDir Path root;

    @Test void invalidModelOutputIsBlockedBeforeAnyTaskOrContentLeaves() {
        try (var b = new Binding(root)) {
            var route = new Location(View.GENERATE, b.session(), b.shot.asset(), b.shot, null,
                    null, null, null, null, null, null, null);
            var unsupported = new GenerationDraft(new TaskId(randomUUID()), List.of(), null, "晚风",
                    new Parameters(1, 64, 64, null), b.real.endpoint().id());
            assertEquals(Code.INVALID_ARGUMENT, await(b.local.preview(route, unsupported)).problem().code());
            assertEquals(0, b.posts.get());
            assertEquals(0, b.count("gen_task"));
        }
    }

    @Test void timeoutProtectsIntentAcrossReopenAndOnlyIndependentWorkCanRun() {
        try (var b = new Binding(root)) {
            b.post = () -> CompletableFuture.failedFuture(new TimeoutException());
            var first = b.preview("夕阳", b.real);
            var key = id();
            assertEquals(Status.UNKNOWN, await(b.local.generate(first, key)).status());
            var task = first.taskId();
            assertEquals(TaskState.UNCERTAIN, value(b.local.status(task)).state());
            assertEquals(TaskState.UNCERTAIN, value(b.local.reconcile(b.session(), task, 1)).state());
            assertEquals(SendIntentRecord.State.UNKNOWN, b.evidence(task).intent().state());
            assertNull(b.evidence(task).call());
            assertEquals(Status.UNKNOWN, await(b.local.generate(first, key)).status());
            assertEquals(Code.STATE_CONFLICT, await(b.local.generate(b.preview("夕阳", b.real), id())).problem().code());
            assertEquals(1, b.posts.get());
            assertEquals(1, b.count("gen_task"));
            var independent = value(b.local.generate(b.preview("朝霞", MOCK), id()));
            assertEquals(1, b.local.calls());

            var oldSession = b.session();
            var oldRuntime = b.local;
            var refused = await(b.runtime.close(oldSession));
            assertEquals(Code.STATE_CONFLICT, refused.problem().code());
            assertTrue(refused.problem().message().contains("费用"));
            assertEquals(TaskState.UNCERTAIN, value(b.local.status(task)).state());
            b.detachConsent = true;
            value(b.runtime.close(oldSession));
            b.open();
            assertNotEquals(oldSession, b.session());
            assertEquals(Code.SESSION_INVALID, await(b.local.reconcile(oldSession, task, 1)).problem().code());
            assertEquals(Code.SESSION_INVALID, await(oldRuntime.resume(oldSession)).problem().code());
            assertEquals(Code.STATE_CONFLICT, await(b.local.reconcile(b.session(), task, 2)).problem().code());
            assertEquals(TaskState.UNCERTAIN, value(b.local.reconcile(b.session(), task, 1)).state());
            assertEquals(independent, value(b.local.view(independent.source().candidate())));
            b.real = new ServiceSetting(b.real.endpoint(), true, 2);
            value(b.local.connections().probe(b.real));
            assertEquals(Code.STATE_CONFLICT, await(b.local.generate(b.preview("夕阳", b.real), id())).problem().code());
            assertEquals(1, b.posts.get());
            assertEquals(2, b.count("gen_task"));
            assertEquals(1, b.count("gen_call"));
        }
    }

    @Test void i09ProductionRuntimeKeepsUncertaintyAndResumesTheOriginalPreviewOnRefusal() throws Exception {
        // Simulate an earlier interrupted provider using a controlled transport, then reopen offline.
        TaskId task;
        Ref shot;
        ProjectId project;
        try (var source = new Binding(root)) {
            source.post = () -> CompletableFuture.failedFuture(new TimeoutException());
            var previous = source.preview("原远端任务", source.real);
            task = previous.taskId();
            shot = source.shot;
            project = source.project;
            assertEquals(Status.UNKNOWN, await(source.local.generate(previous, id())).status());
            assertEquals(1, source.posts.get());
            source.detachConsent = true;
            value(source.runtime.close(source.session()));
        }
        try (var runtime = ProjectRuntime.production(root.resolve("catalog"))) {
            var session = value(runtime.open(null, project, root.resolve("project"))).session();
            var module = runtime.localGeneration().orElseThrow();
            var local = value(module.execute(session, instance -> completedFuture(ok(instance))));
            assertTrue(local.supportsReal());
            assertEquals(List.of(LocalGeneration.MOCK), value(local.platform().settings()));
            assertEquals(0, local.calls());
            var asked = new AtomicInteger();
            runtime.confirmDetach(() -> completedFuture(ok(asked.incrementAndGet() == 2)));
            var changes = new LinkedBlockingQueue<Event>();
            try (var subscription = runtime.events().subscribe(runtime.session(),
                    Set.of(Topic.TASK_CHANGED), changes::add)) {
                assertEquals(TaskState.UNCERTAIN, value(module.reconcile(session, task, 1)).state());
                assertEquals(task, changes.poll(5, TimeUnit.SECONDS).task());
                var route = new Location(View.GENERATE, session, shot.asset(), shot, null,
                        null, null, null, null, null, null, null);
                var preview = value(local.preview(route, new GenerationDraft(new TaskId(randomUUID()), List.of(),
                        null, "静海", new Parameters(1, null, null, null), MOCK.endpoint().id())));
                assertTrue(LocalGeneration.needsDetachConfirmation(await(runtime.close(session))));
                assertEquals(1, asked.get());
                assertSame(local, value(module.execute(session, instance -> completedFuture(ok(instance)))));
                var candidate = value(local.generate(preview, id()));
                assertEquals(preview.taskId(), changes.poll(5, TimeUnit.SECONDS).task());
                assertEquals(preview.taskId(), candidate.source().task());
                assertEquals(1, local.calls());
                assertEquals(TaskState.UNCERTAIN, value(local.status(task)).state());
                value(runtime.close(session));
                assertEquals(2, asked.get());
            }
            var next = value(runtime.open(null, project, root.resolve("project"))).session();
            var reopened = value(module.execute(next, instance -> completedFuture(ok(instance))));
            assertNotSame(local, reopened);
            assertEquals(TaskState.UNCERTAIN, value(module.reconcile(next, task, 1)).state());
            assertEquals(0, reopened.calls());
            runtime.confirmDetach(() -> completedFuture(ok(true)));
            value(runtime.close(next));
        }
    }

    @Test void originalGetCanResumeAfterFailureButNeitherRefreshNorReopeningGeneratesOrDownloads() {
        try (var b = new Binding(root)) {
            b.interruptGet = true;
            var request = b.preview("云海", b.real);
            var task = request.taskId();
            assertEquals(Status.FAILED, await(b.local.generate(request, id())).status());
            var proof = b.evidence(task);
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, proof.call().remoteOutcome());
            assertEquals(AttemptRecord.DeliveryState.FAILED_RETRYABLE, proof.attempt().deliveryState());
            assertEquals(1, proof.attempt().fetchFailures());
            assertEquals(42, proof.call().totalTokens());
            assertNull(proof.call().costAmount());
            assertTrue(proof.remoteImage());
            assertFalse(b.local.hasPendingResponse());
            assertEquals(Code.STATE_CONFLICT, await(b.local.generate(b.preview("云海", b.real), id())).problem().code());
            value(b.local.generate(b.preview("清晨", MOCK), id()));
            value(b.runtime.close(b.session()));
            b.open();
            assertEquals(Code.STATE_CONFLICT, await(b.local.reconcile(b.session(), task, 1)).problem().code());
            assertEquals(1, b.gets.get());
            b.interruptGet = false;
            var downloaded = value(b.local.download(task, 1));
            assertEquals(CandidateRecord.State.RETAIN_PENDING, downloaded.state());
            value(b.runtime.close(b.session()));
            b.open();
            assertEquals(TaskState.SUCCEEDED, value(b.local.reconcile(b.session(), task, 1)).state());
            assertEquals(TaskState.SUCCEEDED, value(b.local.reconcile(b.session(), task, 1)).state());
            assertEquals(proof.call(), b.evidence(task).call());
            assertEquals(1, b.evidence(task).attempt().fetchFailures());
            assertEquals(2, b.gets.get());
            assertEquals(1, b.posts.get());
            var image = value(b.runtime.resources().inspect(new Query(b.session(), randomUUID()),
                    value(b.local.view(downloaded.candidateId())).image()));
            assertEquals(Access.AVAILABLE, image.access());
            assertEquals(19, image.width());
            assertEquals(12, image.height());
        }
    }

    @Test void heldResponseBlocksSwitchEvenAfterTheWaiterCancels() throws Exception {
        try (var b = new Binding(root)) {
            var gate = new CompletableFuture<BailianHttpResponse>();
            b.post = () -> gate;
            var preview = b.preview("月夜", b.real);
            value(b.local.submit(preview, id()));
            var result = b.local.dispatch(preview.taskId());
            b.posted.get(5, TimeUnit.SECONDS);
            assertTrue(result.toCompletableFuture().cancel(false));
            assertEquals(Code.RESOURCE_BUSY,
                    await(b.local.reconcile(b.session(), preview.taskId(), 1)).problem().code());
            assertEquals(Code.STATE_CONFLICT, await(b.local.quiesce(b.session(), true)).problem().code());
            assertEquals(Code.RESOURCE_BUSY, await(b.local.submit(preview, id())).problem().code());
            gate.complete(Binding.imageResponse());
            var response = value(result);
            assertTrue(b.local.hasPendingResponse());
            value(b.local.resume(b.session()));
            var stored = value(b.local.land(response));
            assertEquals(Code.STATE_CONFLICT, await(b.local.land(response)).problem().code());
            value(b.local.retain(stored.candidateId()));
            assertEquals(1, b.posts.get());
            assertEquals(1, b.gets.get());
            assertEquals(1, b.count("gen_call"));
        }
    }

    @Test void failedCallCommitRetainsResponseAndResumesWithoutAnotherPost() throws Exception {
        try (var b = new Binding(root)) {
            var preview = b.preview("阴天", b.real);
            b.ddl("CREATE TRIGGER fail_record BEFORE INSERT ON gen_call BEGIN SELECT RAISE(ABORT, 'held'); END");
            var result = await(b.local.generate(preview, id()));
            assertNotEquals(Status.OK, result.status());
            assertTrue(b.local.hasPendingResponse());
            assertEquals(0, b.count("gen_call"));
            assertEquals(1, b.posts.get());
            assertEquals(0, b.gets.get());
            b.ddl("DROP TRIGGER fail_record");
            assertEquals(Code.STATE_CONFLICT, await(b.local.reconcile(b.session(), preview.taskId(), 1)).problem().code());
            assertFalse(b.local.hasPendingResponse());
            assertEquals(1, b.count("gen_call"));
            assertEquals(0, b.gets.get());
            var saved = value(b.local.download(preview.taskId(), 1));
            value(b.local.retain(saved.candidateId()));
            assertEquals(1, b.posts.get());
            assertEquals(1, b.count("gen_call"));
        }
    }

    @Test void unstartedAndCredentialFailuresAreNotChargedCallsAndLateGrantCannotSend() {
        try (var b = new Binding(root)) {
            var unstarted = b.preview("黎明", MOCK);
            value(b.local.submit(unstarted, id()));
            assertEquals(TaskState.FAILED, value(b.local.reconcile(b.session(), unstarted.taskId(), 1)).state());
            assertEquals(AttemptRecord.RemoteOutcome.NOT_SENT, b.evidence(unstarted.taskId()).attempt().remoteOutcome());
            var preview = b.preview("月出", b.real);
            value(b.local.credentials().set(b.real.endpoint(), new char[]{'x'}));
            assertTrue(b.local.connections().cached(b.real).isEmpty());
            value(b.local.connections().probe(b.real));
            assertEquals(Code.STALE_QUERY, await(b.local.generate(preview, id())).problem().code());
            b.refuseKey = true;
            var denied = b.preview("月出", b.real);
            assertEquals(Code.CREDENTIAL_UNAVAILABLE, await(b.local.generate(denied, id())).problem().code());
            assertEquals(SendIntentRecord.State.CONFIRMED_NOT_SENT, b.evidence(denied.taskId()).intent().state());
            char[] late = {'x'};
            b.lateGrant.accept(late);
            assertEquals('\0', late[0]);
            assertEquals(0, b.posts.get());
            assertEquals(0, b.count("gen_call"));
        }
    }

    @Test void oldSessionResponseCannotUnlockAnotherAttemptOrWriteIntoReopenedProject() throws Exception {
        var gate = new CompletableFuture<BailianHttpResponse>();
        CompletionStage<Result<DispatchOutcome>> inFlight;
        TaskId task;
        ProjectId project;
        Ref shot;
        try (var prior = new Binding(root)) {
            prior.post = () -> gate;
            var preview = prior.preview("潮声", prior.real);
            task = preview.taskId();
            project = prior.project;
            shot = prior.shot;
            value(prior.local.submit(preview, id()));
            inFlight = prior.local.dispatch(task);
            prior.posted.get(5, TimeUnit.SECONDS);
            assertEquals(SendIntentRecord.State.SENDING, prior.evidence(task).intent().state());
            // Simulate losing the entire runtime without an orderly quiesce.
        }
        try (var next = new Binding(root, project, shot)) {
            var status = value(next.local.reconcile(next.session(), task, 1));
            assertEquals(TaskState.UNCERTAIN, status.state());
            var before = next.evidence(task);
            gate.complete(Binding.imageResponse());
            assertNotEquals(Status.OK, await(inFlight).status());
            assertEquals(before, next.evidence(task));
            assertEquals(0, next.count("gen_call"));
            assertEquals(0, next.gets.get());
            value(next.local.generate(next.preview("日落", MOCK), id()));
            assertEquals(1, next.count("gen_call"));
        }
    }

    @Test void replacementDuringCredentialBorrowInvalidatesThePendingSendEvenAfterReprobe() throws Exception {
        try (var b = new Binding(root)) {
            var preview = b.preview("雨声", b.real);
            b.borrow = new CompletableFuture<>();
            var call = b.local.generate(preview, id());
            var grant = b.borrowing.get(5, TimeUnit.SECONDS);
            value(b.local.credentials().set(b.real.endpoint(), new char[]{'x'}));
            value(b.local.connections().probe(b.real));
            char[] secret = {'x'};
            grant.accept(secret);
            assertEquals('\0', secret[0]);
            b.borrow.complete(ok(Unit.DONE));
            assertEquals(Code.CREDENTIAL_UNAVAILABLE, await(call).problem().code());
            assertEquals(AttemptRecord.RemoteOutcome.NOT_SENT, b.evidence(preview.taskId()).attempt().remoteOutcome());
            assertEquals(0, b.posts.get());
            assertEquals(0, b.count("gen_call"));
        }
    }

    @Test void providerErrorWithAcknowledgementIsCountedOnceAndMissingCostStaysUnknown() {
        try (var b = new Binding(root)) {
            b.post = () -> completedFuture(new BailianHttpResponse(503, """
                    {"code":"Authorization: Bearer redacted","request_id":"sk-offline-artificial-value"}
                    """));
            var preview = b.preview("黄昏", b.real);
            assertEquals(Status.UNKNOWN, await(b.local.generate(preview, id())).status());
            var fact = b.evidence(preview.taskId());
            assertEquals(TaskState.UNCERTAIN, fact.task().state());
            assertEquals(503, fact.call().httpStatus());
            assertEquals("PROVIDER_ERROR", fact.call().errorCode());
            assertNull(fact.call().providerRequestId());
            assertNull(fact.call().costAmount());
            assertNull(fact.call().totalTokens());
            value(b.local.reconcile(b.session(), preview.taskId(), 1));
            assertEquals(1, b.posts.get());
            assertEquals(1, b.count("gen_call"));
            b.write("UPDATE gen_task SET prompt='changed'");
            assertEquals(Code.PERSISTENCE_ERROR, await(b.local.quiesce(b.session(), true)).problem().code());
        }
    }

    @Test void interruptedSimulatorHandoffFindsOnlyTheOriginalConfirmedReceipt() {
        try (var b = new Binding(root)) {
            var preview = b.preview("风车", MOCK);
            value(b.local.submit(preview, id()));
            var issued = value(b.local.dispatch(preview.taskId()));
            assertEquals(Code.STATE_CONFLICT, await(b.local.quiesce(b.session(), true)).problem().code());
            // Recreate the per-session service without carrying over pendingResponse.
            b.install();
            assertEquals(Code.STATE_CONFLICT, await(b.local.land(issued)).problem().code());
            assertEquals(TaskState.SUCCEEDED, value(b.local.reconcile(b.session(), preview.taskId(), 1)).state());
            assertEquals(0, b.local.calls());
            assertEquals(1, b.count("gen_call"));
            assertEquals(1, b.count("gen_candidate"));
        }
    }

    private static final class Binding implements GenerationModule, GenerationPort, CredentialStore,
            PlatformService, AutoCloseable {
        private final GenerationRepository repository = new GenerationRepository();
        private final ProjectRuntime runtime;
        private final Path dir;
        private final ProjectId project;
        private Ref shot;
        private Services services;
        private ProjectTxSupport transactions;
        private LocalGeneration local;
        private ServiceSetting real = new ServiceSetting(new Endpoint(randomUUID(), Mode.REAL,
                "https://dashscope.aliyuncs.com", BailianModels.DEFAULT_MODEL), true, 1);
        private final AtomicInteger posts = new AtomicInteger();
        private final AtomicInteger gets = new AtomicInteger();
        private final CompletableFuture<Void> posted = new CompletableFuture<>();
        private Supplier<CompletionStage<BailianHttpResponse>> post = () -> completedFuture(imageResponse());
        private boolean interruptGet;
        private boolean detachConsent;
        private boolean refuseKey;
        private Consumer<char[]> lateGrant;
        private CompletableFuture<Result<Unit>> borrow;
        private final CompletableFuture<Consumer<char[]>> borrowing = new CompletableFuture<>();

        Binding(Path root) {
            this(root, new ProjectId(randomUUID()), null);
        }

        Binding(Path root, ProjectId project, Ref previousShot) {
            dir = root.resolve("project");
            this.project = project;
            runtime = ProjectRuntime.assemble(root.resolve("catalog"), this);
            if (previousShot != null) {
                open();
                shot = previousShot;
                return;
            }
            value(runtime.create(new CreateProject(project, id(), dir, "生成联验", null)));
            open();
            var edit = new AssetEdit(Kind.SHOT, null, null, "潮汐", new TextContent("灯塔", "", ""),
                    List.of(), null, null, null);
            var member = new ShotMember(new DraftId(randomUUID()), null, null, edit);
            var write = new Write(session(), id(), null, new DraftMark(new DraftId(randomUUID()), 1), null);
            shot = value(runtime.structures().saveShots(write,
                    new ShotOrder(0, List.of(member), List.of(), null))).versions().getFirst().saved();
        }

        void open() {
            value(runtime.open(null, project, dir));
            assertTrue(runtime.generation().isPresent());
            value(local.connections().probe(real));
        }

        Session session() { return runtime.session().orElseThrow(); }

        GenerationPreview preview(String prompt, ServiceSetting service) {
            return value(local.preview(new Location(View.GENERATE, session(), shot.asset(), shot, null,
                    null, null, null, null, null, null, null), new GenerationDraft(new TaskId(randomUUID()),
                    List.of(), null, prompt, new Parameters(1, null, null, null), service.endpoint().id())));
        }

        TaskEvidence evidence(TaskId id) {
            return value(transactions.read(session(), () -> TaskEvidence.read(repository, session(), id, 1)));
        }

        int count(String table) {
            return await(transactions.read(session(), () -> sql().query("SELECT count(*) FROM " + table,
                    r -> r.getInt(1)).getFirst()));
        }

        void ddl(String sql) throws Exception {
            try (var db = java.sql.DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("panelweft.sqlite").toUri());
                 var statement = db.createStatement()) {
                statement.execute(sql);
            }
        }
        void write(String sql) { await(transactions.write(session(), () -> sql().update(sql), ignored -> true)); }

        static BailianHttpResponse imageResponse() {
            return new BailianHttpResponse(200, """
                    {"request_id":"offline-response","usage":{"total_tokens":42},"output":{"choices":[
                      {"message":{"content":[{"image":"https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/p.png"}]}}
                    ]}}""");
        }

        static RawImage png() {
            try (var bytes = new ByteArrayOutputStream()) {
                ImageIO.write(new BufferedImage(19, 12, BufferedImage.TYPE_INT_RGB), "png", bytes);
                return new RawImage(Media.PNG, bytes.toByteArray());
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }

        void install() {
            local = new LocalGeneration(session(), dir.resolve(".generation-responses"), repository, transactions,
                    services.assets(), services.commands(), services.resources(), services.candidates(), this, this,
                    services.retainCheck(), new BailianImageProvider((url, key, body) -> {
                        posts.incrementAndGet();
                        posted.complete(null);
                        return post.get();
                    }), setting -> completedFuture(ok(BailianModels.require(setting.endpoint().model()).capabilities())),
                    (url, media) -> {
                        gets.incrementAndGet();
                        return interruptGet ? CompletableFuture.failedFuture(new IOException())
                                : completedFuture(ok(png()));
                    });
        }

        @Override public List<Migration> migrations() { return GenerationSchema.migrations(); }
        @Override public CandidateParticipant participant() {
            return new CandidateParticipantImpl(repository, Clock.systemUTC(), CandidateTransactions::matchesImage);
        }
        @Override public GenerationPort connect(Services services) {
            this.services = services;
            transactions = new ProjectTxSupport(services.transactions());
            return this;
        }
        @Override public CompletionStage<Result<Unit>> resume(Session session) {
            if (local == null || !local.session().equals(session)) install();
            return local.resume(session);
        }
        @Override public CompletionStage<Result<Unit>> quiesce(Session session, boolean confirmed) {
            return local.quiesce(session, confirmed || detachConsent);
        }
        @Override public CompletionStage<Result<TaskView>> status(Query query, TaskId task) {
            return local.status(query, task);
        }
        @Override public CompletionStage<Result<TaskView>> reconcile(Session session, TaskId task, int attempt) {
            return local.reconcile(session, task, attempt);
        }
        @Override public CompletionStage<Result<CredentialState>> status(Endpoint endpoint) {
            return completedFuture(ok(CredentialState.PRESENT));
        }
        @Override public CompletionStage<Result<Unit>> set(Endpoint endpoint, char[] secret) {
            return completedFuture(ok(Unit.DONE));
        }
        @Override public CompletionStage<Result<Unit>> use(Endpoint endpoint, Consumer<char[]> authorized) {
            if (borrow != null) {
                borrowing.complete(authorized);
                return borrow;
            }
            if (refuseKey) {
                lateGrant = authorized;
                return completedFuture(fail(Code.CREDENTIAL_UNAVAILABLE));
            }
            authorized.accept(new char[]{'x'});
            return completedFuture(ok(Unit.DONE));
        }
        @Override public CompletionStage<Result<Unit>> remove(Endpoint endpoint) {
            return completedFuture(ok(Unit.DONE));
        }
        @Override public CompletionStage<Result<List<ServiceSetting>>> settings() {
            return completedFuture(ok(List.of(MOCK, real)));
        }
        @Override public CompletionStage<Result<ServiceSetting>> configure(ServiceSetting setting) { throw unsupported(); }
        @Override public CompletionStage<Result<PlatformInfo>> capabilities() { throw unsupported(); }
        @Override public CompletionStage<Result<Path>> exportDirectory(Session s) { throw unsupported(); }
        @Override public CompletionStage<Result<OutputTarget>> inspectOutput(Session s, Path p) { throw unsupported(); }
        @Override public CompletionStage<Result<Unit>> publish(Session s, Path p, OutputTarget t, boolean b) { throw unsupported(); }
        @Override public CompletionStage<Result<Unit>> abandon(Session s, OutputTarget t) { throw unsupported(); }
        @Override public CompletionStage<Result<Unit>> reveal(Session s, Path p) { throw unsupported(); }
        private UnsupportedOperationException unsupported() { return new UnsupportedOperationException(); }
        @Override public void close() { runtime.close(); }
    }

    private static OperationId id() { return new OperationId(randomUUID()); }
    private static <T> T await(CompletionStage<T> future) {
        return future.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
    }
    private static <T> T value(CompletionStage<Result<T>> future) {
        var result = await(future);
        assertEquals(Status.OK, result.status(), result::toString);
        return result.value();
    }
}

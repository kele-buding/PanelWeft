package org.panelweft.app;

import java.net.URI;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.panelweft.api.*;
import org.panelweft.api.Feedback;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.*;
import org.panelweft.generation.plan.PlanWorkflow;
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
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Real Core/SQLite, with process termination at each side of the durable send boundary. */
class PreparedPlanRecoveryTest {
    @TempDir Path root;
    private final TaskId task = new TaskId(randomUUID());
    private static final ServiceSetting REAL = new ServiceSetting(new Endpoint(
            UUID.fromString("10152a6d-b723-4f39-9fc4-81167b839441"), Mode.REAL,
            "https://dashscope.aliyuncs.com", BailianModels.DEFAULT_MODEL), true, 1);

    private enum Stop { BEFORE_INTENT, IN_PROVIDER }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
    }

    private static <T> T value(CompletionStage<Result<T>> stage) {
        var result = await(stage);
        assertEquals(Status.OK, result.status(), () -> result.problem().message());
        return result.value();
    }

    private static OperationId id() { return new OperationId(randomUUID()); }

    private static final class Project implements GenerationModule, AutoCloseable {
        final StudioSandbox module = new StudioSandbox();
        final ProjectRuntime runtime;
        final Path directory;
        final TaskId task;
        final Session session;
        final PlanWorkflow plans;
        final AtomicInteger posts = new AtomicInteger();
        final CompletableFuture<Void> entered = new CompletableFuture<>();
        final CompletableFuture<BailianHttpResponse> response = new CompletableFuture<>();
        private Services services;
        final LocalGeneration local;
        final UpdateStory story;

        Project(Path root, TaskId task, boolean create) {
            this(root, task, create, null);
        }

        Project(Path root, TaskId task, boolean create, AttemptRecord.RemoteOutcome outcome) {
            this.task = task;
            directory = root.resolve("project");
            module.real = REAL;
            module.configured = true;
            runtime = ProjectRuntime.assemble(root.resolve("catalog"), this);
            if (create) {
                var demo = DemoProject.seedForUpdate(runtime, directory);
                session = demo.session();
                story = new UpdateStory(runtime, null, demo);
                if (outcome == null) story.create();
                else {
                    var role = EvidenceProbe.text(runtime, session, Kind.CHARACTER, null, "船长", "独立角色");
                    var edit = new StepSpec(randomUUID(), role, Work.MANUAL, List.of(), List.of());
                    var preview = value(runtime.plans().preview(new Query(session, randomUUID()),
                            List.of(story.draw, edit, story.replace)));
                    var created = value(runtime.plans().create(new Write(session, id(), null, null, null), preview));
                    value(runtime.acknowledge(runtime.session(), created.key(), Status.OK));
                    story.plan = created.objects().getFirst();
                }
            } else {
                session = value(runtime.open(null, null, directory)).session();
                story = null;
            }
            local = new LocalGeneration(session, directory.resolve(".generation-responses"),
                    module.repository, module.transactions, services.assets(), services.commands(),
                    services.resources(), services.candidates(), module, module, services.retainCheck(),
                    outcome != null ? terminalProvider(outcome) : new BailianImageProvider((url, secret, body) -> {
                        posts.incrementAndGet();
                        entered.complete(null);
                        return response;
                    }), setting -> completedFuture(ok(BailianModels.require(setting.endpoint().model()).capabilities())),
                    (url, media) -> CompletableFuture.failedFuture(new AssertionError("unexpected GET")));
            plans = new PlanWorkflow(session, runtime.plans(), runtime.queries(), runtime.commands(),
                    runtime, module.repository, module.transactions);
            local.planGuard(plans::beforeSend);
            value(local.connections().probe(REAL));
        }

        /** Supply a definite provider response in memory, without reading a key or sending a request. */
        private ImageProviderAdapter terminalProvider(AttemptRecord.RemoteOutcome outcome) {
            return new ImageProviderAdapter() {
                public Mode mode() { return Mode.REAL; }
                public CompletionStage<ProviderResult> submit(ProviderRequest request, CredentialGuard guard) {
                    posts.incrementAndGet();
                    return completedFuture(new ProviderResult(SendIntentRecord.SendEvidence.PROVIDER_RESPONSE,
                            outcome, List.of(), "local-terminal", null, 200, outcome.name(), null,
                            null, null, null, 0, null, null, "UNKNOWN"));
                }
            };
        }

        public List<Migration> migrations() { return module.migrations(); }
        public CandidateParticipant participant() { return module.participant(); }
        public GenerationPort connect(Services services) {
            this.services = services;
            return module.connect(services);
        }
        public void close() { runtime.close(); }

        GenerationPreview preview(boolean real) {
            var at = new Location(View.GENERATE, session, story.shot.asset(), story.shot,
                    null, null, null, null, null, null, story.plan, story.draw.id());
            var context = value(plans.read(at));
            var draft = new GenerationDraft(task, context.selectedLinks(), context.originalFrame(),
                    "原始请求", new Parameters(1, null, null, null),
                    (real ? REAL : LocalGeneration.MOCK).endpoint().id());
            return value(plans.preview(local, at, draft));
        }

        CompletionStage<Result<CandidateView>> independent() {
            var shot = evidence().task().shot();
            var at = new Location(View.GENERATE, session, shot.asset(), shot, null,
                    null, null, null, null, null, null, null);
            var draft = new GenerationDraft(new TaskId(randomUUID()), List.of(), null, "独立构图",
                    new Parameters(1, null, null, null), LocalGeneration.MOCK.endpoint().id());
            return local.generate(value(local.preview(at, draft)), id());
        }

        TaskEvidence evidence() {
            return value(module.transactions.read(session, () -> TaskEvidence.read(module.repository, session, task, 1)));
        }

        int count(String table) {
            return await(module.transactions.read(session, () ->
                    sql().query("SELECT count(*) FROM " + table, row -> row.getInt(1)).getFirst()));
        }

        Step step() {
            var row = evidence().task();
            var step = value(runtime.plans().get(new Query(session, randomUUID()), row.planId())).ordered().getFirst();
            assertEquals(row.planStepId(), step.spec().id());
            assertEquals(task, step.task());
            assertEquals(1, step.attempt());
            return step;
        }

        boolean occupied() {
            return await(module.transactions.read(session, () -> module.repository.hasOpenAttempt(session)));
        }

        void checkCounts(int tasks, int intents, int calls, int retained, int feedbacks) {
            assertEquals(tasks, count("gen_task"));
            assertEquals(tasks, count("gen_attempt"));
            assertEquals(intents, count("gen_send_intent"));
            assertEquals(calls, count("gen_call"));
            assertEquals(retained, count("gen_candidate WHERE state='AVAILABLE'"));
            assertEquals(feedbacks, count("operation WHERE action='FEEDBACK'"));
            assertEquals(feedbacks, count("receipt r JOIN operation o ON r.op=o.seq WHERE action='FEEDBACK'"));
        }

        void invalidate() {
            var role = step().spec().inputs().getLast().existing();
            EvidenceProbe.text(runtime, session, Kind.CHARACTER, role, "林遥", "上游已修改");
            assertEquals(StepState.BLOCKED, step().state());
        }
    }

    public static void main(String[] args) {
        var stop = Stop.valueOf(args[2]);
        var b = new Project(Path.of(URI.create(args[0])), new TaskId(UUID.fromString(args[1])), true);
        if (stop == Stop.BEFORE_INTENT) {
            b.local.planGuard(id -> b.plans.beforeSend(id).thenCompose(ready -> {
                assertEquals(Status.OK, ready.status());
                b.entered.complete(null);
                return new CompletableFuture<>();
            }));
        }
        var pending = b.plans.generate(b.local, b.preview(Boolean.parseBoolean(args[3])), id());
        await(CompletableFuture.anyOf(b.entered, pending.toCompletableFuture()));
        assertFalse(pending.toCompletableFuture().isDone());
        assertEquals(StepState.RUNNING, b.step().state());
        assertTrue(b.occupied());
        boolean sent = stop == Stop.IN_PROVIDER;
        assertEquals(sent ? 1 : 0, b.posts.get());
        assertEquals(0, b.local.calls());
        assertEquals(sent ? AttemptRecord.Phase.SENDING : AttemptRecord.Phase.PREPARED, b.evidence().attempt().phase());
        b.checkCounts(1, sent ? 1 : 0, 0, 0, 1);
        Runtime.getRuntime().halt(37);
    }

    private Project interrupted(Stop stop, boolean real) throws Exception {
        String java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
                "-Djava.awt.headless=true", "-cp", cp, PreparedPlanRecoveryTest.class.getName(),
                root.toUri().toASCIIString(), task.value().toString(), stop.name(), Boolean.toString(real))
                .inheritIO().start();
        try {
            assertTrue(child.waitFor(45, TimeUnit.SECONDS));
            assertEquals(37, child.exitValue());
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        }
        return new Project(root, task, false);
    }

    @Test void validPreparedAttemptRequiresExplicitContinuationAndOnlyOneDispatch() throws Exception {
        try (var b = interrupted(Stop.BEFORE_INTENT, false)) {
            var before = b.evidence();
            assertEquals(AttemptRecord.Phase.PREPARED, before.attempt().phase());
            assertEquals(0, b.local.calls());
            assertEquals(StepState.RUNNING, b.step().state());
            var result = value(b.plans.resume(b.local, task));
            assertEquals(task, result.source().task());
            assertEquals(1, result.source().attempt());
            assertEquals(before.attempt().startFeedbackOperationId(), b.evidence().attempt().startFeedbackOperationId());
            assertEquals(Status.FAILED, await(b.plans.resume(b.local, task)).status());
            assertFalse(b.occupied());
            assertEquals(1, b.local.calls());
            assertEquals(StepState.AWAITING_ACCEPTANCE, b.step().state());
            b.checkCounts(1, 1, 1, 1, 2);
        }
    }

    @Test void invalidatedPreparedPlanReconcilesWithoutHoldingTheProjectSlot() throws Exception {
        try (var b = interrupted(Stop.BEFORE_INTENT, false)) {
            b.invalidate();
            var before = b.evidence();
            assertTrue(b.occupied());
            assertEquals(Status.FAILED, await(b.local.reconcile(b.session, task, 2)).status());
            assertTrue(b.occupied());
            assertEquals(TaskState.QUEUED, value(b.local.reconcile(b.session, task, 1)).state());
            assertFalse(b.occupied(), "confirmed unsent plan still blocks independent generation");
            assertEquals(AttemptRecord.Phase.PLAN_STARTING, b.evidence().attempt().phase());
            assertEquals(before.attempt().startFeedbackOperationId(), b.evidence().attempt().startFeedbackOperationId());
            assertEquals(Status.FAILED, await(b.plans.resume(b.local, task)).status());
            assertEquals(0, b.local.calls());
            b.checkCounts(1, 0, 0, 0, 1);
            value(b.independent());
            assertEquals(1, b.local.calls());
            b.checkCounts(2, 1, 1, 1, 1);
            assertEquals(StepState.BLOCKED, b.step().state());
        }
    }

    @Test void invalidatedPlanAlsoReleasesIfUserTriesContinuationFirst() throws Exception {
        try (var b = interrupted(Stop.BEFORE_INTENT, false)) {
            b.invalidate();
            assertEquals(Status.FAILED, await(b.plans.resume(b.local, task)).status());
            assertFalse(b.occupied(), "revalidation failure leaked a reservation");
            assertEquals(0, b.local.calls());
            value(b.independent());
            b.checkCounts(2, 1, 1, 1, 1);
        }
    }

    @Test void interruptedProviderRemainsUnknownAndCannotBeDispatchedAgain() throws Exception {
        try (var b = interrupted(Stop.IN_PROVIDER, true)) {
            var intent = b.evidence().intent();
            assertEquals(SendIntentRecord.State.SENDING, intent.state());
            assertEquals(Status.FAILED, await(b.plans.resume(b.local, task)).status());
            for (int pass = 0; pass < 2; pass++)
                assertEquals(TaskState.UNCERTAIN, value(b.local.reconcile(b.session, task, 1)).state());
            assertEquals(intent.intentId(), b.evidence().intent().intentId());
            assertEquals(SendIntentRecord.State.UNKNOWN, b.evidence().intent().state());
            assertEquals(AttemptRecord.RemoteOutcome.UNKNOWN, b.evidence().attempt().remoteOutcome());
            assertEquals(0, b.posts.get());
            assertFalse(b.occupied());
            b.checkCounts(1, 1, 0, 0, 1);
            value(b.independent());
            assertEquals(0, b.posts.get());
            b.checkCounts(2, 2, 1, 1, 1);
        }
    }

    @Test void activeTransportExcludesRecoveryAndDispatchEvenIfWaiterCancels() {
        try (var b = new Project(root, task, true)) {
            value(b.local.submit(b.preview(true), id()));
            var pending = b.plans.resume(b.local, task);
            await(b.entered);
            var copy = pending.toCompletableFuture();
            assertTrue(copy.cancel(false));
            assertEquals(Code.RESOURCE_BUSY, await(b.local.reconcile(b.session, task, 1)).problem().code());
            assertEquals(Code.RESOURCE_BUSY, await(b.module.local.reconcile(b.session, task, 1)).problem().code());
            assertEquals(Code.RESOURCE_BUSY, await(b.independent()).problem().code());
            assertEquals(Status.FAILED, await(b.local.dispatch(task)).status());
            assertEquals(Status.FAILED, await(b.local.quiesce(b.session, true)).status());
            assertTrue(b.occupied());
            value(b.local.resume(b.session));
            b.response.complete(new BailianHttpResponse(503, "{}"));
            assertEquals(Status.UNKNOWN, await(pending).status());
            assertEquals(TaskState.UNCERTAIN, value(b.local.reconcile(b.session, task, 1)).state());
            assertFalse(b.occupied());
            assertEquals(1, b.posts.get());
            b.checkCounts(1, 1, 1, 0, 1);
        }
    }

    @Test void competingWorkflowCannotUndoAnActivePreflightAndGuardFailureParksTheSameTask() {
        try (var b = new Project(root, task, true)) {
            var gate = new CompletableFuture<Result<Unit>>();
            b.local.planGuard(id -> {
                b.entered.complete(null);
                return gate;
            });
            var pending = b.plans.generate(b.local, b.preview(false), id());
            await(b.entered);
            try {
                var other = new PlanWorkflow(b.session, b.runtime.plans(), b.runtime.queries(),
                        b.runtime.commands(), b.runtime, b.module.repository, b.module.transactions);
                assertEquals(Status.FAILED, await(other.resume(b.module.local, task)).status());
                assertTrue(b.occupied(), "another workflow released the active preflight");
                assertEquals(AttemptRecord.Phase.PREPARED, b.evidence().attempt().phase());
                assertEquals(Code.RESOURCE_BUSY, await(b.module.local.reconcile(b.session, task, 1)).problem().code());
                assertEquals(Code.RESOURCE_BUSY, await(b.independent()).problem().code());
            } finally {
                gate.completeExceptionally(new IllegalStateException("guard interrupted"));
                assertNotEquals(Status.OK, await(pending).status());
            }
            assertFalse(b.occupied());
            assertEquals(AttemptRecord.Phase.PLAN_STARTING, b.evidence().attempt().phase());
            b.checkCounts(1, 0, 0, 0, 1);
            b.local.planGuard(b.plans::beforeSend);
            value(b.plans.resume(b.local, task));
            assertEquals(1, b.local.calls());
            b.checkCounts(1, 1, 1, 1, 2);
        }
    }

    @Test void refusedRecoveryWriteRetainsOriginalReservationUntilVerified() throws Exception {
        try (var b = interrupted(Stop.BEFORE_INTENT, false)) {
            var before = b.evidence();
            try (var db = java.sql.DriverManager.getConnection("jdbc:sqlite:" +
                    b.directory.resolve("panelweft.sqlite").toUri()); var ddl = db.createStatement()) {
                ddl.execute("""
                        CREATE TRIGGER refuse_release BEFORE UPDATE OF phase ON gen_attempt
                        WHEN OLD.phase='PREPARED' AND NEW.phase='PLAN_STARTING'
                        BEGIN SELECT RAISE(ABORT, 'injected'); END
                        """);
                assertNotEquals(Status.OK, await(b.local.reconcile(b.session, task, 1)).status());
                assertTrue(b.occupied());
                assertEquals(before, b.evidence());
                ddl.execute("DROP TRIGGER refuse_release");
            }
            value(b.local.reconcile(b.session, task, 1));
            assertFalse(b.occupied());
            assertEquals(0, b.local.calls());
            value(b.plans.resume(b.local, task));
            assertEquals(1, b.local.calls());
            b.checkCounts(1, 1, 1, 1, 2);
        }
    }

    @Test void changedSettingsCloseAnUnsentAttemptWithNoProviderCall() throws Exception {
        try (var b = interrupted(Stop.BEFORE_INTENT, true)) {
            value(b.module.remove(REAL.endpoint()));
            assertEquals(Status.FAILED, await(b.plans.resume(b.local, task)).status());
            var after = b.evidence();
            assertEquals(TaskState.FAILED, after.task().state());
            assertEquals(AttemptRecord.RemoteOutcome.NOT_SENT, after.attempt().remoteOutcome());
            assertEquals(SendIntentRecord.State.CONFIRMED_NOT_SENT, after.intent().state());
            assertEquals(StepState.BLOCKED, b.step().state());
            assertEquals(0, b.posts.get());
            assertFalse(b.occupied());
            value(b.independent());
            b.checkCounts(2, 2, 1, 1, 2);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Fact.class, names = {"FAILED", "CANCELLED"})
    void interruptedTerminalFeedbackRecoversOriginalAttemptAfterIndependentEditStarts(Fact terminal) {
        var remote = AttemptRecord.RemoteOutcome.valueOf(terminal.name());
        var state = TaskState.valueOf(terminal.name());
        OpKey original;
        long revision;
        TaskEvidence evidence;
        try (var b = new Project(root, task, true, remote)) {
            var interrupted = new CompletableFuture<Write>();
            var updates = (UpdatePlanService) java.lang.reflect.Proxy.newProxyInstance(
                    UpdatePlanService.class.getClassLoader(), new Class<?>[] {UpdatePlanService.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("feedback") && ((Feedback) args[1]).fact() == terminal) {
                            interrupted.complete((Write) args[0]);
                            return completedFuture(fail(Code.PENDING));
                        }
                        return method.invoke(b.runtime.plans(), args);
                    });
            var plans = new PlanWorkflow(b.session, updates, b.runtime.queries(), b.runtime.commands(),
                    b.runtime, b.module.repository, b.module.transactions);
            plans.useFeedbackCheck(b.runtime.plans()::checkFeedback);
            b.local.planGuard(plans::beforeSend);
            var result = await(plans.generate(b.local, b.preview(true), id()));
            assertEquals(terminal == Fact.CANCELLED ? Code.CANCELLED : Code.PROVIDER_UNAVAILABLE, result.problem().code());
            assertTrue(interrupted.isDone());
            original = new OpKey(b.session.project(), Action.FEEDBACK, await(interrupted).id());
            evidence = b.evidence();
            assertEquals(state, evidence.task().state());
            assertEquals(remote, evidence.call().remoteOutcome());
            assertEquals(1, b.posts.get());
            assertEquals(StepState.RUNNING, b.step().state());
            assertEquals(1, b.count("gen_plan_feedback WHERE fact='" + terminal + "'"));
            b.checkCounts(1, 1, 1, 0, 1);
            var before = b.story.read();
            revision = b.story.report(before.ordered().get(1).spec(), Fact.STARTED).revision();
            assertEquals(before.revision() + 1, revision);
        }

        try (var reopened = new Project(root, task, false)) {
            reopened.plans.useFeedbackCheck(reopened.runtime.plans()::checkFeedback);
            assertEquals(StepState.RUNNING, reopened.step().state());
            assertEquals(state, value(reopened.local.reconcile(reopened.session, task, 1)).state());
            reopened.checkCounts(1, 1, 1, 0, 2);
            var recovered = value(reopened.plans.reconcileFailed(task));
            assertEquals(revision + 1, recovered.plan().revision());
            assertEquals(List.of(StepState.BLOCKED, StepState.RUNNING, StepState.BLOCKED),
                    recovered.plan().ordered().stream().map(Step::state).toList());
            assertEquals(recovered, value(reopened.plans.reconcileFailed(task)));
            assertEquals(Status.FAILED, value(reopened.runtime.commands().receipt(
                    new Query(reopened.session, randomUUID()), original)).outcome().status());
            assertEquals(2, reopened.count("gen_plan_feedback WHERE fact='" + terminal + "'"));
            assertEquals(1, reopened.count("step_record WHERE fact='" + terminal + "'"));
            assertEquals(4, reopened.count("operation WHERE action='FEEDBACK'"));
            assertEquals(3, reopened.count("operation WHERE action='FEEDBACK' AND status='OK'"));
            assertEquals(0, reopened.count("operation WHERE action='FEEDBACK' AND delivered=0"));
            assertEquals(0, reopened.posts.get());
            assertEquals(evidence, reopened.evidence());
            assertEquals(1, reopened.count("gen_call"));
            assertEquals(1, reopened.count("gen_attempt"));
            assertEquals(1, reopened.count("gen_task"));
        }
    }
}

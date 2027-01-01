package org.panelweft.app;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.api.Feedback;
import org.panelweft.core.Results;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.candidate.CandidateAdoption;
import org.panelweft.generation.page.*;
import org.panelweft.generation.plan.*;
import org.panelweft.generation.store.*;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.generation.task.GenerationPreview;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.api.StepState.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Two dependent Core steps. No fixture candidate, fake receipt or manual task injection. */
class GenerationPlanIntegrationTest {
    @TempDir Path home;
    private final GenerationRepository repository = new GenerationRepository();
    private ProjectRuntime runtime;
    private ProjectTxSupport tx;
    private DemoProject demo;
    private UpdateStory story;
    private Session session;
    private LocalGeneration local;
    private CandidateAdoption adoption;
    private PlanWorkflow plans;

    @BeforeEach void setup() {
        var module = new PlanPageWorkbenchProbe.Module();
        runtime = ProjectRuntime.assemble(home.resolve("测试目录"), module);
        tx = module.tx;
        demo = DemoProject.seedForUpdate(runtime, project());
        session = demo.session();
        story = new UpdateStory(runtime, null, demo);
        story.create();
        wire(runtime.plans());
        states(READY, WAITING);
    }

    @AfterEach void close() { runtime.close(); }
    private Path project() { return home.resolve("潮汐邮局"); }

    private void wire(UpdatePlanService updates) {
        plans = new PlanWorkflow(session, updates, runtime.queries(), runtime.commands(), runtime, repository, tx);
        local = ok(runtime.localGeneration().orElseThrow().execute(session,
                service -> CompletableFuture.completedFuture(new Result<>(Status.OK, service, null))));
        local.planGuard(plans::beforeSend);
        adoption = new CandidateAdoption(session, repository, tx, runtime.queries(), runtime.commands(),
                runtime.resources(), runtime.candidates(), runtime);
    }

    private void reopen() {
        ok(runtime.close(session));
        session = ok(runtime.open(null, null, project())).session();
        wire(runtime.plans());
    }

    private Location draw() {
        return new Location(View.GENERATE, session, story.shot.asset(), story.shot, null, null, null, null,
                null, null, story.plan, story.draw.id());
    }

    private Location page() {
        return new Location(View.PAGE, session, demo.page().asset(), demo.page(), null, null, null, null,
                null, null, story.plan, story.replace.id());
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
    }

    private static <T> T ok(CompletionStage<Result<T>> stage) {
        var reply = await(stage);
        assertEquals(Status.OK, reply.status(), () -> reply.problem().code() + " " + reply.problem().message());
        return reply.value();
    }

    private static OperationId id() { return new OperationId(randomUUID()); }
    private Query query() { return new Query(session, randomUUID()); }
    private Detail detail(Ref ref) { return ok(runtime.queries().detail(query(), ref)); }
    private int count(String table) {
        return SqliteProjectStorage.inspect(project(), () -> sql().query("SELECT count(*) FROM " + table,
                row -> row.getInt(1)).getFirst());
    }

    private void states(StepState first, StepState second) {
        assertEquals(List.of(first, second), story.read().ordered().stream().map(Step::state).toList());
    }

    private GenerationDraft draft(List<Link> links) {
        return new GenerationDraft(new TaskId(randomUUID()), links, demo.frame(), "核对菱形袖章",
                new Parameters(1, null, null, null), LocalGeneration.MOCK.endpoint().id());
    }

    private GenerationPreview preview() {
        var context = ok(plans.read(draw()));
        assertTrue(context.canGenerate());
        assertEquals(story.role, context.selectedLinks().getFirst().input());
        assertEquals("远景", context.source().position());
        return ok(plans.preview(local, draw(), draft(context.selectedLinks())));
    }

    private CandidateView generate() {
        var preview = preview();
        var view = ok(plans.generate(local, preview, id()));
        states(AWAITING_ACCEPTANCE, WAITING);
        assertEquals("远景", view.source().inputs().getFirst().position());
        assertEquals(1, count("gen_call"));
        return view;
    }

    private Receipt adopt(CandidateView view) {
        var review = ok(adoption.review(view.source().candidate()));
        assertEquals(story.plan, review.plan());
        assertEquals(story.draw.id(), review.step());
        var result = await(adoption.adopt(review, "甲 · 远眺", "按计划采用新稿"));
        assertEquals(Status.OK, result.outcome().status(), () -> result.outcome().problem().message());
        assertTrue(await(adoption.acknowledge(result)));
        return result.outcome().value();
    }

    @Test void generationBindsOriginalInputPositionsAndReplacementChangesOnlyTopAcrossRestart() {
        assertEquals(story.role, detail(demo.role()).info().current());
        assertTrue(detail(story.shot).effective().stream().anyMatch(link -> link.input().equals(demo.role())));
        assertEquals(Status.FAILED, await(plans.read(page())).status());
        assertEquals(Status.FAILED, await(plans.preview(local, draw(), draft(List.of()))).status());
        assertEquals(0, count("gen_task"));
        var order = ok(runtime.structures().order(query(), OrderKind.PAGES));
        var candidate = generate();
        assertEquals(candidate.source().task(), ok(plans.read(draw())).task());
        assertEquals(Status.FAILED, await(plans.resume(local, candidate.source().task())).status());
        assertEquals(Status.FAILED, await(plans.startPage(page())).status());
        assertEquals(demo.page(), detail(demo.page()).info().current());
        reopen();
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.ready(candidate.source().task())).step().state());
        var adopted = adopt(candidate);
        var frame = adopted.versions().getFirst().saved();
        assertEquals(frame, ok(plans.saved(draw(), adopted)).step().result());
        states(DONE, READY);
        assertEquals(demo.frame(), detail(demo.page()).effective().getFirst().input());
        var ready = ok(plans.read(page()));
        assertEquals(List.of(new SlotChange(Position.TOP, demo.frame(), frame)), ready.changes());
        states(DONE, READY);
        var started = ok(plans.startPage(page()));
        assertEquals(RUNNING, started.step().state());
        assertEquals(started, ok(plans.startPage(page())));
        var service = new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands());
        var hints = ok(service.loadHints(session, demo.page()));
        var drafts = new PageDraftCoordinator(runtime.drafts(), new DraftId(randomUUID()));
        var frozen = service.freeze(drafts, hints, started.changes(), List.of(), null, "只换上格");
        assertEquals(Status.OK, frozen.status());
        var staged = ok(plans.pageReady(started));
        states(DONE, AWAITING_ACCEPTANCE);
        var saved = ok(service.commit(session, drafts, frozen.value(), id(), staged.step().spec().id()));
        Ref page = saved.versions().getFirst().saved();
        assertEquals(page, ok(plans.saved(page(), saved)).step().result());
        states(DONE, DONE);
        reopen();
        states(DONE, DONE);
        assertEquals(page, story.read().ordered().getLast().result());
        assertEquals(frame, story.read().ordered().getFirst().result());
        assertEquals(story.role, detail(frame).effective().getLast().input());
        assertEquals(demo.role(), detail(demo.frame()).effective().getLast().input());
        assertEquals(List.of(frame, story.keep), detail(page).effective().stream().map(Link::input).toList());
        assertEquals(order, ok(runtime.structures().order(query(), OrderKind.PAGES)));
        assertEquals(1, count("gen_call"));
        assertEquals(1, count("gen_candidate WHERE state='ADOPTED'"));
    }


    private record Request(Write write, Feedback fact) {}
    private final List<Request> requests = new CopyOnWriteArrayList<>();

    private <T> T tap(Class<T> type, T delegate, java.util.function.BiFunction<String, Object[], Object> override) {
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    Object value = override.apply(method.getName(), args);
                    return value != null ? value : method.invoke(delegate, args);
                }));
    }

    /** Cut the call before the delegate can register anything. Keep the actual project and transactions. */
    private void observe(Fact cut, AssetCommandService commands, ProjectService projects) {
        var updates = tap(UpdatePlanService.class, runtime.plans(), (method, args) -> {
            if (!method.equals("feedback")) return null;
            var request = new Request((Write) args[0], (Feedback) args[1]);
            requests.add(request);
            return request.fact().fact() == cut ? CompletableFuture.completedFuture(Results.fail(Code.PENDING)) : null;
        });
        plans = new PlanWorkflow(session, updates, runtime.queries(), commands, projects, repository, tx);
        local.planGuard(plans::beforeSend);
    }

    private TaskId cutBeforeCore(Fact fact) {
        observe(fact, runtime.commands(), runtime);
        var original = preview();
        assertEquals(Status.UNKNOWN, await(plans.generate(local, original, id())).status());
        assertEquals(1, count("gen_attempt WHERE feedback_state='" +
                (fact == Fact.STARTED ? "START_REQUESTED" : "READY_REQUESTED") + "'"));
        assertChain(original.taskId(), fact == Fact.STARTED ? 0 : 1, fact == Fact.STARTED ? 0 : 1);
        return original.taskId();
    }

    private void assertChain(TaskId task, int feedbacks, int sends) {
        assertEquals(feedbacks, count("operation WHERE action='FEEDBACK'"));
        assertEquals(feedbacks, count("receipt JOIN operation ON receipt.op=operation.seq WHERE action='FEEDBACK'"));
        assertEquals(1, count("gen_task"));
        assertEquals(1, count("gen_attempt"));
        assertEquals(sends, count("gen_send_intent"));
        assertEquals(sends, count("gen_call"));
        assertEquals(sends, count("gen_candidate WHERE state='AVAILABLE'"));
        assertEquals(sends, count("operation WHERE action='RETAIN' AND status='OK'"));
        var step = ok(runtime.plans().get(query(), story.plan)).ordered().getFirst();
        assertEquals(feedbacks == 0 ? null : task, step.task());
        assertEquals(feedbacks == 0 ? null : Integer.valueOf(1), step.attempt());
        assertEquals(List.of(READY, RUNNING, AWAITING_ACCEPTANCE).get(feedbacks), step.state());
    }

    private void sameRequest(Request original, Request resumed) {
        assertNotEquals(original.write().session(), resumed.write().session());
        assertEquals(new Write(session, original.write().id(), null, null, original.write().step()), resumed.write());
        assertEquals(original.fact(), resumed.fact());
    }

    @Test void startClaimBeforeAcceptanceReopensWithExactBodyAndOneCall() {
        var task = cutBeforeCore(Fact.STARTED);
        reopen();
        assertChain(task, 0, 0);
        observe(null, runtime.commands(), runtime);
        assertEquals(task, ok(plans.resume(local, task)).source().task());
        assertEquals(3, requests.size());
        sameRequest(requests.getFirst(), requests.get(1));
        assertChain(task, 2, 1);
    }

    @Test void readyClaimBeforeAcceptanceReopensWithSameCandidateAndNoNewCall() {
        var task = cutBeforeCore(Fact.READY_TO_ACCEPT);
        var retained = await(tx.read(session, () -> repository.findCandidate(session, task, 1, 1)));
        reopen();
        observe(null, runtime.commands(), runtime);
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.ready(task)).step().state());
        ok(plans.ready(task));
        assertEquals(3, requests.size());
        sameRequest(requests.get(1), requests.getLast());
        assertEquals(retained, await(tx.read(session, () -> repository.findCandidate(session, task, 1, 1))));
        assertChain(task, 2, 1);
    }

    @Test void failedLookupOrPendingAcceptanceNeverPermitsFeedbackOrDispatch() {
        var task = cutBeforeCore(Fact.STARTED);
        var key = new OpKey(session.project(), Action.FEEDBACK, requests.getFirst().write().id());
        reopen();
        var unavailable = CompletableFuture.completedFuture(Results.fail(Code.PERSISTENCE_ERROR));
        observe(null, tap(AssetCommandService.class, runtime.commands(), (m, a) ->
                m.equals("receipt") && a[1].equals(key) ? unavailable : null), runtime);
        assertEquals(Status.UNKNOWN, await(plans.resume(local, task)).status());
        observe(null, runtime.commands(), tap(ProjectService.class, runtime, (m, a) ->
                m.equals("pending") ? unavailable : null));
        assertEquals(Status.UNKNOWN, await(plans.resume(local, task)).status());
        var item = new PendingOperation(key, null, null, null, null, null, story.draw.id(), null,
                Status.UNKNOWN, java.time.Instant.now());
        observe(null, runtime.commands(), tap(ProjectService.class, runtime, (m, a) ->
                m.equals("pending") ? CompletableFuture.completedFuture(Results.ok(List.of(item))) : null));
        assertEquals(Status.UNKNOWN, await(plans.resume(local, task)).status());
        assertEquals(1, requests.size());
        assertChain(task, 0, 0);
        observe(null, runtime.commands(), runtime);
        ok(plans.resume(local, task));
        sameRequest(requests.getFirst(), requests.get(1));
        assertChain(task, 2, 1);
    }

    @Test void changedInputAfterStartClaimRejectsStaleFeedbackAndNeverDispatches() {
        var task = cutBeforeCore(Fact.STARTED);
        EvidenceProbe.text(runtime, session, Kind.CHARACTER, story.role, "林遥", "新袖章");
        reopen();
        observe(null, runtime.commands(), runtime);
        assertEquals(Status.FAILED, await(plans.resume(local, task)).status());
        assertEquals(1, requests.size());
        assertEquals(0, count("operation WHERE action='FEEDBACK'"));
        assertEquals(0, count("gen_send_intent"));
        assertEquals(0, count("gen_call"));
        assertEquals(BLOCKED, ok(runtime.plans().get(query(), story.plan)).ordered().getFirst().state());
        assertFalse(await(tx.read(session, () -> repository.hasOpenAttempt(session))));
    }

    @Test void failedAdoptionBeforeFeedbackAcceptanceKeepsBasisUntilReopenAndAck() throws Exception {
        var candidate = generate();
        var task = candidate.source().task();
        var review = ok(adoption.review(candidate.source().candidate()));
        OpKey failed;
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + project().resolve("panelweft.sqlite").toUri());
             var ddl = db.createStatement()) {
            ddl.execute("""
                    CREATE TRIGGER interrupt_adopt BEFORE UPDATE OF state ON gen_candidate
                    WHEN NEW.state='ADOPTED' BEGIN SELECT RAISE(ABORT,'injected'); END
                    """);
            var original = await(adoption.adopt(review, "原稿", "故障注入"));
            assertEquals(Status.FAILED, original.outcome().status());
            failed = original.key();
            ddl.execute("DROP TRIGGER interrupt_adopt");
        }
        observe(Fact.FAILED, runtime.commands(), runtime);
        assertEquals(Status.UNKNOWN, await(plans.failed(task, failed)).status());
        assertEquals(1, count("gen_plan_feedback WHERE fact='FAILED' AND basis_action='ADOPT' AND basis_id='"
                + failed.id().value() + "'"));
        assertChain(task, 2, 1);
        reopen();
        observe(null, runtime.commands(), runtime);
        var old = await(adoption.reconcile(ok(adoption.review(candidate.source().candidate()))));
        assertEquals(failed, old.key());
        assertEquals(BLOCKED, ok(plans.failed(task, failed)).step().state());
        sameRequest(requests.getFirst(), requests.getLast());
        assertEquals(Status.FAILED, await(plans.ready(task)).status());
        assertEquals(BLOCKED, ok(plans.failed(task, failed)).step().state());
        assertEquals(2, requests.size());
        assertTrue(await(adoption.acknowledge(old)));
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.ready(task)).step().state());
        assertEquals(4, count("operation WHERE action='FEEDBACK'"));
        assertEquals(1, count("gen_call"));
    }

    @Test void readyInterruptedBeforeNewCoreRevisionCannotSilentlyAdoptThatRevision() {
        var task = cutBeforeCore(Fact.READY_TO_ACCEPT);
        var original = requests.getLast();
        var progress = new Feedback(story.plan, story.draw.id(), original.fact().expectedRevision(),
                Fact.PROGRESS, task, 1, null, "计划已变化");
        ok(runtime.plans().feedback(new Write(session, id(), null, null, story.draw.id()), progress));
        reopen();
        assertTrue(story.read().revision() > original.fact().expectedRevision());
        observe(null, runtime.commands(), runtime);
        assertEquals(Code.STALE_QUERY, await(plans.ready(task)).problem().code());
        assertEquals(2, requests.size());
        assertEquals(original.write().id(), await(tx.read(session, () ->
                repository.findAttempt(session, task, 1))).readyFeedbackOperationId());
        assertEquals(2, count("operation WHERE action='FEEDBACK'"));
        assertEquals(1, count("gen_plan_feedback WHERE fact='READY_TO_ACCEPT'"));
        assertEquals(1, count("gen_call"));
        assertEquals(1, count("gen_candidate WHERE state='AVAILABLE'"));
        states(RUNNING, WAITING);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void pageFeedbackCrashesOnEitherSideOfCoreAcceptanceKeepOriginalKeys(boolean accepted) {
        adopt(generate());
        int initial = count("operation WHERE action='FEEDBACK'");
        if (accepted) intercept(Fact.STARTED, false);
        else observe(Fact.STARTED, runtime.commands(), runtime);
        assertEquals(Status.UNKNOWN, await(plans.startPage(page())).status());
        reopen();
        observe(null, runtime.commands(), runtime);
        var running = ok(plans.startPage(page()));
        assertEquals(RUNNING, running.step().state());
        assertEquals(initial + 1, count("operation WHERE action='FEEDBACK' AND delivered=1"));
        if (!accepted) sameRequest(requests.getFirst(), requests.getLast());

        if (accepted) intercept(Fact.READY_TO_ACCEPT, false);
        else observe(Fact.READY_TO_ACCEPT, runtime.commands(), runtime);
        assertEquals(Status.UNKNOWN, await(plans.pageReady(running)).status());
        reopen();
        observe(null, runtime.commands(), runtime);
        var recovered = ok(plans.pageReady(ok(plans.startPage(page()))));
        assertEquals(AWAITING_ACCEPTANCE, recovered.step().state());
        assertEquals(initial + 2, count("operation WHERE action='FEEDBACK' AND delivered=1"));
        if (!accepted) sameRequest(requests.get(2), requests.getLast());
        assertEquals(accepted ? 0 : 4, requests.size());
        assertEquals(1, count("gen_call"));
        assertEquals(0, count("operation WHERE action='REPLACE_SLOTS'"));
    }

    @Test void sameKeyWithDifferentStepNeverAcknowledgesOrDispatches() {
        var task = cutBeforeCore(Fact.STARTED);
        var write = requests.getFirst().write();
        var fact = requests.getFirst().fact();
        var other = new Feedback(fact.plan(), story.replace.id(), fact.expectedRevision(), Fact.STARTED,
                null, null, null, null);
        var rejected = await(runtime.plans().feedback(new Write(session, write.id(), null, null, other.step()), other));
        assertEquals(Status.FAILED, rejected.status());
        assertEquals(Code.OPERATION_MISMATCH, await(runtime.plans().feedback(write, fact)).problem().code());
        reopen();
        assertEquals(Status.UNKNOWN, await(plans.resume(local, task)).status());
        assertEquals(TaskState.QUEUED, ok(local.status(task)).state());
        assertEquals(1, count("operation WHERE action='FEEDBACK' AND delivered=0"));
        assertEquals(0, count("gen_call"));
    }

    /** Corrupt the expected revision or drop an actual reply. The underlying Core is always real. */
    private void intercept(Fact affected, boolean stale) {
        var delegate = runtime.plans();
        wire(new UpdatePlanService() {
            public CompletionStage<Result<PlanDraft>> preview(Query q, List<StepSpec> selected) {
                return delegate.preview(q, selected);
            }
            public CompletionStage<Result<Receipt>> create(Write write, PlanDraft draft) {
                return delegate.create(write, draft);
            }
            public CompletionStage<Result<Batch<Plan>>> list(Window window) { return delegate.list(window); }
            public CompletionStage<Result<Plan>> get(Query query, UUID id) { return delegate.get(query, id); }
            public CompletionStage<Result<Receipt>> feedback(Write write, Feedback fact) {
                if (fact.fact() != affected) return delegate.feedback(write, fact);
                if (stale) return delegate.feedback(write, new Feedback(fact.plan(), fact.step(),
                        fact.expectedRevision() + 1, affected, fact.task(), fact.attempt(), null, null));
                return delegate.feedback(write, fact).thenApply(reply -> {
                    assertEquals(Status.OK, reply.status());
                    return Results.fail(Code.PENDING);
                });
            }
        });
    }

    @Test void lostStartOnlyExplicitlyContinuesTheSameUnsentTaskAfterReopen() {
        intercept(Fact.STARTED, false);
        var preview = preview();
        var original = preview.taskId();
        assertEquals(Status.UNKNOWN, await(plans.generate(local, preview, id())).status());
        states(RUNNING, WAITING);
        assertEquals(original, ok(plans.read(draw())).task());
        assertEquals(0, count("gen_send_intent"));
        assertEquals(0, count("gen_call"));
        assertEquals(Status.FAILED, await(local.dispatch(original)).status());
        assertFalse(await(tx.read(session, () -> repository.hasOpenAttempt(session))));
        var stale = plans;
        var oldEntry = draw();
        reopen();
        assertEquals(Status.FAILED, await(stale.read(oldEntry)).status());
        assertEquals(original, ok(plans.read(draw())).task());
        assertEquals(0, count("gen_call"));
        var candidate = ok(plans.resume(local, original));
        assertEquals(original, candidate.source().task());
        assertEquals(Status.FAILED, await(plans.resume(local, original)).status());
        assertEquals(1, count("gen_task"));
        assertEquals(1, count("gen_call"));
        states(AWAITING_ACCEPTANCE, WAITING);
    }

    @Test void refusedStartReleasesTheSlotAndCannotDispatchOrBeReplayedAsAnIndependentTask() {
        intercept(Fact.STARTED, true);
        var preview = preview();
        var op = id();
        assertEquals(Status.FAILED, await(plans.generate(local, preview, op)).status());
        assertEquals(TaskState.FAILED, ok(local.status(preview.taskId())).state());
        assertEquals(TaskState.FAILED, ok(local.reconcile(session, preview.taskId(), 1)).state());
        assertEquals(Status.FAILED, await(local.dispatch(preview.taskId())).status());
        assertEquals(Status.FAILED, await(plans.resume(local, preview.taskId())).status());
        states(READY, WAITING);
        var entry = new Location(View.GENERATE, session, story.shot.asset(), story.shot,
                null, null, null, null, null, null, null, null);
        var plain = ok(local.preview(entry, new GenerationDraft(preview.taskId(), preview.selectedLinks(),
                demo.frame(), preview.userPrompt(), preview.parameters(), preview.endpoint().id())));
        assertEquals(Code.OPERATION_MISMATCH, await(local.submit(plain, op)).problem().code());
        assertEquals(0, count("gen_call"));
        assertEquals(0, count("gen_send_intent"));
        wire(runtime.plans());
        generate();
        assertEquals(2, count("gen_task"));
    }

    @Test void readyReplyLossKeepsOneRetainedCandidateAndNoPrematureReplacement() {
        intercept(Fact.READY_TO_ACCEPT, false);
        var preview = preview();
        assertEquals(Status.UNKNOWN, await(plans.generate(local, preview, id())).status());
        states(AWAITING_ACCEPTANCE, WAITING);
        reopen();
        var original = ok(plans.ready(preview.taskId()));
        assertEquals(AWAITING_ACCEPTANCE, original.step().state());
        assertEquals(original, ok(plans.ready(preview.taskId())));
        assertEquals(1, count("gen_candidate WHERE state='AVAILABLE'"));
        assertEquals(1, count("gen_call"));
        assertEquals(2, count("operation WHERE action='FEEDBACK' AND status='OK'"));
    }

    @Test void blockedArchiveResumesWithOriginalCandidateWithoutRegenerating() throws Exception {
        var candidate = generate();
        var review = ok(adoption.review(candidate.source().candidate()));
        try (var database = DriverManager.getConnection("jdbc:sqlite:" + project().resolve("panelweft.sqlite").toUri());
             var statement = database.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER block_planned_link BEFORE UPDATE OF state ON gen_candidate
                    WHEN NEW.state='ADOPTED' BEGIN SELECT RAISE(ABORT,'injected'); END
                    """);
            var failed = await(adoption.adopt(review, "甲 · 远眺", "写入中断"));
            assertEquals(Status.FAILED, failed.outcome().status());
            assertEquals(Status.FAILED, await(plans.failed(candidate.source().task(),
                    new OpKey(session.project(), Action.ADOPT, id()))).status());
            states(AWAITING_ACCEPTANCE, WAITING);
            ok(plans.failed(candidate.source().task(), failed.key()));
            // Simulate an app exit after feedback commit and before delivery of the failed ADOPT.
            states(BLOCKED, BLOCKED);
            statement.execute("DROP TRIGGER block_planned_link");
        }
        assertEquals(demo.frame(), detail(demo.frame()).info().current());
        int feedbacks = count("operation WHERE action='FEEDBACK'");
        reopen();
        var pending = ok(adoption.review(candidate.source().candidate()));
        assertNotNull(pending.pending());
        var recovered = await(adoption.reconcile(pending));
        assertEquals(Status.FAILED, recovered.outcome().status());
        assertEquals(pending.pending(), recovered.key());
        assertEquals(BLOCKED, ok(plans.failed(candidate.source().task(), recovered.key())).step().state());
        assertEquals(feedbacks, count("operation WHERE action='FEEDBACK'"));
        assertTrue(await(adoption.acknowledge(recovered)));
        assertNull(ok(adoption.review(candidate.source().candidate())).pending());
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.ready(candidate.source().task())).step().state());
        adopt(candidate);
        states(DONE, READY);
        assertEquals(1, count("gen_call"));
        assertEquals(1, count("gen_candidate WHERE state='ADOPTED'"));
        assertEquals(1, count("generation_archive"));
    }

    @Test void changedRoleInvalidatesFrozenPreviewAndThePlanDoesNotFallBackToCurrent() {
        var preview = preview();
        EvidenceProbe.text(runtime, session, Kind.CHARACTER, story.role, "林遥", "新袖章");
        assertEquals(Status.FAILED, await(plans.generate(local, preview, id())).status());
        states(BLOCKED, BLOCKED);
        assertEquals(0, count("gen_task"));
        assertEquals(0, count("gen_call"));
    }

    @Test void independentAndPlannedPreviewOfSameShotHaveDistinctConfirmationScopes() {
        var planned = preview();
        var plain = new Location(View.GENERATE, session, story.shot.asset(), story.shot, null, null, null,
                null, null, null, null, null);
        var separate = ok(local.preview(plain, draft(planned.selectedLinks())));
        assertNull(separate.plan());
        assertNotNull(ok(plans.generate(local, planned, id())));
        assertNotNull(ok(local.generate(separate, id())));
        states(AWAITING_ACCEPTANCE, WAITING);
        assertEquals(1, count("gen_task WHERE plan_id IS NULL"));
        assertEquals(1, count("gen_task WHERE plan_id IS NOT NULL"));
    }

    @Test void rejectingTheOnlyPlanCandidateChangesOnlyItsReviewAndKeepsTheNextPageWaiting() {
        var candidate = generate();
        var originalPlan = story.read();
        var task = candidate.source().task();
        var review = ok(adoption.review(candidate.source().candidate()));
        ok(adoption.reject(review));
        reopen();
        assertEquals(originalPlan, story.read());
        assertEquals(TaskState.SUCCEEDED, ok(local.status(task)).state());
        var rejected = ok(adoption.review(candidate.source().candidate()));
        assertEquals(CandidateRecord.State.REJECTED, rejected.row().state());
        assertEquals(candidate.image(), rejected.view().image());
        assertEquals(Access.AVAILABLE, ok(runtime.resources().inspect(query(), candidate.image())).access());
        assertEquals(Status.FAILED, await(plans.ready(task)).status());
        assertEquals(Status.FAILED, await(plans.resume(local, task)).status());
        assertEquals(Status.FAILED, await(plans.startPage(page())).status());
        assertEquals(0, count("generation_archive"));
        assertEquals(1, count("gen_call"));
        var newSelection = new UpdateStory(runtime, null, demo);
        assertNotEquals(originalPlan.id(), newSelection.create());
        assertEquals(READY, newSelection.read().ordered().getFirst().state());
        assertEquals(1, count("gen_task"));
    }

    @Test void changedPredecessorCannotSilentlySubstituteTheNewCurrentFrameIntoThePlan() throws Exception {
        var frame = adopt(generate()).versions().getFirst().saved();
        states(DONE, READY);
        var context = ok(plans.read(page()));
        assertEquals(frame, context.changes().getFirst().replacement());
        var hand = home.resolve("重绘稿.png");
        assertTrue(javax.imageio.ImageIO.write(DemoProject.draw(3), "png", hand.toFile()));
        var image = ok(runtime.resources().prepare(session, hand));
        var saved = ok(runtime.commands().save(new Write(session, id(), null,
                new DraftMark(new DraftId(randomUUID()), 1), null), new AssetEdit(Kind.FRAME, frame,
                0L, "甲 · 远眺", new ImageContent(image.image().id()), detail(frame).effective(),
                image.preparation(), null, "独立手改")));
        assertNotEquals(frame, saved.versions().getFirst().saved());
        assertEquals(Status.FAILED, await(plans.startPage(page())).status());
        states(DONE, BLOCKED);
        assertEquals(demo.page(), detail(demo.page()).info().current());
        assertEquals(demo.frame(), detail(demo.page()).effective().getFirst().input());
    }
}

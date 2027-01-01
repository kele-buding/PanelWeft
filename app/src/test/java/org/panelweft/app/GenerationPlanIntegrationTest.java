package org.panelweft.app;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.api.Feedback;
import org.panelweft.core.Results;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.PlanStepHandoff;
import org.panelweft.editor.service.SettingsEditorController;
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
        plans.useReadyCheck(runtime.plans()::generationReady);
        plans.useFeedbackCheck(runtime.plans()::checkFeedback);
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
        plans.useReadyCheck(runtime.plans()::generationReady);
        plans.useFeedbackCheck(runtime.plans()::checkFeedback);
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

    private record Held(TaskId task, CandidateId candidate, Request original) {
        OpKey key() {
            return new OpKey(original.write().session().project(), Action.FEEDBACK, original.write().id());
        }
    }

    private Location independentPlan() {
        story = new UpdateStory(runtime, null, demo);
        var shot = detail(story.keep).effective().getFirst().input();
        var sibling = new StepSpec(randomUUID(), story.keep, Work.GENERATE, List.of(),
                List.of(new Requirement(shot, null), new Requirement(story.role, null)));
        story.plan = createPlan(story.draw, sibling, story.replace);
        return route(story.plan, sibling, shot);
    }

    private GenerationPreview siblingPreview(Location target) {
        return ok(plans.preview(local, target, draft(ok(plans.read(target)))));
    }

    private CandidateId retained(TaskId task) {
        return await(tx.read(session, () -> repository.findCandidate(session, task, 1, 1))).candidateId();
    }

    private OperationId pointer(TaskId task) {
        return await(tx.read(session, () -> repository.findAttempt(session, task, 1))).readyFeedbackOperationId();
    }

    /** Both requests really ran. Only the first candidate's READY call was interrupted. */
    private Held interruptedReady() {
        var other = independentPlan();
        var task = cutBeforeCore(Fact.READY_TO_ACCEPT);
        var held = new Held(task, retained(task), requests.getLast());
        wire(runtime.plans());
        ok(plans.generate(local, siblingPreview(other), id()));
        reopen();
        assertEquals(held.original().fact().expectedRevision() + 2, story.read().revision());
        assertEquals(List.of(RUNNING, AWAITING_ACCEPTANCE, WAITING),
                story.read().ordered().stream().map(Step::state).toList());
        assertEquals(TaskState.SUCCEEDED, ok(local.status(task)).state());
        assertEquals(CandidateRecord.State.AVAILABLE, ok(adoption.review(held.candidate())).row().state());
        assertEquals(held.key().id(), pointer(task));
        return held;
    }

    private void unchanged(Held held) {
        assertEquals(held.key().id(), pointer(held.task()));
        assertEquals(1, count("gen_plan_feedback WHERE fact='READY_TO_ACCEPT' AND task_id='"
                + held.task().value() + "'"));
        assertEquals(0, count("step_record WHERE fact='READY_TO_ACCEPT' AND step_id='" + story.draw.id() + "'"));
        assertEquals(2, count("gen_call"));
        assertEquals(2, count("gen_candidate"));
        assertEquals(0, count("generation_archive"));
    }

    private void restored(Held held, long revision) {
        var task = held.task();
        var fresh = pointer(task);
        assertNotEquals(held.key().id(), fresh);
        var history = SqliteProjectStorage.inspect(project(), () -> sql().query("""
                SELECT b.operation_id, b.expected_revision, o.status FROM gen_plan_feedback b
                  JOIN operation o ON o.project_id=b.project_id AND o.operation_id=b.operation_id
                       AND o.step_id=b.step_id AND o.action='FEEDBACK'
                 WHERE b.fact='READY_TO_ACCEPT' AND b.plan_id=? AND b.step_id=? AND b.task_id=? AND b.attempt_no=1
                 ORDER BY b.expected_revision
                """, row -> List.of(row.getString(1), row.getLong(2), row.getString(3)),
                story.plan.toString(), story.draw.id().toString(), task.value().toString()));
        assertEquals(List.of(
                List.of(held.key().id().value().toString(), held.original().fact().expectedRevision(), "FAILED"),
                List.of(fresh.value().toString(), revision, "OK")), history);
        assertEquals(1, count("step_record WHERE fact='READY_TO_ACCEPT' AND step_id='" + story.draw.id() + "'"));
        for (var table : List.of("gen_task", "gen_attempt", "gen_send_intent", "gen_call", "gen_candidate")) {
            assertEquals(2, count(table), table);
            assertEquals(1, count(table + " WHERE task_id='" + task.value() + "'"), table);
        }
        assertEquals(held.candidate(), retained(task));
    }

    @Test void explicitRecoveryAfterIndependentGenerationKeepsTheCandidateAndCompletesTheOriginalPage() {
        var held = interruptedReady();
        var before = story.read();
        observe(null, runtime.commands(), runtime);
        assertEquals(RUNNING, ok(plans.inspectCandidate(held.task(), held.candidate())).step().state());
        assertEquals(Code.STALE_QUERY, await(plans.ready(held.task())).problem().code());
        assertEquals(Code.STALE_QUERY, await(plans.ready(held.task(), held.candidate())).problem().code());
        assertEquals(Status.FAILED, await(plans.resume(local, held.task())).status());
        assertEquals(2, requests.size());
        assertEquals(before, story.read());
        unchanged(held);

        var current = ok(plans.restoreReady(held.task(), null));
        assertEquals(AWAITING_ACCEPTANCE, current.step().state());
        sameRequest(held.original(), requests.get(2));
        assertEquals(before.revision() + 1, current.plan().revision());
        assertEquals(WAITING, current.plan().ordered().getLast().state());
        assertEquals(current, ok(plans.restoreReady(held.task(), held.candidate())));
        restored(held, before.revision());

        var original = ok(adoption.review(held.candidate())).view();
        var frame = adopt(original).versions().getFirst().saved();
        assertEquals(READY, story.read().ordered().getLast().state());
        assertEquals(original.source(), detail(frame).generation());
        assertEquals(story.role, detail(frame).effective().getLast().input());
        assertEquals(demo.role(), detail(demo.frame()).effective().getLast().input());
        assertEquals(Status.FAILED, await(plans.restoreReady(held.task(), held.candidate())).status());

        var ready = ok(plans.pageReady(ok(plans.startPage(page()))));
        assertEquals(List.of(new SlotChange(Position.TOP, demo.frame(), frame)), ready.changes());
        var service = new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands());
        var drafts = new PageDraftCoordinator(runtime.drafts(), new DraftId(randomUUID()));
        var frozen = service.freeze(drafts, ok(service.loadHints(session, demo.page())), ready.changes(),
                List.of(), null, "采用恢复的原候选，仅换上格");
        assertEquals(Status.OK, frozen.status());
        var write = new Write(session, id(), null, frozen.value().submitted(), story.replace.id());
        ok(plans.pageWrites().record(ready, write, frozen.value().swap()));
        var saved = ok(service.commit(session, drafts, frozen.value(), write.id(), write.step()));
        var page = saved.versions().getFirst().saved();
        assertEquals(page, ok(plans.saved(page(), saved)).step().result());
        ok(runtime.acknowledge(runtime.session(), saved.key(), Status.OK));

        // Finish the independent sibling. It did not participate in the page's lower-slot change.
        var other = ok(adoption.review(retained(before.ordered().get(1).task())));
        var output = await(adoption.adopt(other, "丁 · 投递", "独立画格"));
        assertEquals(Status.OK, output.outcome().status());
        assertTrue(await(adoption.acknowledge(output)));
        reopen();
        assertTrue(story.read().ordered().stream().allMatch(step -> step.state() == DONE));
        assertEquals(List.of(frame, story.keep), detail(page).effective().stream().map(Link::input).toList());
        assertEquals(List.of(demo.frame(), story.keep), detail(demo.page()).effective().stream().map(Link::input).toList());
        assertEquals(2, count("asset_version WHERE asset_id='" + demo.frame().asset().value() + "'"));
        assertEquals(2, count("asset_version WHERE asset_id='" + demo.page().asset().value() + "'"));
        assertEquals(2, count("generation_archive"));
        restored(held, before.revision());
    }

    @Test void oneIndependentStartedTransitionDoesNotStrandAnAlreadyRejectedReadyOperation() {
        var other = independentPlan();
        var task = cutBeforeCore(Fact.READY_TO_ACCEPT);
        var held = new Held(task, retained(task), requests.getLast());
        // The tap also interrupts the second READY. Only its STARTED reached Core.
        assertEquals(Status.UNKNOWN, await(plans.generate(local, siblingPreview(other), id())).status());
        long revision = story.read().revision();
        assertEquals(held.original().fact().expectedRevision() + 1, revision);
        var original = held.original();
        var refused = await(runtime.plans().feedback(original.write(), original.fact()));
        assertEquals(Status.FAILED, refused.status());
        reopen();
        assertEquals(refused, ok(runtime.commands().receipt(query(), held.key())).outcome());
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.restoreReady(task, held.candidate())).step().state());
        assertEquals(refused, ok(runtime.commands().receipt(query(), held.key())).outcome());
        restored(held, revision);
    }

    @Test void explicitRestoreCanRetryVerifiedReadyRollbackEvenWithoutAPlanRevisionChange() throws Exception {
        observe(null, runtime.commands(), runtime);
        var request = preview();
        var task = request.taskId();
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + project().resolve("panelweft.sqlite").toUri());
             var ddl = db.createStatement()) {
            ddl.execute("""
                    CREATE TRIGGER reject_ready BEFORE INSERT ON step_record
                    WHEN NEW.fact='READY_TO_ACCEPT' BEGIN SELECT RAISE(ABORT,'interrupted ready'); END
                    """);
            assertEquals(Status.FAILED, await(plans.generate(local, request, id())).status());
            ddl.execute("DROP TRIGGER reject_ready");
        }
        var held = new Held(task, retained(task), requests.getLast());
        var failed = ok(runtime.commands().receipt(query(), held.key())).outcome();
        assertEquals(Status.FAILED, failed.status());
        states(RUNNING, WAITING);
        reopen();
        var before = story.read();
        assertEquals(held.original().fact().expectedRevision(), before.revision());
        assertEquals(Status.FAILED, await(plans.ready(task)).status());
        assertEquals(held.key().id(), pointer(task));
        assertEquals(before, story.read());
        var recovered = ok(plans.restoreReady(task, held.candidate()));
        assertEquals(AWAITING_ACCEPTANCE, recovered.step().state());
        assertEquals(before.revision() + 1, recovered.plan().revision());
        var next = pointer(task);
        assertNotEquals(held.key().id(), next);
        reopen();
        assertEquals(failed, ok(runtime.commands().receipt(query(), held.key())).outcome());
        assertEquals(Status.OK, ok(runtime.commands().receipt(query(),
                new OpKey(session.project(), Action.FEEDBACK, next))).outcome().status());
        assertEquals(2, count("gen_plan_feedback WHERE fact='READY_TO_ACCEPT' AND expected_revision="
                + before.revision()));
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.restoreReady(task, null)).step().state());
        assertEquals(next, pointer(task));
        adopt(ok(adoption.review(held.candidate())).view());
        states(DONE, READY);
        assertEquals(1, count("step_record WHERE fact='READY_TO_ACCEPT'"));
        assertEquals(3, count("operation WHERE action='FEEDBACK'"));
        assertEquals(1, count("gen_call"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void mismatchedReadyBodyAtTheSameKeyAndStepIsNeverAcknowledgedOrRebound(boolean accepted) {
        var other = independentPlan();
        var task = cutBeforeCore(Fact.READY_TO_ACCEPT);
        var held = new Held(task, retained(task), requests.getLast());
        var original = held.original().fact();
        var altered = new Feedback(original.plan(), original.step(),
                original.expectedRevision() + (accepted ? 0 : 1), original.fact(),
                original.task(), original.attempt(), null, "不同请求体");
        var outcome = await(runtime.plans().feedback(held.original().write(), altered));
        assertEquals(accepted ? Status.OK : Status.FAILED, outcome.status());
        wire(runtime.plans());
        ok(plans.generate(local, siblingPreview(other), id()));
        reopen();
        var before = story.read();
        assertEquals(Status.UNKNOWN, await(plans.restoreReady(task, held.candidate())).status());
        assertEquals(before, story.read());
        assertEquals(outcome, ok(runtime.commands().receipt(query(), held.key())).outcome());
        assertTrue(ok(runtime.pending(runtime.session())).stream().anyMatch(item -> item.key().equals(held.key())));
        assertEquals(held.key().id(), pointer(task));
        assertEquals(1, count("gen_plan_feedback WHERE task_id='" + task.value() + "'"));
        assertEquals(4, count("operation WHERE action='FEEDBACK'"));
        assertEquals(2, count("gen_call"));
    }

    @Test void explicitRestoreAfterLostSuccessAndSiblingProgressOnlyDeliversTheOriginalReceipt() {
        var other = independentPlan();
        intercept(Fact.READY_TO_ACCEPT, false);
        var request = preview();
        assertEquals(Status.UNKNOWN, await(plans.generate(local, request, id())).status());
        var task = request.taskId();
        var key = new OpKey(session.project(), Action.FEEDBACK, pointer(task));
        assertEquals(Status.OK, ok(runtime.commands().receipt(query(), key)).outcome().status());
        wire(runtime.plans());
        ok(plans.generate(local, siblingPreview(other), id()));
        reopen();
        var before = story.read();
        observe(null, runtime.commands(), runtime);
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.restoreReady(task, retained(task))).step().state());
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.restoreReady(task, null)).step().state());
        assertTrue(requests.isEmpty());
        assertEquals(before, story.read());
        assertEquals(key.id(), pointer(task));
        assertTrue(ok(runtime.pending(runtime.session())).stream().noneMatch(item -> item.key().equals(key)));
        assertEquals(4, count("operation WHERE action='FEEDBACK'"));
        assertEquals(2, count("gen_call"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"pending", "receipt-failed", "pending-failed"})
    void explicitRestoreNeverReplaysWhenTheOldReadyMayBePending(String fault) {
        var held = interruptedReady();
        var unavailable = CompletableFuture.completedFuture(Results.fail(Code.PERSISTENCE_ERROR));
        var pending = new PendingOperation(held.key(), null, null, null, null, null, story.draw.id(), null,
                Status.UNKNOWN, java.time.Instant.now());
        var commands = tap(AssetCommandService.class, runtime.commands(), (m, a) ->
                fault.equals("receipt-failed") && m.equals("receipt") && a[1].equals(held.key()) ? unavailable : null);
        var projects = tap(ProjectService.class, runtime, (m, a) ->
                !m.equals("pending") ? null : switch (fault) {
                    case "pending" -> CompletableFuture.completedFuture(Results.ok(List.of(pending)));
                    case "pending-failed" -> unavailable;
                    default -> null;
                });
        observe(null, commands, projects);
        assertEquals(Status.UNKNOWN, await(plans.restoreReady(held.task(), null)).status());
        assertEquals(2, requests.size());
        assertEquals(3, count("operation WHERE action='FEEDBACK'"));
        unchanged(held);
    }

    @ParameterizedTest
    @EnumSource(value = Fact.class, names = {"PROGRESS", "CANCELLED", "FAILED"})
    void explicitRestoreCannotOverwriteOwnStepHistory(Fact fact) {
        var held = interruptedReady();
        var update = new Feedback(story.plan, story.draw.id(), story.read().revision(), fact,
                held.task(), 1, null, "本步骤有新进展");
        var receipt = ok(runtime.plans().feedback(new Write(session, id(), null, null, story.draw.id()), update));
        ok(runtime.acknowledge(runtime.session(), receipt.key(), Status.OK));
        reopen();
        var before = story.read();
        assertEquals(Status.FAILED, await(plans.restoreReady(held.task(), held.candidate())).status());
        assertEquals(before, story.read());
        unchanged(held);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void explicitRestoreRequiresBothOriginalTaskAndAttempt(boolean changedTask) {
        var held = interruptedReady();
        var before = story.read();
        // Core forbids an actual retry once RETAIN succeeded. Substitute only the read-side
        // projection to exercise the mismatch guard without mutating any business record.
        var steps = new ArrayList<>(before.ordered());
        var prior = steps.getFirst();
        steps.set(0, new Step(prior.spec(), prior.state(), null, changedTask ? new TaskId(randomUUID()) : prior.task(),
                changedTask ? 1 : 2, null));
        var changed = new Plan(before.id(), before.revision(), steps);
        wire(tap(UpdatePlanService.class, runtime.plans(), (m, a) -> m.equals("get")
                ? CompletableFuture.completedFuture(Results.ok(changed)) : null));
        assertEquals(Status.FAILED, await(plans.restoreReady(held.task(), held.candidate())).status());
        assertEquals(before, story.read());
        assertEquals(3, count("operation WHERE action='FEEDBACK'"));
        unchanged(held);
    }

    @Test void wrongOrRejectedCandidateCannotInitiateReadyRecovery() {
        var held = interruptedReady();
        var siblingCandidate = retained(story.read().ordered().get(1).task());
        assertEquals(Status.FAILED, await(plans.restoreReady(held.task(), siblingCandidate)).status());
        ok(adoption.reject(ok(adoption.review(held.candidate()))));
        reopen();
        assertEquals(Status.FAILED, await(plans.restoreReady(held.task(), held.candidate())).status());
        assertEquals(Status.FAILED, await(plans.restoreReady(held.task(), null)).status());
        assertEquals(CandidateRecord.State.REJECTED, ok(adoption.review(held.candidate())).row().state());
        assertEquals(3, count("operation WHERE action='FEEDBACK'"));
        unchanged(held);
    }

    @Test void explicitRestoreRequiresTheOriginalInputsToRemainCompatible() {
        var held = interruptedReady();
        EvidenceProbe.text(runtime, session, Kind.CHARACTER, story.role, "林遥", "再次换装");
        reopen();
        assertEquals(BLOCKED, story.read().ordered().getFirst().state());
        assertEquals(Status.FAILED, await(plans.restoreReady(held.task(), held.candidate())).status());
        assertEquals(3, count("operation WHERE action='FEEDBACK'"));
        unchanged(held);
    }

    @Test void concurrentExplicitRestoresShareOneReplacementBindingAndOneAppliedTransition() {
        var held = interruptedReady();
        var first = plans;
        wire(runtime.plans());
        var revision = story.read().revision();
        var fromTask = first.restoreReady(held.task(), null);
        var fromCandidate = plans.restoreReady(held.task(), held.candidate());
        assertTrue(List.of(await(fromTask), await(fromCandidate)).stream().anyMatch(r -> r.status() == Status.OK));
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.restoreReady(held.task(), null)).step().state());
        assertEquals(revision + 1, story.read().revision());
        restored(held, revision);
    }

    @Test void restartWhileTheReplacementReadyIsStillUnsentReusesItsNewPointer() {
        var held = interruptedReady();
        var revision = story.read().revision();
        wire(tap(UpdatePlanService.class, runtime.plans(), (m, a) -> {
            if (!m.equals("feedback") || held.key().id().equals(((Write) a[0]).id())) return null;
            requests.add(new Request((Write) a[0], (Feedback) a[1]));
            return CompletableFuture.completedFuture(Results.fail(Code.PENDING));
        }));
        assertEquals(Status.UNKNOWN, await(plans.restoreReady(held.task(), null)).status());
        var interrupted = requests.getLast();
        assertNotEquals(held.key().id(), interrupted.write().id());
        assertEquals(interrupted.write().id(), pointer(held.task()));
        assertEquals(revision, interrupted.fact().expectedRevision());
        reopen();
        observe(null, runtime.commands(), runtime);
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.restoreReady(held.task(), held.candidate())).step().state());
        sameRequest(interrupted, requests.getLast());
        assertEquals(interrupted.write().id(), pointer(held.task()));
        restored(held, revision);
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

    private UUID createPlan(StepSpec... steps) {
        var preview = ok(runtime.plans().preview(query(), List.of(steps)));
        var saved = ok(runtime.plans().create(new Write(session, id(), null, null, null), preview));
        ok(runtime.acknowledge(Optional.of(session), saved.key(), Status.OK));
        return saved.objects().getFirst();
    }

    private Location route(UUID plan, StepSpec step, Ref source) {
        return new Location(View.GENERATE, session, source.asset(), source, null, null,
                null, null, null, null, plan, step.id());
    }

    private GenerationDraft draft(PlanContext context) {
        return new GenerationDraft(new TaskId(randomUUID()), context.selectedLinks(), context.originalFrame(),
                "保留远景和两侧衣袖", new Parameters(1, null, null, null), LocalGeneration.MOCK.endpoint().id(), context);
    }

    @Test void rejectedCandidateNeedsAnExplicitNewPlanAndSingleFrameAcceptanceCompletesOnlyThatPlan() {
        var first = generate();
        var prior = story.read();
        ok(adoption.reject(ok(adoption.review(first.source().candidate()))));
        assertEquals(demo.frame(), detail(demo.frame()).info().current());
        var redraw = new UpdateStory(runtime, null, demo).draw;
        var replacement = createPlan(redraw);
        var target = route(replacement, redraw, story.shot);
        var preview = ok(plans.preview(local, target, draft(ok(plans.read(target)))));
        assertEquals(1, count("gen_call"));
        var next = ok(plans.generate(local, preview, id()));
        assertNotEquals(first.source().task(), next.source().task());
        assertEquals(0, count("generation_archive"));
        var review = ok(adoption.review(next.source().candidate()));
        var result = await(adoption.adopt(review, "甲 · 远眺", "另行确认重绘"));
        assertEquals(Status.OK, result.outcome().status());
        assertTrue(await(adoption.acknowledge(result)));
        reopen();
        var done = ok(runtime.plans().get(query(), replacement)).ordered().getFirst();
        assertEquals(DONE, done.state());
        assertEquals(demo.frame().asset(), done.result().asset());
        assertEquals(2, detail(done.result()).info().versionNumber());
        assertEquals(next.source(), detail(done.result()).generation());
        assertEquals(1, count("gen_candidate WHERE state='REJECTED'"));
        assertEquals(1, count("gen_candidate WHERE state='ADOPTED'"));
        assertEquals(2, count("gen_call"));
        assertEquals(1, count("generation_archive"));
        assertEquals(prior.revision(), story.read().revision());
        assertEquals(first.source().task(), story.read().ordered().getFirst().task());
        assertTrue(story.read().ordered().stream().noneMatch(s -> s.state() == DONE));
    }

    @Test void adoptionCommittedBeforeAckKeepsItsReceiptAndUnlocksTheSameFrameAcrossRestart() {
        var view = generate();
        var candidate = view.source().candidate();
        var saved = await(adoption.adopt(ok(adoption.review(candidate)), "甲 · 远眺", "采用候选"));
        assertEquals(Status.OK, saved.outcome().status());
        var frame = saved.outcome().value().versions().getFirst().saved();
        states(DONE, READY);
        reopen();
        var delivery = ok(adoption.review(candidate));
        assertEquals(saved.key(), delivery.pending());
        assertEquals(frame, delivery.adopted());
        assertEquals(story.plan, delivery.plan());
        assertEquals(story.draw.id(), delivery.step());
        assertEquals(Status.FAILED, await(plans.ready(view.source().task())).status());
        var repeated = await(adoption.reconcile(delivery));
        assertEquals(saved.outcome(), repeated.outcome());
        assertEquals(repeated.outcome(), await(adoption.reconcile(delivery)).outcome());
        assertTrue(await(adoption.acknowledge(repeated)));
        assertNull(ok(adoption.review(candidate)).pending());
        assertEquals(List.of(new SlotChange(Position.TOP, demo.frame(), frame)), ok(plans.read(page())).changes());
        assertEquals(1, count("operation WHERE action='ADOPT'"));
        assertEquals(2, count("operation WHERE action='FEEDBACK'"));
        assertEquals(1, count("generation_archive"));
        assertEquals(1, count("gen_call"));
        assertEquals(2, detail(frame).info().currentVersionNumber());
    }

    @Test void separatePlanPreviewsOfOneStepShareOneConfirmationScope() {
        var older = preview();
        var latest = preview();
        assertNotEquals(older.taskId(), latest.taskId());
        var first = plans.generate(local, older, id());
        var second = plans.generate(local, latest, id());
        assertEquals(Status.FAILED, await(first).status());
        assertEquals(latest.taskId(), ok(second).source().task());
        assertChain(latest.taskId(), 2, 1);
        reopen();
        var read = ok(plans.read(draw()));
        assertEquals(latest.taskId(), read.task());
        assertFalse(read.canGenerate());
        assertEquals(Status.FAILED, await(plans.preview(local, draw(), draft(read))).status());
        assertChain(latest.taskId(), 2, 1);
    }

    @Test void concurrentConfirmationsAndRepeatedAdoptionCannotCreateExtraCallsOrVersions() {
        var frozen = preview();
        var first = plans.generate(local, frozen, id());
        var repeated = plans.generate(local, frozen, id());
        var replies = List.of(await(first), await(repeated));
        assertEquals(1, replies.stream().filter(r -> r.status() == Status.OK).count());
        var candidate = replies.stream().filter(r -> r.status() == Status.OK).findFirst().orElseThrow().value();
        assertChain(frozen.taskId(), 2, 1);
        assertEquals(Status.FAILED, await(plans.generate(local, frozen, id())).status());
        var review = ok(adoption.review(candidate.source().candidate()));
        var save = adoption.adopt(review, "甲 · 远眺", "");
        var again = adoption.adopt(review, "甲 · 远眺", "");
        var deliveries = List.of(await(save), await(again));
        assertEquals(1, deliveries.stream().filter(d -> d.outcome().status() == Status.OK).count());
        var saved = deliveries.stream().filter(d -> d.outcome().status() == Status.OK).findFirst().orElseThrow();
        assertTrue(await(adoption.acknowledge(saved)));
        assertTrue(await(adoption.acknowledge(saved)));
        assertEquals(1, count("operation WHERE action='ADOPT'"));
        assertEquals(1, count("operation WHERE action='RETAIN'"));
        assertEquals(2, count("operation WHERE action='FEEDBACK'"));
        assertEquals(1, count("gen_call"));
        assertEquals(1, count("generation_archive"));
        assertEquals(2, detail(demo.frame()).info().currentVersionNumber());
        states(DONE, READY);
    }

    @Test void unrelatedStepProgressRequiresFreshPlanAndPreviewBeforeDispatch() {
        var first = new UpdateStory(runtime, null, demo).draw;
        var inputs = detail(story.keep).effective();
        var other = new StepSpec(randomUUID(), story.keep, Work.GENERATE, List.of(),
                List.of(new Requirement(inputs.getFirst().input(), null), new Requirement(story.role, null)));
        var plan = createPlan(first, other);
        var one = route(plan, first, story.shot);
        var two = route(plan, other, inputs.getFirst().input());
        var original = draft(ok(plans.read(one)));
        var pending = ok(plans.preview(local, one, original));
        var parallel = ok(plans.preview(local, two, draft(ok(plans.read(two)))));
        ok(plans.generate(local, parallel, id()));
        assertEquals(Status.FAILED, await(plans.generate(local, pending, id())).status());
        assertEquals(Status.FAILED, await(plans.preview(local, one, original)).status());
        assertEquals(1, count("gen_task"));
        assertEquals(1, count("gen_call"));
        var fresh = ok(plans.preview(local, one, draft(ok(plans.read(one)))));
        assertEquals(original.userPrompt(), fresh.userPrompt());
        assertTrue(fresh.plan().plan().revision() > pending.plan().plan().revision());
        ok(plans.generate(local, fresh, id()));
        assertEquals(2, count("gen_task"));
        assertEquals(2, count("gen_call"));
    }

    @Test void changedInputsBetweenCandidateReviewAndAdoptionDoNotAllocateASecondReadyKey() {
        var candidate = generate();
        var task = candidate.source().task();
        var id = candidate.source().candidate();
        var review = ok(adoption.review(id));
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.inspectCandidate(task, id)).step().state());
        var other = new CandidateId(randomUUID());
        assertEquals(Status.FAILED, await(plans.inspectCandidate(task, other)).status());
        assertEquals(Status.FAILED, await(plans.ready(task, other)).status());
        EvidenceProbe.text(runtime, session, Kind.CHARACTER, story.role, "林遥", "新袖章");
        states(BLOCKED, BLOCKED);
        assertEquals(Status.FAILED, await(plans.inspectCandidate(task, id)).status());
        assertEquals(Status.FAILED, await(plans.ready(task)).status());
        assertEquals(2, count("operation WHERE action='FEEDBACK'"));
        assertEquals(1, count("gen_plan_feedback WHERE fact='READY_TO_ACCEPT'"));
        var stale = await(adoption.adopt(review, "甲 · 远眺", ""));
        assertNotEquals(Status.OK, stale.outcome().status());
        assertEquals(0, count("generation_archive"));
        assertEquals(demo.frame(), detail(demo.frame()).info().current());
        assertEquals(1, count("gen_call"));
    }

    @Test void temporarilyInactiveInputBlocksReviewWithoutPoisoningTheOriginalReadyFeedback() {
        var draw = new StepSpec(randomUUID(), demo.frame(), Work.GENERATE, List.of(), story.draw.inputs());
        var location = route(createPlan(draw), draw, story.shot);
        var preview = ok(plans.preview(local, location, draft(ok(plans.read(location)))));
        var candidate = ok(plans.generate(local, preview, id()));
        var task = candidate.source().task();
        for (boolean active : List.of(false, true)) {
            var usage = ok(runtime.dependencies().usage(query(), story.role.asset()));
            var changed = ok(runtime.versions().setActive(new Write(session, id(), null, null, null),
                    story.role, !active, active, usage.revision()));
            ok(runtime.acknowledge(Optional.of(session), changed.key(), Status.OK));
            var status = active ? Status.OK : Status.FAILED;
            assertEquals(status, await(plans.inspectCandidate(task, candidate.source().candidate())).status());
            assertEquals(status, await(plans.ready(task)).status());
            assertEquals(2, count("operation WHERE action='FEEDBACK'"));
            assertEquals(1, count("gen_plan_feedback WHERE fact='READY_TO_ACCEPT'"));
        }
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.read(location)).step().state());
        assertEquals(1, count("gen_call"));
    }

    @Test void manualPredecessorMustSaveBeforeItsExactResultCanBeGenerated() {
        var prior = new StepSpec(randomUUID(), story.role, Work.MANUAL, List.of(), List.of());
        var draw = new StepSpec(randomUUID(), demo.frame(), Work.GENERATE, List.of(),
                List.of(new Requirement(story.shot, null), new Requirement(null, prior.id())));
        var plan = createPlan(draw, prior);
        var location = route(plan, draw, story.shot);
        assertEquals(Status.FAILED, await(plans.read(location)).status());
        var ui = UiScheduler.direct();
        Ref result;
        try (var handoff = new PlanStepHandoff(session, runtime.plans(), runtime.projects(), runtime.commands(),
                ui, () -> true, null);
             var editor = SettingsEditorController.open(session, story.role.asset(), story.role, runtime.queries(),
                     runtime.drafts(), runtime.commands(), runtime.projects(), ui, () -> true, null)) {
            await(editor.loading());
            ok(handoff.load(new Location(View.EDIT, session, story.role.asset(), story.role, null, null, null,
                    null, null, null, plan, prior.id())));
            editor.saves().attachPlanStep(handoff);
            assertEquals(RUNNING, ok(handoff.start()).state());
            assertEquals(Status.FAILED, await(plans.read(location)).status());
            editor.onDescriptionChanged("计划手改，外套左臂为银色袖章。");
            result = ok(editor.save()).versions().getFirst().saved();
        }
        var context = ok(plans.read(location));
        assertEquals(DONE, context.plan().ordered().getFirst().state());
        assertEquals(result, context.plan().ordered().getFirst().result());
        assertNotEquals(story.role, result);
        assertEquals(result, context.selectedLinks().getFirst().input());
        var preview = ok(plans.preview(local, location, draft(context)));
        assertTrue(preview.prompt().contains("银色袖章"));
        assertFalse(preview.prompt().contains("菱形袖章"));
        assertEquals(0, count("gen_call"));
        var candidate = ok(plans.generate(local, preview, id()));
        assertEquals(result, candidate.source().inputs().getLast().input());
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.read(location)).step().state());
    }

    @Test void keepHistoricalSceneAndOneOfTwoPositionsWhileTheOtherUsesANewerRole() {
        var role = detail(demo.frame()).effective().getLast();
        var mirror = new Link(role.input(), role.use(), "镜中旧装", null, null, null);
        var scene = detail(story.shot).effective().stream().filter(l -> l.use() == Use.SCENE).findFirst().orElseThrow();
        var shot = detail(demo.frame()).effective().getFirst();
        var script = detail(story.shot).effective().stream()
                .filter(l -> l.use() == Use.SCRIPT).findFirst().orElseThrow().input();
        var keeper = detail(script).effective().stream().filter(l -> l.use() == Use.CHARACTER).findFirst().orElseThrow();
        var oldLinks = List.of(shot, scene, role, mirror, keeper);
        var changed = ok(runtime.dependencies().correct(new Write(session, id(), null, null, null),
                demo.frame(), detail(demo.frame()).linkRevision(), oldLinks, "登记两个服饰位置"));
        ok(runtime.acknowledge(Optional.of(session), changed.key(), Status.OK));
        var newerKeeper = EvidenceProbe.text(runtime, session, Kind.CHARACTER, keeper.input(), "阿岑", "白色披肩");
        var bell = detail(script).effective().stream().filter(l -> l.use() == Use.PROP).findFirst().orElseThrow().input();
        var newerBell = EvidenceProbe.text(runtime, session, Kind.PROP, bell, "铜铃", "新铃换了红穗");
        var newerScene = EvidenceProbe.text(runtime, session, Kind.SCENE, scene.input(), "灯塔湾", "风雨来临");
        var draw = new StepSpec(randomUUID(), demo.frame(), Work.GENERATE, List.of(), List.of(
                new Requirement(shot.input(), null), new Requirement(scene.input(), null),
                new Requirement(story.role, null), new Requirement(mirror.input(), null),
                new Requirement(keeper.input(), null)));
        var plan = createPlan(draw);
        var route = route(plan, draw, story.shot);
        var context = ok(plans.read(route));
        var preview = ok(plans.preview(local, route, draft(context)));
        assertEquals(List.of(story.role, mirror.input(), keeper.input(), scene.input()),
                preview.selectedLinks().stream().map(Link::input).toList());
        assertFalse(preview.prompt().contains("白色披肩"));
        assertTrue(preview.prompt().contains("黑色披肩"));
        assertFalse(preview.prompt().contains("风雨来临"));
        assertFalse(preview.prompt().contains("新铃换了红穗"));
        assertTrue(preview.prompt().contains("菱形袖章") && preview.prompt().contains("圆形袖章"));
        var candidate = ok(plans.generate(local, preview, id()));
        var review = ok(adoption.review(candidate.source().candidate()));
        var first = await(adoption.adopt(review, "甲 · 远眺", "保留镜中旧装与清晨"));
        assertEquals(Status.CHECK, first.outcome().status());
        assertTrue(first.canReconfirm());
        assertTrue(await(adoption.acknowledge(first)));
        ok(plans.ready(candidate.source().task()));
        var saved = await(adoption.reconfirm(first));
        assertEquals(Status.OK, saved.outcome().status(), () -> saved.outcome().problem().message());
        assertTrue(await(adoption.acknowledge(saved)));
        reopen();
        var output = ok(runtime.plans().get(query(), plan)).ordered().getFirst().result();
        var result = detail(output);
        assertEquals(oldLinks, detail(demo.frame()).effective());
        assertEquals(newerScene, detail(scene.input()).info().current());
        assertEquals(newerKeeper, detail(keeper.input()).info().current());
        assertEquals(newerBell, detail(bell).info().current());
        assertTrue(detail(script).effective().stream().anyMatch(link -> link.input().equals(bell)));
        assertEquals(candidate.source(), result.generation());
        assertEquals(List.of(shot, new Link(story.role, role.use(), role.position(), role.note(), null, null),
                mirror, keeper, scene), result.effective());
        assertEquals(1, count("gen_call"));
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

    @ParameterizedTest
    @EnumSource(value = Fact.class, names = {"STARTED", "READY_TO_ACCEPT"})
    void pageStartAndReadinessRecoverAcrossAnIndependentGeneration(Fact interrupted) {
        var other = independentPlan();
        var original = ok(plans.generate(local, preview(), id()));
        var frame = adopt(original).versions().getFirst().saved();
        var running = interrupted == Fact.STARTED ? null : ok(plans.startPage(page()));
        observe(interrupted, runtime.commands(), runtime);
        var answer = running == null ? await(plans.startPage(page())) : await(plans.pageReady(running));
        assertEquals(Status.UNKNOWN, answer.status());
        var held = requests.getLast();
        wire(runtime.plans());
        ok(plans.generate(local, siblingPreview(other), id()));
        reopen();
        var latest = story.read().revision();
        assertEquals(held.fact().expectedRevision() + 2, latest);
        var recovered = ok(plans.pageReady(ok(plans.startPage(page()))));
        assertEquals(AWAITING_ACCEPTANCE, recovered.step().state());
        assertEquals(List.of(new SlotChange(Position.TOP, demo.frame(), frame)), recovered.changes());
        assertEquals(2, count("gen_plan_feedback WHERE step_id='" + story.replace.id() + "' AND fact='" + interrupted + "'"));
        assertEquals(1, count("step_record WHERE step_id='" + story.replace.id() + "' AND fact='" + interrupted + "'"));
        assertEquals(Status.FAILED, ok(runtime.commands().receipt(query(),
                new OpKey(session.project(), Action.FEEDBACK, held.write().id()))).outcome().status());
        assertEquals(0, count("operation WHERE action='REPLACE_SLOTS'"));
        assertEquals(2, count("gen_call"));
    }

    @Test void rejectionAfterReplacementBindingButBeforeFeedbackCommitCannotAdvanceTheStep() {
        var held = interruptedReady();
        var before = story.read();
        var delayed = new CompletableFuture<Request>();
        var release = new CompletableFuture<Result<Receipt>>();
        wire(tap(UpdatePlanService.class, runtime.plans(), (method, args) -> {
            if (!method.equals("feedback")) return null;
            var fact = (Feedback) args[1];
            if (fact.fact() != Fact.READY_TO_ACCEPT || fact.expectedRevision() != before.revision()) return null;
            delayed.complete(new Request((Write) args[0], fact));
            return release;
        }));
        var pending = plans.restoreReady(held.task(), held.candidate());
        var request = await(delayed);
        assertEquals(request.write().id(), pointer(held.task()));
        ok(adoption.reject(ok(adoption.review(held.candidate()))));
        release.complete(await(runtime.plans().feedback(request.write(), request.fact())));
        assertNotEquals(Status.OK, await(pending).status());
        assertEquals(before, story.read());
        assertEquals(CandidateRecord.State.REJECTED, ok(adoption.review(held.candidate())).row().state());
        assertEquals(0, count("step_record WHERE fact='READY_TO_ACCEPT' AND step_id='" + story.draw.id() + "'"));
        assertEquals(2, count("gen_call"));
    }

    @Test void staleUnsentStartCanOnlyCloseTheOriginalReservationWithoutDispatchingIt() {
        var other = independentPlan();
        var task = cutBeforeCore(Fact.STARTED);
        var original = requests.getFirst();
        wire(runtime.plans());
        ok(plans.generate(local, siblingPreview(other), id()));
        reopen();
        observe(null, runtime.commands(), runtime);
        assertEquals(Status.FAILED, await(plans.resume(local, task)).status());
        sameRequest(original, requests.getLast());
        assertEquals(TaskState.FAILED, ok(local.status(task)).state());
        assertEquals(READY, story.read().ordered().getFirst().state());
        assertEquals(0, count("gen_send_intent WHERE task_id='" + task.value() + "'"));
        assertEquals(1, count("gen_call"));
        assertTrue(ok(plans.read(draw())).canGenerate(), "A fresh preview is required");
    }

    @Test void failedAdoptionCanFinishReportingAfterAnIndependentGenerationButMustStillBeDelivered() throws Exception {
        var other = independentPlan();
        var candidate = ok(plans.generate(local, preview(), id()));
        var task = candidate.source().task();
        var review = ok(adoption.review(candidate.source().candidate()));
        OpKey failed;
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + project().resolve("panelweft.sqlite").toUri());
             var ddl = db.createStatement()) {
            ddl.execute("""
                    CREATE TRIGGER interrupt_adopt BEFORE UPDATE OF state ON gen_candidate
                    WHEN NEW.state='ADOPTED' BEGIN SELECT RAISE(ABORT,'injected'); END
                    """);
            var result = await(adoption.adopt(review, "原稿", "故障注入"));
            assertEquals(Status.FAILED, result.outcome().status());
            failed = result.key();
            ddl.execute("DROP TRIGGER interrupt_adopt");
        }
        observe(Fact.FAILED, runtime.commands(), runtime);
        assertEquals(Status.UNKNOWN, await(plans.failed(task, failed)).status());
        wire(runtime.plans());
        ok(plans.generate(local, siblingPreview(other), id()));
        reopen();
        var retainedReview = ok(adoption.review(candidate.source().candidate()));
        var delivery = await(adoption.reconcile(retainedReview));
        assertEquals(failed, delivery.key());
        assertEquals(BLOCKED, ok(plans.failed(task, failed)).step().state());
        assertEquals(2, count("gen_plan_feedback WHERE fact='FAILED' AND basis_id='" + failed.id().value() + "'"));
        assertEquals(1, count("step_record WHERE step_id='" + story.draw.id() + "' AND fact='FAILED'"));
        assertEquals(Status.FAILED, await(plans.restoreReady(task, null)).status());
        assertTrue(await(adoption.acknowledge(delivery)));
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.restoreReady(task, null)).step().state());
        adopt(candidate);
        assertEquals(2, count("gen_call"));
        assertEquals(1, count("generation_archive"));
    }
}

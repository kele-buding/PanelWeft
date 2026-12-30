package org.panelweft.app;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.api.Feedback;
import org.panelweft.generation.api.*;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.api.Code.*;
import static org.panelweft.ui.View.*;

/** Real SQLite plans. Only the read-only GenerationPort status reply is supplied by the fixture. */
class PlanRouteTest {
    @TempDir Path home;
    private final Tasks tasks = new Tasks();
    private final CandidateFixture participant = new CandidateFixture();
    private ProjectRuntime runtime;
    private DemoProject story;
    private UpdateStory flow;
    private Session session;
    private Ref other;

    @BeforeEach void setup() {
        runtime = new ProjectRuntime(home.resolve("home"), CandidateFixture.migrations(), participant, tasks);
        story = DemoProject.seedForUpdate(runtime, home.resolve("project"));
        session = story.session();
        flow = new UpdateStory(runtime, participant, story);
        other = detail(flow.keep).effective().getFirst().input();
    }

    @AfterEach void close() {
        runtime.close();
        assertEquals(0, tasks.reconciled.get(), "Navigation must never reconcile or advance a task");
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
    }

    private static <T> T ok(CompletionStage<Result<T>> stage) {
        var result = await(stage);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private Query query() { return new Query(session, randomUUID()); }
    private Write plain(UUID step) { return new Write(session, new OperationId(randomUUID()), null, null, step); }
    private Detail detail(Ref ref) { return ok(runtime.queries().detail(query(), ref)); }

    private UUID create(StepSpec... steps) {
        var ordered = ok(runtime.plans().preview(query(), List.of(steps)));
        return ok(runtime.plans().create(plain(null), ordered)).objects().getFirst();
    }

    private Ref reviseShot(UUID step) {
        var shot = detail(flow.shot);
        var edit = new AssetEdit(Kind.SHOT, flow.shot, shot.linkRevision(), shot.name(),
                new TextContent("远眺修订版", "", ""), shot.effective(), null, null, null);
        var write = new Write(session, new OperationId(randomUUID()), null, new DraftMark(new DraftId(randomUUID()), 1), step);
        return ok(runtime.commands().save(write, edit)).versions().getFirst().saved();
    }

    private Location route(View view, Ref exact, UUID plan, StepSpec step) {
        return new Location(view, session, exact == null ? null : exact.asset(), exact, null, null, null, null,
                null, null, plan, step == null ? null : step.id());
    }

    private Location task(TaskId task) {
        return new Location(TASK, session, null, null, null, null, null, null, task, null, flow.plan, flow.draw.id());
    }

    private Code check(Location at) { return await(RouteChecks.check(runtime, at)); }

    @Test void explicitHistoricalShotIsNotReplacedWithCurrentOrAnotherValidShot() {
        var current = reviseShot(null);
        var id = flow.create();
        var before = flow.read();
        assertNotEquals(flow.shot, current);
        assertNull(check(route(GENERATE, flow.shot, id, flow.draw)));
        assertEquals(STATE_CONFLICT, check(route(GENERATE, current, id, flow.draw)));
        assertEquals(STATE_CONFLICT, check(route(GENERATE, other, id, flow.draw)));
        assertEquals(ILLEGAL_REFERENCE, check(route(GENERATE, story.frame(), id, flow.draw)));
        assertEquals(before, flow.read());
        assertEquals(0, tasks.reads.get());
    }

    @Test void sourceOrdinalAndChosenRequirementOverrideTheOriginalImageInput() {
        var base = detail(story.frame());
        ok(runtime.dependencies().correct(plain(null), story.frame(), base.linkRevision(),
                List.of(new Link(story.role(), Use.CHARACTER, "袖章", null, null, null),
                        base.effective().getFirst()), "更正角色位置并将角色输入排到分镜之前"));
        assertEquals(Use.SOURCE, detail(story.frame()).effective().getLast().use());
        var current = reviseShot(null);
        var draw = new StepSpec(randomUUID(), story.frame(), Work.GENERATE, List.of(),
                List.of(new Requirement(flow.role, null), new Requirement(current, null)));
        var id = create(draw);
        assertNull(check(route(GENERATE, current, id, draw)));
        assertEquals(STATE_CONFLICT, check(route(GENERATE, flow.shot, id, draw)));
    }

    @Test void onlyTheOwningPlanMayHandOffTheMatchingWorkAndTarget() {
        var id = flow.create();
        var manual = new StepSpec(randomUUID(), flow.role, Work.MANUAL, List.of(), List.of());
        var otherPlan = create(manual);
        assertEquals(STATE_CONFLICT, check(route(GENERATE, flow.shot, otherPlan, flow.draw)));
        assertEquals(STATE_CONFLICT, check(route(GENERATE, flow.shot, randomUUID(), flow.draw)));
        assertEquals(STATE_CONFLICT, check(route(GENERATE, flow.shot, otherPlan, manual)));
        assertEquals(STATE_CONFLICT, check(route(GENERATE, flow.shot, id, flow.replace)));
        assertEquals(INVALID_ARGUMENT, check(route(GENERATE, flow.shot, id, null)));
        assertNull(check(route(PLAN, null, id, flow.replace)));
        assertEquals(STATE_CONFLICT, check(route(PLAN, null, id, manual)));
        assertNull(check(route(EDIT, flow.role, otherPlan, manual)));
        assertEquals(STATE_CONFLICT, check(route(EDIT, story.role(), otherPlan, manual)));
        assertEquals(STATE_CONFLICT, check(route(EDIT, story.frame(), id, flow.draw)));
        assertEquals(STATE_CONFLICT, check(route(PAGE, story.page(), id, flow.replace)));
        assertEquals(STATE_CONFLICT, check(route(PAGE, story.page(), otherPlan, manual)));
        var page = new StepSpec(randomUUID(), story.page(), Work.REPLACE, List.of(), flow.replace.inputs());
        assertEquals(STATE_CONFLICT, check(route(PAGE, story.page(), id, page)));
        assertEquals(0, tasks.reads.get());
    }

    @Test void resumingAnEditRequiresTheDraftOfThatExactBase() {
        var manual = new StepSpec(randomUUID(), flow.role, Work.MANUAL, List.of(), List.of());
        var plan = create(manual);
        for (var base : List.of(flow.role, story.role())) {
            var mark = new DraftMark(new DraftId(randomUUID()), 1);
            var old = detail(base);
            ok(runtime.drafts().put(session, mark, new AssetEdit(old.kind(), base, old.linkRevision(), old.name(),
                    old.content(), old.effective(), null, null, null)));
            var at = new Location(EDIT, session, flow.role.asset(), flow.role, null, mark.draft(), null, null,
                    null, null, plan, manual.id());
            assertEquals(base.equals(flow.role) ? null : STATE_CONFLICT, check(at));
        }
    }

    @Test void pendingPredecessorHasNoFallbackAndDoneRequiresItsExactOfficialResultAfterReopen() {
        var prior = new StepSpec(randomUUID(), flow.shot, Work.MANUAL, List.of(),
                detail(flow.shot).effective().stream().map(l -> new Requirement(l.input(), null)).toList());
        var draw = new StepSpec(randomUUID(), story.frame(), Work.GENERATE, List.of(),
                List.of(new Requirement(null, prior.id()), new Requirement(flow.role, null)));
        var id = create(draw, prior);
        assertEquals(STATE_CONFLICT, check(route(GENERATE, flow.shot, id, draw)));
        ok(runtime.plans().feedback(plain(prior.id()),
                new Feedback(id, prior.id(), 0, Fact.STARTED, null, null, null, null)));
        assertEquals(STATE_CONFLICT, check(route(GENERATE, flow.shot, id, draw)));
        var output = reviseShot(prior.id());
        var request = route(GENERATE, output, id, draw);
        assertEquals(STALE_QUERY, await(RouteChecks.check(runtime, request, 0L)));
        assertNull(check(request));
        assertEquals(STATE_CONFLICT, check(route(GENERATE, flow.shot, id, draw)));
        assertEquals(STATE_CONFLICT, check(route(EDIT, prior.base(), id, prior)));
        ok(runtime.close(session));
        session = ok(runtime.open(null, null, home.resolve("project"))).session();
        assertEquals(SESSION_INVALID, check(request));
        assertNull(check(route(GENERATE, output, id, draw)));
    }

    @Test void staleInputBlocksNewGenerationEvenWhenTheStepRevisionDidNotChange() {
        var id = flow.create();
        var request = route(GENERATE, flow.shot, id, flow.draw);
        var revision = flow.read().revision();
        assertNull(check(request));
        reviseShot(null);
        assertEquals(revision, flow.read().revision());
        assertEquals(StepState.BLOCKED, flow.read().ordered().getFirst().state());
        assertEquals(STATE_CONFLICT, check(request));
        assertNull(check(route(PLAN, null, id, flow.draw)));
    }

    @Test void boundTaskIsReadOnlyAndRequiresItsOwnAttemptAndFrozenShotEvenWhenBlocked() {
        var id = flow.create();
        flow.report(flow.draw, Fact.STARTED);
        var generation = route(GENERATE, flow.shot, id, flow.draw);
        assertEquals(STATE_CONFLICT, check(generation));
        assertEquals(STATE_CONFLICT, check(task(new TaskId(randomUUID()))));
        assertEquals(0, tasks.reads.get());
        var original = task(flow.task);
        tasks.show(flow.task, other, 1);
        assertEquals(STATE_CONFLICT, check(original));
        tasks.show(flow.task, flow.shot, 2);
        assertEquals(STATE_CONFLICT, check(original));
        tasks.show(new TaskId(randomUUID()), flow.shot, 1);
        assertEquals(STATE_CONFLICT, check(original));
        tasks.show(flow.task, flow.shot, 1);
        assertNull(check(original));
        ok(runtime.plans().uncertain(session, id, flow.draw.id(), flow.task, 1, flow.read().revision()));
        var before = flow.read();
        assertNull(check(original));
        assertEquals(STATE_CONFLICT, check(generation));
        assertEquals(before, flow.read());
        assertEquals(5, tasks.reads.get());
    }

    @Test void delayedTaskReplyCannotAuthorizeAnEarlierRevision() {
        flow.create();
        flow.report(flow.draw, Fact.STARTED);
        tasks.show(flow.task, flow.shot, 1);
        tasks.release = new CompletableFuture<>();
        var pending = RouteChecks.check(runtime, task(flow.task));
        await(tasks.asked);
        flow.report(flow.draw, Fact.FAILED);
        tasks.release.complete(Unit.DONE);
        assertEquals(STALE_QUERY, await(pending));
        assertEquals(StepState.BLOCKED, flow.read().ordered().getFirst().state());
    }

    @Test void existingResultAllowsInspectionOfOriginalTaskAndUnlocksThePageButNeverResends() throws Exception {
        var id = flow.create();
        flow.report(flow.draw, Fact.STARTED);
        var selection = flow.candidate();
        flow.report(flow.draw, Fact.READY_TO_ACCEPT);
        var generation = route(GENERATE, flow.shot, id, flow.draw);
        assertEquals(STATE_CONFLICT, check(generation));
        flow.adopt(selection);
        var done = flow.read();
        tasks.show(flow.task, flow.shot, 1);
        assertNull(check(task(flow.task)));
        assertEquals(STATE_CONFLICT, check(generation));
        assertNull(check(route(PAGE, story.page(), id, flow.replace)));
        assertEquals(done, flow.read());
        assertEquals(1, tasks.reads.get());
    }

    @Test void independentGenerationKeepsTheRequestedFormalShotWithoutAnyPlanOrTask() {
        var current = reviseShot(null);
        assertNull(check(route(GENERATE, flow.shot, null, null)));
        assertNull(check(route(GENERATE, current, null, null)));
        assertNull(check(route(GENERATE, other, null, null)));
        assertEquals(INVALID_ARGUMENT, check(route(GENERATE, null, null, null)));
        assertEquals(ILLEGAL_REFERENCE, check(route(GENERATE, story.frame(), null, null)));
        assertEquals(0, tasks.reads.get());
    }

    private static final class Tasks implements GenerationPort {
        final AtomicInteger reads = new AtomicInteger();
        final AtomicInteger reconciled = new AtomicInteger();
        final CompletableFuture<Unit> asked = new CompletableFuture<>();
        CompletableFuture<Unit> release = completedFuture(Unit.DONE);
        private TaskView view;
        void show(TaskId task, Ref shot, int attempt) {
            view = new TaskView(task, shot, Mode.MOCK, attempt, TaskState.RUNNING, 1, 0, null,
                    Support.YES, Support.NO, null);
        }
        public CompletionStage<Result<TaskView>> status(Query query, TaskId task) {
            reads.incrementAndGet();
            var reply = view;
            asked.complete(Unit.DONE);
            return release.thenApply(ignored -> org.panelweft.core.Results.ok(reply));
        }
        public CompletionStage<Result<TaskView>> reconcile(Session session, TaskId task, int attempt) {
            reconciled.incrementAndGet();
            throw new AssertionError("No automatic task reconciliation");
        }
        public CompletionStage<Result<Unit>> quiesce(Session session, boolean detachConfirmed) {
            return completedFuture(org.panelweft.core.Results.ok(Unit.DONE));
        }
        public CompletionStage<Result<Unit>> resume(Session session) {
            return completedFuture(org.panelweft.core.Results.ok(Unit.DONE));
        }
    }
}

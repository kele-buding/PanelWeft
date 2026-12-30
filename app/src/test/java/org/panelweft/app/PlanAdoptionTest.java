package org.panelweft.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.api.Feedback;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.api.StepState.*;

/** S10/J15. Only the provider result and generation participant are controlled fixtures. */
class PlanAdoptionTest {
    @TempDir Path home;
    private final CandidateFixture participant = new CandidateFixture();
    private TaskId task;
    private UpdateStory flow;
    private ProjectRuntime runtime;
    private Session session;
    private DemoProject story;
    private UUID plan;
    private StepSpec draw;
    private StepSpec replace;

    private static <T> T ok(CompletionStage<Result<T>> response) {
        var result = response.toCompletableFuture().orTimeout(25, TimeUnit.SECONDS).join();
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }
    private static void conflict(CompletionStage<? extends Result<?>> response) {
        var result = response.toCompletableFuture().orTimeout(25, TimeUnit.SECONDS).join();
        assertEquals(Code.STATE_CONFLICT, result.problem().code());
    }

    private Query query() { return new Query(session, randomUUID()); }
    private Write plain(UUID step) { return new Write(session, new OperationId(randomUUID()), null, null, step); }
    private Write edit() {
        return new Write(session, new OperationId(randomUUID()), null, new DraftMark(new DraftId(randomUUID()), 0),
                replace.id());
    }
    private Plan read() { return ok(runtime.plans().get(query(), plan)); }
    private Detail detail(Ref ref) { return ok(runtime.queries().detail(query(), ref)); }
    private Summary summary(Ref ref) { return ok(runtime.queries().summary(query(), ref.asset())); }
    private List<Issue> causes(Ref ref) {
        return ok(runtime.dependencies().impacts(new Window(query(), 0, 50, null), ref)).items().getFirst().causes();
    }
    private void states(StepState first, StepState second) {
        assertEquals(List.of(first, second), read().ordered().stream().map(Step::state).toList());
    }
    private void reopen() {
        ok(runtime.close(session));
        session = ok(runtime.open(null, null, home.resolve("潮汐邮局"))).session();
    }

    @BeforeEach void start() {
        runtime = new ProjectRuntime(home.resolve("目录"), CandidateFixture.migrations(), participant);
        story = DemoProject.seedForUpdate(runtime, home.resolve("潮汐邮局"));
        session = story.session();
        flow = new UpdateStory(runtime, participant, story, 2);
        task = flow.task;
        draw = flow.draw;
        replace = flow.replace;
        assertTrue(detail(flow.shot).effective().stream().anyMatch(l -> l.input().equals(story.role())));
        var other = detail(flow.keep).effective().getFirst().input();
        assertTrue(detail(other).effective().stream().anyMatch(l -> l.input().equals(story.role())));
        assertTrue(causes(flow.keep).stream().anyMatch(i -> i.state() == IssueState.KEPT));
        plan = flow.create();
        states(READY, WAITING);
    }

    @AfterEach void close() { runtime.close(); }

    private Feedback feedback(StepSpec step, Fact fact, TaskId id, Integer attempt, OpKey saved) {
        return new Feedback(plan, step.id(), read().revision(), fact, id, attempt, saved, null);
    }

    @Test void unchangedReplacementCannotCreateAnUnfinishableStep() {
        var unchanged = new StepSpec(randomUUID(), story.page(), Work.REPLACE, replace.issues(),
                List.of(new Requirement(story.frame(), null), new Requirement(flow.keep, null)));
        var rejected = runtime.plans().preview(query(), List.of(unchanged)).toCompletableFuture().join();
        assertEquals(Code.INVALID_ARGUMENT, rejected.problem().code());
        assertEquals(unchanged.id() + "/slots", rejected.problem().location());
        conflict(runtime.plans().resumeReplacement(query(), plan, replace.id(), read().revision()));
        states(READY, WAITING);
    }

    @Test void failedArchiveRetryCommitsOnceAndOnlyASeparateSwapChangesTheSelectedSlot() throws Exception {
        flow.report(draw, Fact.STARTED);
        assertEquals(task, read().ordered().getFirst().task());
        assertEquals(2, read().ordered().getFirst().attempt());
        var late = flow.candidate(1);
        var adoption = flow.candidate();
        states(RUNNING, WAITING);
        conflict(runtime.plans().feedback(plain(draw.id()), feedback(draw, Fact.READY_TO_ACCEPT, task, 1, null)));
        conflict(runtime.candidates().adopt(plain(draw.id()), adoption));
        flow.report(draw, Fact.READY_TO_ACCEPT);
        states(AWAITING_ACCEPTANCE, WAITING);
        conflict(runtime.candidates().adopt(plain(draw.id()), late));
        participant.rejectLink = true;
        var failure = runtime.candidates().adopt(plain(draw.id()), adoption).toCompletableFuture().join();
        assertEquals(Code.PERSISTENCE_ERROR, failure.problem().code());
        assertEquals(1, summary(story.frame()).versionCount());
        flow.report(draw, Fact.FAILED);
        reopen();
        states(BLOCKED, BLOCKED);
        participant.rejectLink = false;
        flow.report(draw, Fact.READY_TO_ACCEPT);
        var key = plain(draw.id());
        var adopted = ok(runtime.candidates().adopt(key, adoption));
        var result = adopted.versions().getFirst().saved();
        states(DONE, READY);
        assertEquals(result, read().ordered().getFirst().result());
        assertEquals(story.page(), summary(story.page()).current());
        reopen();
        var replay = new Write(session, key.id(), null, null, draw.id());
        assertEquals(adopted, ok(runtime.candidates().adopt(replay, adoption)));
        var verify = feedback(draw, Fact.SAVED, task, 2, adopted.key());
        assertFalse(ok(runtime.plans().feedback(plain(draw.id()), verify)).changed());
        assertEquals(2, summary(story.frame()).versionCount());
        assertEquals(adoption.selected().source(), detail(result).generation());
        assertEquals(1, summary(story.page()).versionCount());
        flow.report(replace, Fact.STARTED);
        flow.report(replace, Fact.FAILED);
        reopen();
        assertEquals(Fact.STARTED, ok(runtime.plans().resumeReplacement(query(), plan, replace.id(), read().revision())));
        flow.report(replace, Fact.STARTED);
        var wrong = new SlotChange(Position.BOTTOM, flow.keep, result);
        conflict(runtime.commands().replaceSlots(edit(), new Swap(story.page(), 0, List.of(wrong), List.of(), null, null)));
        assertEquals(1, summary(story.page()).versionCount());
        var swapped = flow.swap(result);
        var page = swapped.versions().getFirst().saved();
        states(DONE, DONE);
        var finalPlan = read();
        reopen();
        assertEquals(finalPlan, read());
        assertEquals(page, read().ordered().getLast().result());
        assertEquals(2, summary(story.page()).versionCount());
        assertEquals(flow.keep, summary(flow.keep).current());
        var diff = ok(runtime.versions().compare(query(), story.page(), page));
        assertEquals(List.of(story.frame()), diff.removed().stream().map(Link::input).toList());
        assertEquals(List.of(result), diff.added().stream().map(Link::input).toList());
        assertEquals(flow.keep, diff.right().effective().getLast().input());
        assertEquals(story.role(), detail(story.frame()).effective().getLast().input());
        assertEquals(flow.role, detail(result).effective().getLast().input());
    }

    @Test void uncertainAttemptSurvivesReopenAndCannotBeRestartedByChangingKeys() {
        flow.report(draw, Fact.STARTED);
        ok(runtime.plans().uncertain(session, plan, draw.id(), task, 2, read().revision()));
        reopen();
        states(BLOCKED, BLOCKED);
        conflict(runtime.plans().feedback(plain(draw.id()), feedback(draw, Fact.STARTED, task, 2, null)));
        conflict(runtime.plans().feedback(plain(draw.id()), feedback(draw, Fact.STARTED, task, 3, null)));
        conflict(runtime.plans().resumeTracking(session, plan, draw.id(), task, 1, read().revision()));
        ok(runtime.plans().resumeTracking(session, plan, draw.id(), task, 2, read().revision()));
        states(RUNNING, WAITING);
        flow.report(draw, Fact.CANCELLED);
        conflict(runtime.plans().feedback(plain(draw.id()), feedback(draw, Fact.READY_TO_ACCEPT, task, 2, null)));
        states(BLOCKED, BLOCKED);
    }

    @Test void readinessRequiresTheRetainedImageOfThisAttemptToRemainReadable() throws Exception {
        flow.report(draw, Fact.STARTED);
        flow.candidate(1);
        conflict(runtime.plans().feedback(plain(draw.id()), feedback(draw, Fact.READY_TO_ACCEPT, task, 2, null)));
        var adoption = flow.candidate();
        var file = home.resolve("潮汐邮局").resolve("resources").resolve(adoption.selected().image().value().toString());
        var backup = Files.move(file, home.resolve("临时移出原件"));
        var result = runtime.plans().feedback(plain(draw.id()), feedback(draw, Fact.READY_TO_ACCEPT, task, 2, null))
                .toCompletableFuture().orTimeout(25, TimeUnit.SECONDS).join();
        assertEquals(Code.RESOURCE_UNREADABLE, result.problem().code());
        states(RUNNING, WAITING);
        Files.move(backup, file);
        flow.report(draw, Fact.READY_TO_ACCEPT);
        states(AWAITING_ACCEPTANCE, WAITING);
    }
}

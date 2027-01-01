package org.panelweft.app;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.core.Results;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.candidate.CandidateAdoption;
import org.panelweft.generation.plan.PlanWorkflow;
import org.panelweft.generation.store.*;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** I02-06. Compare the frozen selection, delivery ledger and recalculated impacts in the same SQLite project. */
class IncrementalBasisTest {
    @TempDir Path home;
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
        runtime = ProjectRuntime.assemble(home.resolve("索引"), module);
        tx = module.tx;
        demo = DemoProject.seedForUpdate(runtime, project());
        session = demo.session();
        story = new UpdateStory(runtime, null, demo);
        wire();
    }
    @AfterEach void close() { runtime.close(); }
    private Path project() { return home.resolve("潮汐邮局"); }
    private Query query() { return new Query(session, randomUUID()); }
    private static OperationId operation() { return new OperationId(randomUUID()); }
    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
    }
    private static <T> T ok(CompletionStage<Result<T>> stage) {
        var result = await(stage);
        assertEquals(Status.OK, result.status(), () -> String.valueOf(result.problem()));
        return result.value();
    }

    private void wire() {
        var repository = new GenerationRepository();
        plans = new PlanWorkflow(session, runtime.plans(), runtime.queries(), runtime.commands(), runtime, repository, tx);
        plans.useReadyCheck(runtime.plans()::generationReady);
        local = ok(runtime.localGeneration().orElseThrow().execute(session,
                service -> CompletableFuture.completedFuture(Results.ok(service))));
        local.planGuard(plans::beforeSend);
        adoption = new CandidateAdoption(session, repository, tx, runtime.queries(), runtime.commands(),
                runtime.resources(), runtime.candidates(), runtime);
    }

    private void reopen() {
        ok(runtime.close(session));
        session = ok(runtime.open(null, null, project())).session();
        wire();
    }

    private Location draw() {
        return new Location(View.GENERATE, session, story.shot.asset(), story.shot, null, null, null, null,
                null, null, story.plan, story.draw.id());
    }

    private int count(String table) {
        return SqliteProjectStorage.inspect(project(), () -> sql().query("SELECT count(*) FROM " + table,
                row -> row.getInt(1)).getFirst());
    }

    private List<OpKey> pending(Action action) {
        return ok(runtime.pending(runtime.session())).stream().map(PendingOperation::key)
                .filter(key -> key.action() == action).toList();
    }

    private Ref change(Ref original, String description) {
        return EvidenceProbe.text(runtime, session, Kind.CHARACTER, original, "林遥", description);
    }

    private List<Issue> impacts(Ref output) {
        return ok(runtime.dependencies().impacts(new Window(query(), 0, 50, null), output)).items().stream()
                .flatMap(impact -> impact.causes().stream()).filter(i -> demo.role().equals(i.actual())).toList();
    }

    private void verifyImpacts(Ref current) {
        var open = impacts(null);
        for (var output : List.of(demo.frame(), story.keep, demo.page())) {
            var summary = ok(runtime.queries().summary(query(), output.asset()));
            assertEquals(output, summary.current());
            assertEquals(1, summary.versionCount());
            var affected = open.stream().filter(i -> i.output().equals(output)).toList();
            assertEquals(1, affected.size());
            var change = affected.getFirst();
            assertEquals(IssueState.OPEN, change.state());
            assertEquals(current, change.target());
            if (output.equals(demo.page())) {
                assertNotEquals(demo.issue(), change.id());
                assertEquals(Set.of("TOP", "BOTTOM"), Set.copyOf(change.positions()));
            }
        }
        var previous = impacts(demo.page()).stream().filter(i -> i.id().equals(demo.issue())).findFirst().orElseThrow();
        assertEquals(story.role, previous.target());
        assertEquals(IssueState.RESOLVED, previous.state());
        var layout = (PageLayout) ok(runtime.queries().detail(query(), demo.page())).content();
        assertEquals(List.of(new Slot(Position.TOP, demo.frame()), new Slot(Position.BOTTOM, story.keep)), layout.slots());
    }

    private void verifyBlocked(Plan original) {
        var plan = story.read();
        assertEquals(original.revision(), plan.revision());
        assertEquals(List.of(story.draw, story.replace), plan.ordered().stream().map(Step::spec).toList());
        assertTrue(plan.ordered().stream().allMatch(step ->
                step.state() == StepState.BLOCKED && step.result() == null && step.message() != null));
        assertEquals(original.ordered().getFirst().task(), plan.ordered().getFirst().task());
    }

    @Test void changeAfterPreviewRejectsOriginalCreateAndKeepsTheSameReceiptAcrossRestart() {
        var preview = ok(runtime.plans().preview(query(), List.of(story.replace, story.draw)));
        var next = change(story.role, "改为双线袖章");
        var write = new Write(session, operation(), null, null, null);
        var key = new OpKey(session.project(), Action.CREATE_PLAN, write.id());
        var result = await(runtime.plans().create(write, preview));
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.STALE_QUERY, result.problem().code());
        assertEquals(result, await(runtime.plans().create(write, preview)));
        assertEquals(List.of(story.draw, story.replace), preview.selected());
        verifyImpacts(next);
        reopen();
        assertEquals(List.of(key), pending(Action.CREATE_PLAN));
        assertEquals(result, ok(runtime.commands().receipt(query(), key)).outcome());
        ok(runtime.acknowledge(runtime.session(), key, Status.FAILED));
        assertTrue(pending(Action.CREATE_PLAN).isEmpty());
        assertTrue(ok(runtime.plans().list(new Window(query(), 0, 50, null))).items().isEmpty());
        assertEquals(1, count("operation WHERE action='CREATE_PLAN'"));
        assertEquals(0, count("gen_task"));
        verifyImpacts(next);
    }

    @Test void changeAfterCreationBlocksHandoffWithoutPersistingAFalseFailureOrStartingGeneration() {
        story.create();
        var original = story.read();
        var next = change(story.role, "将徽记改到右臂");
        verifyBlocked(original);
        assertEquals(Code.STATE_CONFLICT, await(RouteChecks.check(runtime, draw(), original.revision())));
        assertEquals(Code.STATE_CONFLICT, await(runtime.plans().handoff(query(), story.plan, story.draw.id(),
                original.revision(), Work.GENERATE, null, null)).problem().code());
        assertEquals(Status.FAILED, await(plans.read(draw())).status());
        verifyImpacts(next);
        reopen();
        verifyBlocked(original);
        verifyImpacts(next);
        assertEquals(Code.STATE_CONFLICT, await(RouteChecks.check(runtime, draw(), original.revision())));
        assertEquals(0, count("operation WHERE action='FEEDBACK'"));
        assertEquals(0, count("gen_task"));
        assertEquals(0, count("gen_call"));
    }

    private CandidateAdoption.Review generateAndReview() {
        story.create();
        var draft = new GenerationDraft(new TaskId(randomUUID()), ok(plans.read(draw())).selectedLinks(), demo.frame(),
                "重绘袖章", new Parameters(1, null, null, null), LocalGeneration.MOCK.endpoint().id());
        var view = ok(plans.generate(local, ok(plans.preview(local, draw(), draft)), operation()));
        var review = ok(adoption.review(view.source().candidate()));
        assertEquals(view, review.view());
        var retained = new OpKey(session.project(), Action.RETAIN, review.row().retainOperationId());
        ok(runtime.acknowledge(runtime.session(), retained, Status.OK));
        assertEquals(StepState.AWAITING_ACCEPTANCE,
                ok(plans.inspectCandidate(view.source().task(), view.source().candidate())).step().state());
        return review;
    }

    private void verifyCandidate(CandidateAdoption.Review review, Ref current, String version) {
        var source = review.view().source();
        var latest = ok(adoption.review(source.candidate()));
        assertEquals(review.view(), latest.view());
        assertNull(latest.adopted());
        assertTrue(latest.comparisons().stream().anyMatch(row -> !row.target() && story.role.equals(row.original())
                && row.before().equals("V2") && row.now().equals(version) && row.current().equals(current)));
        assertEquals(Status.FAILED, await(plans.inspectCandidate(source.task(), source.candidate())).status());
        assertEquals(Status.FAILED, await(plans.ready(source.task())).status());
        var page = new Location(View.CANDIDATE, session, null, null, null, null, null, null, source.task(),
                source.candidate(), story.plan, story.draw.id());
        assertNull(await(RouteChecks.check(runtime, page)), "原候选仍可回看");
        assertEquals(1, count("gen_task"));
        assertEquals(1, count("gen_call"));
        assertEquals(1, count("gen_candidate WHERE state='AVAILABLE'"));
        assertEquals(2, count("operation WHERE action='FEEDBACK'"));
        assertEquals(0, count("generation_archive"));
        verifyImpacts(current);
    }

    @Test void changeAfterCandidateThenAgainAfterReviewPreservesOriginalEvidenceAndUpdatesDifferences() {
        var review = generateAndReview();
        var original = story.read();
        var third = change(story.role, "改为三道杠");
        verifyCandidate(review, third, "V3");
        var fourth = change(third, "改为四道杠");
        verifyCandidate(review, fourth, "V4");
        reopen();
        verifyBlocked(original);
        verifyCandidate(review, fourth, "V4");
        assertEquals(0, count("operation WHERE action='ADOPT'"));
    }

    @Test void changeAfterFinalPreflightYieldsRecoverableCheckAndNeverAdoptsTheNewCurrentSilently() {
        var review = generateAndReview();
        var original = story.read();
        var source = review.view().source();
        ok(plans.ready(source.task()));
        // The save occurs in the remaining interval between the UI's ready check and Core's actual write.
        var third = change(story.role, "袖章为白底");
        var first = await(adoption.adopt(review, "甲 · 远眺", "已确认的旧外观"));
        assertEquals(Status.CHECK, first.outcome().status());
        assertTrue(first.canReconfirm());
        assertTrue(first.comparisons().stream().anyMatch(row ->
                story.role.equals(row.original()) && third.equals(row.current())));
        var fourth = change(third, "袖章改为黑底");
        reopen();
        var current = ok(adoption.review(source.candidate()));
        assertEquals(first.key(), current.pending());
        var recovered = await(adoption.reconcile(current));
        assertEquals(first.key(), recovered.key());
        assertEquals(first.outcome(), recovered.outcome());
        assertFalse(recovered.canReconfirm(), "重启后没有原确认正文，不能代替用户继续采用");
        assertTrue(await(adoption.acknowledge(recovered)));
        assertTrue(pending(Action.ADOPT).isEmpty());
        assertEquals(1, count("operation WHERE action='ADOPT'"));
        verifyBlocked(original);
        verifyCandidate(review, fourth, "V4");
    }
}

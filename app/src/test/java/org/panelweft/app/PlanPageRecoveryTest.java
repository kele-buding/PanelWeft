package org.panelweft.app;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.api.Feedback;
import org.panelweft.core.Results;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.candidate.CandidateAdoption;
import org.panelweft.generation.page.*;
import org.panelweft.generation.plan.*;
import org.panelweft.generation.store.*;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.api.StepState.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Real Core journal, SQLite rollback, generation, adoption, page writer and new-session delivery. */
class PlanPageRecoveryTest {
    @TempDir Path home;
    private ProjectRuntime runtime;
    private ProjectTxSupport tx;
    private Session session;
    private DemoProject demo;
    private UpdateStory story;
    private PlanWorkflow plans;
    private Swap swap;
    private DraftMark mark;
    private Ref newFrame;
    private int initialFeedbacks;

    private Path project() { return home.resolve("计划交付"); }
    private OperationId id() { return new OperationId(randomUUID()); }
    private Query query() { return new Query(session, randomUUID()); }
    private Location page() {
        return new Location(View.PAGE, session, demo.page().asset(), demo.page(), null, null, null, null,
                null, null, story.plan, story.replace.id());
    }

    private static <T> T await(CompletionStage<T> work) {
        return work.toCompletableFuture().orTimeout(15, TimeUnit.SECONDS).join();
    }

    private static <T> T ok(CompletionStage<Result<T>> work) {
        var reply = await(work);
        assertEquals(Status.OK, reply.status(), () -> reply.problem().code() + " " + reply.problem().message());
        return reply.value();
    }

    private void wire(UpdatePlanService updates) {
        plans = new PlanWorkflow(session, updates, runtime.queries(), runtime.commands(), runtime,
                new GenerationRepository(), tx);
    }

    @BeforeEach void setup() {
        var module = new PlanPageWorkbenchProbe.Module();
        runtime = ProjectRuntime.assemble(home.resolve("索引"), module);
        tx = module.tx;
        demo = DemoProject.seedForUpdate(runtime, project());
        session = demo.session();
        story = new UpdateStory(runtime, null, demo);
        story.create();
        wire(runtime.plans());
        var local = ok(runtime.localGeneration().orElseThrow().execute(session,
                service -> CompletableFuture.completedFuture(Results.ok(service))));
        local.planGuard(plans::beforeSend);
        var draw = new Location(View.GENERATE, session, story.shot.asset(), story.shot, null, null, null, null,
                null, null, story.plan, story.draw.id());
        var draft = new GenerationDraft(new TaskId(randomUUID()), ok(plans.read(draw)).selectedLinks(), demo.frame(),
                "菱形袖章", new Parameters(1, null, null, null), LocalGeneration.MOCK.endpoint().id());
        var candidate = ok(plans.generate(local, ok(plans.preview(local, draw, draft)), id()));
        var adoption = new CandidateAdoption(session, new GenerationRepository(), tx, runtime.queries(),
                runtime.commands(), runtime.resources(), runtime.candidates(), runtime);
        var review = ok(adoption.review(candidate.source().candidate()));
        var retained = new OpKey(session.project(), Action.RETAIN, review.row().retainOperationId());
        ok(runtime.acknowledge(runtime.session(), retained, Status.OK));
        var delivery = await(adoption.adopt(review, "甲 · 远眺", "按计划采用"));
        assertEquals(Status.OK, delivery.outcome().status());
        assertTrue(await(adoption.acknowledge(delivery)));
        newFrame = delivery.outcome().value().versions().getFirst().saved();

        var ready = ok(plans.pageReady(ok(plans.startPage(page()))));
        var service = new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands());
        var prepared = service.freeze(new PageDraftCoordinator(runtime.drafts(), new DraftId(randomUUID())),
                ok(service.loadHints(session, demo.page())), ready.changes(), List.of(), null, "按更新计划换图");
        assertEquals(Status.OK, prepared.status());
        swap = prepared.value().swap();
        mark = prepared.value().submitted();
        initialFeedbacks = count("operation WHERE action='FEEDBACK'");
        verify(AWAITING_ACCEPTANCE, 0, 0);
    }

    @AfterEach void close() { runtime.close(); }

    private void reopen() {
        var old = session;
        ok(runtime.close(session));
        session = ok(runtime.open(null, null, project())).session();
        assertNotEquals(old, session);
        wire(runtime.plans());
    }

    private int count(String target) {
        return SqliteProjectStorage.inspect(project(), () -> sql().query("SELECT count(*) FROM " + target,
                row -> row.getInt(1)).getFirst());
    }

    private void verify(StepState state, int writes, int feedbacks) {
        var step = story.read().ordered().getLast();
        assertEquals(state, step.state());
        assertEquals(writes, count("operation WHERE action='REPLACE_SLOTS'"));
        assertEquals(initialFeedbacks + feedbacks, count("operation WHERE action='FEEDBACK'"));
        assertEquals(1, count("gen_call"));
        assertEquals(1, count("gen_candidate WHERE state='ADOPTED'"));
        var original = ok(runtime.queries().detail(query(), demo.page()));
        assertEquals(List.of(demo.frame(), story.keep), original.effective().stream().map(Link::input).toList());
        assertEquals(state == DONE ? 2 : 1,
                count("asset_version WHERE asset_id='" + demo.page().asset().value() + "'"));
        assertEquals(state == DONE ? step.result() : demo.page(), original.info().current());
        if (state == DONE) {
            var changed = ok(runtime.queries().detail(query(), step.result()));
            assertEquals(List.of(newFrame, story.keep), changed.effective().stream().map(Link::input).toList());
        }
    }

    private Write planned(Evidence evidence) {
        var write = new Write(session, id(), evidence, mark, story.replace.id());
        ok(plans.pageWrites().record(ok(plans.read(page())), write, swap));
        return write;
    }

    private List<PendingOperation> swaps() {
        return ok(runtime.pending(runtime.session())).stream()
                .filter(item -> item.key().action() == Action.REPLACE_SLOTS).toList();
    }

    private PendingOperation original(OpKey expected) {
        var item = ok(plans.pageWrites().pending(page(), demo.page().asset())).orElseThrow();
        assertEquals(expected, item.key());
        assertEquals(mark, item.submitted());
        assertEquals(demo.page().asset(), item.asset());
        return item;
    }

    private OpKey failSwap(boolean planned) throws Exception {
        var write = planned ? planned(null) : new Write(session, id(), null, mark, null);
        var key = new OpKey(session.project(), Action.REPLACE_SLOTS, write.id());
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + project().resolve("panelweft.sqlite").toUri());
             var statement = db.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER block_version BEFORE INSERT ON asset_version
                    BEGIN SELECT RAISE(ABORT,'injected page error'); END
                    """);
            var result = await(runtime.commands().replaceSlots(write, swap));
            assertEquals(Status.FAILED, result.status());
            assertEquals(result, ok(runtime.commands().receipt(query(), key)).outcome());
            statement.execute("DROP TRIGGER block_version");
        }
        assertEquals(List.of(key), swaps().stream().map(PendingOperation::key).toList());
        verify(AWAITING_ACCEPTANCE, 1, 0);
        return key;
    }

    private CompletionStage<Result<PlanContext>> report(OpKey key) {
        var item = original(key);
        var result = ok(runtime.commands().receipt(query(), key)).outcome();
        return plans.pageWrites().failed(page(), item.key(), item.submitted(), result);
    }

    @Test void failedPageAndLostAcknowledgementRecoverAcrossSessionsOnlyOnce() throws Exception {
        var key = failSwap(true);
        reopen();
        assertEquals(Status.FAILED, await(plans.pageWrites().pending(null, demo.page().asset())).status());
        assertEquals(BLOCKED, ok(report(key)).step().state());
        verify(BLOCKED, 1, 1);
        assertEquals(Status.FAILED, await(plans.startPage(page())).status());
        // Exit after FEEDBACK committed, before the failed REPLACE_SLOTS was acknowledged.
        reopen();
        assertEquals(BLOCKED, ok(report(key)).step().state());
        assertEquals(1, count("gen_plan_feedback WHERE basis_action='REPLACE_SLOTS'"));
        verify(BLOCKED, 1, 1);
        ok(runtime.acknowledge(runtime.session(), key, Status.FAILED));
        assertTrue(swaps().isEmpty());
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.startPage(page())).step().state());
        verify(AWAITING_ACCEPTANCE, 1, 2);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void missingFailureFeedbackReplyReusesOnlyItsOriginalKey(boolean receivedByCore) throws Exception {
        var key = failSwap(true);
        var updates = runtime.plans();
        wire((UpdatePlanService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{UpdatePlanService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("feedback") && ((Feedback) args[1]).fact() == Fact.FAILED) {
                        if (!receivedByCore) return CompletableFuture.completedFuture(Results.fail(Code.PENDING));
                        return updates.feedback((Write) args[0], (Feedback) args[1])
                                .thenApply(ignored -> Results.fail(Code.PENDING));
                    }
                    return method.invoke(updates, args);
                }));
        assertEquals(Status.UNKNOWN, await(report(key)).status());
        assertEquals(1, swaps().size());
        assertEquals(1, count("gen_plan_feedback WHERE basis_action='REPLACE_SLOTS'"));
        verify(receivedByCore ? BLOCKED : AWAITING_ACCEPTANCE, 1, receivedByCore ? 1 : 0);
        reopen();
        assertEquals(BLOCKED, ok(report(key)).step().state());
        assertEquals(1, count("gen_plan_feedback WHERE basis_action='REPLACE_SLOTS'"));
        verify(BLOCKED, 1, 1);
        ok(runtime.acknowledge(runtime.session(), key, Status.FAILED));
        assertTrue(swaps().isEmpty());
    }

    @Test void unrelatedSwapOnSamePageAndDraftIsNeverClaimedByPlan() throws Exception {
        // An earlier local intent sharing page and marker never reached Core.
        var abandoned = planned(null);
        var key = failSwap(false);
        assertNotEquals(abandoned.id(), key.id());
        reopen();
        assertEquals(Status.FAILED, await(plans.pageWrites().pending(page(), demo.page().asset())).status());
        assertEquals(key, ok(plans.pageWrites().pending(null, demo.page().asset())).orElseThrow().key());
        assertEquals(Status.FAILED, await(plans.pageFailed(ok(plans.read(page())))).status());
        assertEquals(1, swaps().size());
        verify(AWAITING_ACCEPTANCE, 1, 0);
    }

    @Test void wrongIdentityOrChangedPlanCannotReportAGenericFailure() throws Exception {
        var key = failSwap(true);
        var result = ok(runtime.commands().receipt(query(), key)).outcome();
        var wrongPage = new Ref(demo.page().asset(), new VersionId(randomUUID()));
        var wrongEntry = new Location(View.PAGE, session, wrongPage.asset(), wrongPage, null, null,
                null, null, null, null, story.plan, story.replace.id());
        var writes = plans.pageWrites();
        assertEquals(Status.FAILED, await(writes.failed(wrongEntry, key, mark, result)).status());
        assertEquals(Status.FAILED, await(writes.failed(page(), key,
                new DraftMark(mark.draft(), mark.sequence() + 1), result)).status());
        assertEquals(Status.FAILED, await(writes.failed(page(), key, mark, Results.fail(Code.STATE_CONFLICT))).status());
        verify(AWAITING_ACCEPTANCE, 1, 0);
        story.report(story.replace, Fact.FAILED);
        story.report(story.replace, Fact.READY_TO_ACCEPT);
        reopen();
        assertNotEquals(Status.OK, await(report(key)).status());
        verify(AWAITING_ACCEPTANCE, 1, 2);
        assertEquals(1, swaps().size());
    }

    @Test void duplicateNameCheckAndReconfirmationPreserveBothSlotsAndHistory() {
        var page = ok(runtime.queries().detail(query(), demo.page()));
        var extra = new PageEdit(null, page.name(), (PageLayout) page.content(),
                ok(runtime.structures().order(query(), OrderKind.PAGES)).revision(), null, null, null, null);
        var other = new DraftMark(new DraftId(randomUUID()), 1);
        var first = new Write(session, id(), null, other, null);
        var check = await(runtime.commands().savePage(first, extra));
        assertEquals(Status.CHECK, check.status());
        ok(runtime.acknowledge(runtime.session(), new OpKey(session.project(), Action.SAVE_PAGE, first.id()), Status.CHECK));
        var added = ok(runtime.commands().savePage(new Write(session, id(), check.problem().evidence(), other, null), extra));
        ok(runtime.acknowledge(runtime.session(), added.key(), Status.OK));
        var attempt = planned(null);
        var result = await(runtime.commands().replaceSlots(attempt, swap));
        assertEquals(Status.CHECK, result.status());
        assertEquals(Code.DUPLICATE_NAME, result.problem().code());
        var prior = new OpKey(session.project(), Action.REPLACE_SLOTS, attempt.id());
        assertEquals(Status.CHECK, original(prior).status());
        assertEquals(Status.FAILED, await(report(prior)).status());
        verify(AWAITING_ACCEPTANCE, 1, 0);
        ok(runtime.acknowledge(runtime.session(), prior, Status.CHECK));
        var saved = ok(runtime.commands().replaceSlots(planned(result.problem().evidence()), swap));
        verify(DONE, 2, 0);
        reopen();
        assertEquals(Status.OK, original(saved.key()).status());
        assertEquals(saved.key(), ok(plans.pageWrites().pending(null, demo.page().asset())).orElseThrow().key());
        assertEquals(saved, ok(runtime.commands().receipt(query(), saved.key())).outcome().value());
        ok(runtime.acknowledge(runtime.session(), saved.key(), Status.OK));
        assertTrue(swaps().isEmpty());
        verify(DONE, 2, 0);
    }
}

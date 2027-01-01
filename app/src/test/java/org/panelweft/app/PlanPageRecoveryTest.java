package org.panelweft.app;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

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
    private final List<StepSpec> independent = new ArrayList<>();

    private Path project() { return home.resolve("计划交付"); }
    private OperationId id() { return new OperationId(randomUUID()); }
    private Query query() { return new Query(session, randomUUID()); }
    private Location page() {
        return page(demo.page(), story.plan, story.replace.id());
    }

    private Location page(Ref base, UUID plan, UUID step) {
        return new Location(View.PAGE, session, base.asset(), base, null, null, null, null, null, null, plan, step);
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
        plans.pageWrites().useResumeCheck(runtime.plans()::resumeReplacement);
    }

    @BeforeEach void setup(TestInfo info) {
        var module = new PlanPageWorkbenchProbe.Module();
        runtime = ProjectRuntime.assemble(home.resolve("索引"), module);
        tx = module.tx;
        demo = DemoProject.seedForUpdate(runtime, project());
        session = demo.session();
        story = new UpdateStory(runtime, null, demo);
        if (info.getTags().contains("independent")) {
            for (String name : List.of("船长", "报童")) {
                var role = EvidenceProbe.text(runtime, session, Kind.CHARACTER, null, name, "独立手改");
                independent.add(new StepSpec(randomUUID(), role, Work.MANUAL, List.of(), List.of()));
            }
            var selected = new ArrayList<>(independent);
            selected.add(story.draw);
            selected.add(story.replace);
            var preview = ok(runtime.plans().preview(query(), selected));
            var created = ok(runtime.plans().create(new Write(session, id(), null, null, null), preview));
            ok(runtime.acknowledge(runtime.session(), created.key(), Status.OK));
            story.plan = created.objects().getFirst();
            assertEquals(selected, story.read().ordered().stream().map(Step::spec).toList());
        } else story.create();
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
        return failSwap(write);
    }

    private OpKey failSwap(Write write) throws Exception {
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

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void inboxDistinguishesPlannedAndOrdinaryFailuresWithoutWritingFeedbackOrAcknowledging(boolean planned)
            throws Exception {
        var key = failSwap(planned);
        reopen();
        var item = swaps().getFirst();
        assertEquals(key, item.key());
        assertEquals(planned ? story.replace.id() : null, item.subject());
        assertTrue(PendingPanel.BusinessRoute.owns(item.key().action()));
        var target = ok(PendingPanel.BusinessRoute.resolve(session, item, plans));
        assertNull(await(RouteChecks.check(runtime, target)));
        assertEquals(planned ? page() : new Location(View.PAGE, session, demo.page().asset(), null, null,
                null, null, null, null, null, null, null), target);
        var found = ok(plans.pageWrites().pending(planned ? target : null, target.asset())).orElseThrow();
        assertEquals(item, found);
        assertEquals(Status.FAILED, receipt(key).status());
        assertEquals(List.of(item), swaps());
        verify(AWAITING_ACCEPTANCE, 1, 0);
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
        assertEquals(0, count("operation WHERE action='FEEDBACK' AND delivered=0"));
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
        var review = ok(review(key));
        assertTrue(review.historical());
        assertEquals(AWAITING_ACCEPTANCE, review.current().step().state());
        assertEquals(key, review.key());
        assertEquals(mark, review.mark());
        assertEquals(result, review.terminal());
        assertEquals(1, swaps().size(), "Review alone must not deliver the old failure");
        verify(AWAITING_ACCEPTANCE, 1, 2);
        ok(plans.pageWrites().confirmHistory(review));
        assertTrue(swaps().isEmpty());
        assertEquals(result, receipt(key));
        assertEquals(0, count("gen_plan_feedback WHERE basis_action='REPLACE_SLOTS'"));
        verify(AWAITING_ACCEPTANCE, 1, 2);

        // A new user confirmation starts a distinct command, and only it may create V2.
        reopen();
        var current = ok(plans.startPage(page()));
        assertEquals(AWAITING_ACCEPTANCE, current.step().state());
        var service = new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands());
        var draft = new PageDraftCoordinator(runtime.drafts(), new DraftId(randomUUID()));
        var fresh = service.freeze(draft, ok(service.loadHints(session, demo.page())), current.changes(),
                List.of(), null, "重新确认上格").value();
        assertNotEquals(mark.draft(), fresh.submitted().draft());
        var write = new Write(session, id(), null, fresh.submitted(), story.replace.id());
        ok(plans.pageWrites().record(current, write, fresh.swap()));
        var saved = ok(service.commit(session, draft, fresh, write.id(), write.step()));
        assertNotEquals(key, saved.key());
        ok(runtime.acknowledge(runtime.session(), saved.key(), Status.OK));
        assertEquals(result, receipt(key));
        verify(DONE, 2, 2);
        assertTrue(swaps().isEmpty());
    }

    private Result<Receipt> receipt(OpKey key) {
        return ok(runtime.commands().receipt(query(), key)).outcome();
    }

    private CompletionStage<Result<PlanPageWrites.FailureReview>> review(OpKey key) {
        return plans.pageWrites().reviewFailure(page(), key, mark, receipt(key));
    }

    @Test @Tag("independent") void onlyOtherStepAdvancedAndFailureStillNeedsFeedback() throws Exception {
        var key = failSwap(true);
        var old = story.read();
        var after = story.report(independent.getFirst(), Fact.STARTED);
        assertEquals(old.revision() + 1, after.revision());
        assertEquals(old.ordered().getLast(), after.ordered().getLast());
        assertEquals(RUNNING, after.ordered().getFirst().state());
        reopen();
        var review = ok(review(key));
        assertFalse(review.historical());
        assertEquals(BLOCKED, review.current().step().state());
        assertEquals(after.ordered().getFirst(), story.read().ordered().getFirst());
        assertEquals(1, count("gen_plan_feedback WHERE basis_action='REPLACE_SLOTS' AND basis_id='"
                + key.id().value() + "' AND expected_revision=" + after.revision()));
        assertNotEquals(Status.OK, await(plans.pageWrites().confirmHistory(review)).status());
        assertEquals(1, swaps().size());
        verify(BLOCKED, 1, 2);
        ok(runtime.acknowledge(runtime.session(), key, Status.FAILED));
        assertTrue(swaps().isEmpty());
        assertEquals(AWAITING_ACCEPTANCE, ok(plans.startPage(page())).step().state());
        verify(AWAITING_ACCEPTANCE, 1, 3);
    }

    @Tag("independent") @ParameterizedTest @ValueSource(booleans = {true, false})
    void rejectedFeedbackHasToBeVerifiedBeforeUsingTheNewRevision(boolean admitted) throws Exception {
        var key = failSwap(true);
        var entered = new CompletableFuture<Write>();
        var release = new CompletableFuture<Void>();
        var updates = runtime.plans();
        wire((UpdatePlanService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{UpdatePlanService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("feedback") && ((Feedback) args[1]).fact() == Fact.FAILED) {
                        var write = (Write) args[0];
                        entered.complete(write);
                        if (!admitted) return CompletableFuture.completedFuture(Results.fail(Code.PENDING));
                        return release.thenCompose(ignored -> updates.feedback(write, (Feedback) args[1]));
                    }
                    return method.invoke(updates, args);
                }));
        var reviewing = review(key);
        var originalFeedback = new OpKey(session.project(), Action.FEEDBACK, await(entered).id());
        var after = story.report(independent.getFirst(), Fact.STARTED);
        release.complete(null);
        var rejected = await(reviewing);
        assertEquals(admitted ? Status.FAILED : Status.UNKNOWN, receipt(originalFeedback).status());
        assertNotEquals(Status.OK, rejected.status());
        assertEquals(1, swaps().size());
        verify(AWAITING_ACCEPTANCE, 1, admitted ? 2 : 1);
        reopen();
        var failedRead = interruptReceipt(originalFeedback, "queryFailed");
        assertNotEquals(Status.OK, await(review(key)).status());
        assertEquals(1, swaps().size());
        assertEquals(1, count("gen_plan_feedback WHERE basis_action='REPLACE_SLOTS'"));
        verify(AWAITING_ACCEPTANCE, 1, admitted ? 2 : 1);
        failedRead.set(false);
        var recovered = ok(review(key));
        assertEquals(Status.FAILED, receipt(originalFeedback).status());
        assertEquals(Code.STATE_CONFLICT, receipt(originalFeedback).problem().code());
        assertFalse(recovered.historical());
        assertEquals(after.ordered().getFirst(), recovered.current().plan().ordered().getFirst());
        assertEquals(2, count("gen_plan_feedback WHERE basis_action='REPLACE_SLOTS'"));
        assertEquals(1, count("operation WHERE action='FEEDBACK' AND status='FAILED'"));
        verify(BLOCKED, 1, 3);
        ok(runtime.acknowledge(runtime.session(), key, Status.FAILED));
        assertTrue(swaps().isEmpty());
    }

    @Test @Tag("independent") void ambiguousRevisionGapKeepsTheFailedWriteUndelivered() throws Exception {
        var key = failSwap(true);
        var before = story.read();
        story.report(independent.getFirst(), Fact.STARTED);
        var after = story.report(independent.getLast(), Fact.STARTED);
        assertEquals(before.revision() + 2, after.revision());
        assertEquals(before.ordered().getLast(), after.ordered().getLast());
        reopen();
        assertNotEquals(Status.OK, await(review(key)).status());
        assertEquals(1, swaps().size());
        assertEquals(after, story.read());
        verify(AWAITING_ACCEPTANCE, 1, 2);
    }

    @Test @Tag("independent") void journalProvesTwoUnrelatedTransitionsStillNeedOneOriginalFailure() throws Exception {
        var key = failSwap(true);
        long origin = story.read().revision();
        story.report(independent.getFirst(), Fact.STARTED);
        var current = story.report(independent.getLast(), Fact.STARTED);
        reopen();
        var core = runtime.plans();
        var id = story.replace.id();
        long observed = current.revision();
        assertEquals(origin + 2, observed);
        assertEquals(origin, ok(core.replacementProgress(query(), story.plan, id, observed, demo.page(), mark, key, origin)));
        assertNotEquals(Status.OK, await(core.replacementProgress(query(), story.plan, id, observed - 1, demo.page(),
                mark, key, origin)).status());
        assertNotEquals(Status.OK, await(core.replacementProgress(query(), story.plan, id, observed, demo.page(),
                new DraftMark(mark.draft(), mark.sequence() + 1), key, origin)).status());
        assertNotEquals(Status.OK, await(core.replacementProgress(query(), story.plan, independent.getFirst().id(),
                observed, demo.page(), mark, key, origin)).status());
        assertNotEquals(Status.OK, await(core.replacementProgress(query(), story.plan, id, observed, demo.page(),
                mark, key, origin - 1)).status(), "Page was not ready at the forged revision");
        assertNotEquals(Status.OK, await(core.replacementProgress(query(), story.plan, id, observed, newFrame,
                mark, key, origin)).status());
        assertEquals(current, story.read());
        plans.pageWrites().useHistory(core::replacementProgress);
        assertNotEquals(Status.OK, await(plans.pageWrites().reviewHistory(demo.page().asset())).status());
        verify(AWAITING_ACCEPTANCE, 1, 2);
        assertFalse(ok(review(key)).historical());
        assertFalse(ok(review(key)).historical());
        verify(BLOCKED, 1, 3);
        assertEquals(1, count("gen_plan_feedback WHERE basis_action='REPLACE_SLOTS'"));
        assertEquals(key, swaps().getFirst().key());
        ok(runtime.acknowledge(runtime.session(), key, Status.FAILED));
        assertTrue(swaps().isEmpty());
    }

    @Test @Tag("independent") void journalSeparatesResumedPageFromChangesToOtherSteps() throws Exception {
        var key = failSwap(true);
        story.report(independent.getFirst(), Fact.STARTED);
        story.report(story.replace, Fact.FAILED);
        var resumed = story.report(story.replace, Fact.READY_TO_ACCEPT);
        var current = story.report(independent.getLast(), Fact.STARTED);
        reopen();
        plans.pageWrites().useHistory(runtime.plans()::replacementProgress);
        var review = ok(review(key));
        assertTrue(review.historical());
        assertEquals(resumed.ordered().getLast(), review.current().step());
        assertEquals(current, story.read());
        assertEquals(key, swaps().getFirst().key());
        verify(AWAITING_ACCEPTANCE, 1, 4);
        ok(plans.pageWrites().confirmHistory(review));
        assertTrue(swaps().isEmpty());
        assertEquals(current, story.read());
        verify(AWAITING_ACCEPTANCE, 1, 4);
    }

    @Test void failedJournalReadCannotDowngradeToSnapshotOrAcknowledge() throws Exception {
        var key = failSwap(true);
        plans.pageWrites().useHistory((q, plan, step, revision, base, origin, op, at) ->
                CompletableFuture.completedFuture(Results.fail(Code.PERSISTENCE_ERROR)));
        assertNotEquals(Status.OK, await(review(key)).status());
        assertEquals(key, swaps().getFirst().key());
        verify(AWAITING_ACCEPTANCE, 1, 0);
    }

    @Test void aSecondBlockAfterResumeNeedsExplicitReviewOfTheOriginalFailure() throws Exception {
        var key = failSwap(true);
        plans.pageWrites().useHistory(runtime.plans()::replacementProgress);
        assertFalse(ok(review(key)).historical());
        story.report(story.replace, Fact.READY_TO_ACCEPT);
        var later = story.report(story.replace, Fact.FAILED);
        reopen();
        plans.pageWrites().useHistory(runtime.plans()::replacementProgress);
        var review = ok(review(key));
        assertTrue(review.historical());
        assertEquals(later, review.current().plan());
        assertEquals(key, swaps().getFirst().key());
        verify(BLOCKED, 1, 3);
        ok(plans.pageWrites().confirmHistory(review));
        assertTrue(swaps().isEmpty());
        assertEquals(later, story.read());
        verify(BLOCKED, 1, 3);
    }

    @Test void changedPredecessorWhileConfirmingCannotBindTheSwapOrUseNewCurrent() throws Exception {
        var displayed = ok(plans.read(page()));
        assertEquals(newFrame, displayed.changes().getFirst().replacement());
        var hand = home.resolve("另一版手稿.png");
        assertTrue(javax.imageio.ImageIO.write(DemoProject.draw(3), "png", hand.toFile()));
        var image = ok(runtime.resources().prepare(session, hand));
        var frame = ok(runtime.queries().detail(query(), newFrame));
        var later = ok(runtime.commands().save(new Write(session, id(), null,
                new DraftMark(new DraftId(randomUUID()), 1), null), new AssetEdit(Kind.FRAME, newFrame,
                frame.linkRevision(), frame.name(), new ImageContent(image.image().id()), frame.effective(),
                image.preparation(), null, "计划外另存")));
        ok(runtime.acknowledge(runtime.session(), later.key(), Status.OK));
        assertEquals(3, later.versions().getFirst().versionNumber());
        var write = new Write(session, id(), null, mark, story.replace.id());
        assertEquals(Status.FAILED, await(plans.pageWrites().record(displayed, write, swap)).status());
        assertEquals(0, count("gen_plan_replacement"));
        assertEquals(newFrame, story.read().ordered().getFirst().result());
        assertEquals(newFrame, ok(plans.read(page())).changes().getFirst().replacement());
        assertEquals(Code.STATE_CONFLICT, await(runtime.plans().handoff(query(), story.plan, story.replace.id(),
                null, Work.REPLACE, null, null)).problem().code());
        assertEquals(Status.FAILED, await(plans.startPage(page())).status());
        verify(BLOCKED, 0, 0);
    }

    @Test void cancelledPageRestartsFromVerifiedStartBeforeBecomingReadyAgain() {
        story.report(story.replace, Fact.CANCELLED);
        verify(BLOCKED, 0, 1);
        reopen();
        var started = ok(plans.startPage(page()));
        assertEquals(RUNNING, started.step().state());
        assertEquals(started, ok(plans.startPage(page())));
        var ready = ok(plans.pageReady(started));
        assertEquals(AWAITING_ACCEPTANCE, ready.step().state());
        assertEquals(ready, ok(plans.pageReady(ready)));
        verify(AWAITING_ACCEPTANCE, 0, 3);
    }

    @Test void repeatedConfirmationCommitsOneVersionAndReopensByOriginalKey() {
        var write = planned(null);
        var first = runtime.commands().replaceSlots(write, swap);
        var second = runtime.commands().replaceSlots(write, swap);
        // The two preparations race. Either caller may observe the same key while its owner is still writing.
        var replies = List.of(await(first), await(second));
        var result = replies.stream().filter(reply -> reply.status() == Status.OK).findFirst().orElseThrow().value();
        for (var reply : replies) {
            if (reply.status() == Status.OK) assertEquals(result, reply.value());
            else {
                assertEquals(Status.UNKNOWN, reply.status());
                assertEquals(Code.PENDING, reply.problem().code());
            }
        }
        assertEquals(result, ok(runtime.commands().replaceSlots(write, swap)));
        verify(DONE, 1, 0);
        reopen();
        var original = swaps().getFirst();
        assertEquals(result.key(), original.key());
        assertEquals(mark, original.submitted());
        assertEquals(result, receipt(original.key()).value());
        ok(runtime.acknowledge(runtime.session(), original.key(), Status.OK));
        assertTrue(swaps().isEmpty());
        verify(DONE, 1, 0);
    }

    @Test void alreadyReportedFailureBecomesHistoryWhenTheStepResumesBeforeDelivery() throws Exception {
        var key = failSwap(true);
        assertEquals(BLOCKED, ok(report(key)).step().state());
        var resumed = story.report(story.replace, Fact.READY_TO_ACCEPT);
        reopen();
        var history = ok(review(key));
        assertTrue(history.historical());
        assertEquals(resumed, history.current().plan());
        assertEquals(1, swaps().size());
        ok(plans.pageWrites().confirmHistory(history));
        assertTrue(swaps().isEmpty());
        assertEquals(resumed, story.read());
        assertEquals(1, count("gen_plan_feedback WHERE basis_action='REPLACE_SLOTS'"));
        verify(AWAITING_ACCEPTANCE, 1, 2);
    }

    @Test void missingLegacyOriginCannotBeInferredFromAnExactPageAndDraft() throws Exception {
        // A pre-V5 planned replacement has Write.step in Core, but no B-side origin.
        var untracked = new Write(session, id(), null, mark, story.replace.id());
        var key = failSwap(untracked);
        assertEquals(0, count("gen_plan_replacement"));
        assertEquals(1, count("operation WHERE action='REPLACE_SLOTS' AND step_id='" + story.replace.id() + "'"));
        reopen();
        var item = swaps().getFirst();
        assertEquals(story.replace.id(), item.subject());
        assertEquals(Status.FAILED, await(PendingPanel.BusinessRoute.resolve(session, item, plans)).status());
        assertNotEquals(Status.OK, await(plans.pageWrites().pending(null, item.asset())).status());
        assertNotEquals(Status.OK, await(review(key)).status());
        assertEquals(List.of(key), swaps().stream().map(PendingOperation::key).toList());
        verify(AWAITING_ACCEPTANCE, 1, 0);
    }

    @Test void historicalReviewRequiresEveryOriginalIdentityAndTheExactTerminalResult() throws Exception {
        var key = failSwap(true);
        story.report(story.replace, Fact.FAILED);
        story.report(story.replace, Fact.READY_TO_ACCEPT);
        reopen();
        var writes = plans.pageWrites();
        var failure = receipt(key);
        var wrongKey = new OpKey(session.project(), Action.REPLACE_SLOTS, id());
        assertNotEquals(Status.OK, await(writes.reviewFailure(page(), wrongKey, mark, failure)).status());
        for (var wrong : List.of(new DraftMark(new DraftId(randomUUID()), mark.sequence()),
                new DraftMark(mark.draft(), mark.sequence() + 1))) {
            assertNotEquals(Status.OK, await(writes.reviewFailure(page(), key, wrong, failure)).status());
        }
        var differentVersion = new Ref(demo.page().asset(), new VersionId(randomUUID()));
        for (var wrong : List.of(page(differentVersion, story.plan, story.replace.id()),
                page(demo.page(), randomUUID(), story.replace.id()), page(demo.page(), story.plan, randomUUID()))) {
            assertNotEquals(Status.OK, await(writes.reviewFailure(wrong, key, mark, failure)).status());
        }
        assertNotEquals(Status.OK, await(writes.reviewFailure(page(), key, mark,
                Results.fail(failure.problem().code()))).status());
        assertEquals(1, swaps().size());
        verify(AWAITING_ACCEPTANCE, 1, 2);
    }

    private AtomicBoolean interruptReceipt(OpKey key, String fault) {
        var unavailable = new AtomicBoolean(true);
        var commands = (AssetCommandService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{AssetCommandService.class}, (proxy, method, args) -> {
                    if (unavailable.get() && method.getName().equals("receipt") && key.equals(args[1])) {
                        return switch (fault) {
                            case "unknown" -> CompletableFuture.completedFuture(
                                    Results.ok(new Lookup(key, Results.fail(Code.PENDING))));
                            case "queryFailed" -> CompletableFuture.completedFuture(Results.fail(Code.PERSISTENCE_ERROR));
                            default -> CompletableFuture.failedFuture(new IllegalStateException("lookup unavailable"));
                        };
                    }
                    return method.invoke(runtime.commands(), args);
                });
        plans = new PlanWorkflow(session, runtime.plans(), runtime.queries(), commands, runtime,
                new GenerationRepository(), tx);
        return unavailable;
    }

    @ParameterizedTest @ValueSource(strings = {"unknown", "queryFailed", "exception"})
    void inconclusiveOriginalReceiptPreventsReviewAndConfirmation(String fault) throws Exception {
        var key = failSwap(true);
        story.report(story.replace, Fact.FAILED);
        story.report(story.replace, Fact.READY_TO_ACCEPT);
        var unavailable = interruptReceipt(key, fault);
        assertNotEquals(Status.OK, await(review(key)).status());
        unavailable.set(false);
        var reviewed = ok(review(key));
        assertTrue(reviewed.historical());
        unavailable.set(true);
        assertNotEquals(Status.OK, await(plans.pageWrites().confirmHistory(reviewed)).status());
        assertEquals(List.of(key), swaps().stream().map(PendingOperation::key).toList());
        verify(AWAITING_ACCEPTANCE, 1, 2);
        unavailable.set(false);
        ok(plans.pageWrites().confirmHistory(reviewed));
        assertTrue(swaps().isEmpty());
        verify(AWAITING_ACCEPTANCE, 1, 2);
    }

    @Test void twoReviewersOfTheSameWriteCannotDuplicateFailureFeedback() throws Exception {
        var key = failSwap(true);
        var terminal = receipt(key);
        // Both workspaces enter recovery while the first pending read is delayed.
        var gate = new CompletableFuture<Void>();
        var projects = (ProjectService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ProjectService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("pending")) {
                        return runtime.pending(runtime.session()).thenCombine(gate, (items, ignored) -> items);
                    }
                    return method.invoke(runtime, args);
                });
        var first = new PlanWorkflow(session, runtime.plans(), runtime.queries(), runtime.commands(),
                projects, new GenerationRepository(), tx);
        var second = new PlanWorkflow(session, runtime.plans(), runtime.queries(), runtime.commands(),
                projects, new GenerationRepository(), tx);
        var one = first.pageWrites().reviewFailure(page(), key, mark, terminal);
        var two = second.pageWrites().reviewFailure(page(), key, mark, terminal);
        assertFalse(one.toCompletableFuture().isDone());
        gate.complete(null);
        var results = List.of(await(one), await(two));
        assertTrue(results.stream().anyMatch(r -> r.status() == Status.OK));
        for (var reply : results) {
            if (reply.status() == Status.OK) {
                assertFalse(reply.value().historical());
                assertEquals(BLOCKED, reply.value().current().step().state());
            }
        }
        assertEquals(1, count("gen_plan_feedback WHERE basis_action='REPLACE_SLOTS'"));
        assertEquals(1, swaps().size());
        verify(BLOCKED, 1, 1);
        ok(runtime.acknowledge(runtime.session(), key, Status.FAILED));
        assertTrue(swaps().isEmpty());
    }

    @Test void lateReviewerMustRecheckTheOtherTabsCommittedFeedback() throws Exception {
        var key = failSwap(true);
        var entered = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var updates = runtime.plans();
        var delayed = (UpdatePlanService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{UpdatePlanService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("get")) {
                        entered.complete(null);
                        return release.thenCompose(ignored -> updates.get((Query) args[0], (UUID) args[1]));
                    }
                    return method.invoke(updates, args);
                });
        var second = new PlanWorkflow(session, delayed, runtime.queries(), runtime.commands(),
                runtime, new GenerationRepository(), tx);
        var late = second.pageWrites().reviewFailure(page(), key, mark, receipt(key));
        await(entered);
        assertFalse(ok(review(key)).historical());
        release.complete(null);
        var reply = await(late);
        if (reply.status() == Status.OK) {
            assertFalse(reply.value().historical(), "Another tab reported this exact failure");
            assertEquals(BLOCKED, reply.value().current().step().state());
        }
        assertEquals(1, count("gen_plan_feedback WHERE basis_action='REPLACE_SLOTS'"));
        assertEquals(1, swaps().size());
        verify(BLOCKED, 1, 1);
    }

    @Test void completedStepStillRoutesItsEarlierFailedWriteForDeliveryOnly() throws Exception {
        var failed = failSwap(true);
        var rejected = receipt(failed);
        // An ordinary editor must not issue failure feedback for a still-active plan.
        assertNotEquals(Status.OK, await(plans.pageWrites().reviewHistory(demo.page().asset())).status());
        verify(AWAITING_ACCEPTANCE, 1, 0);
        // A separate client completes the same Core step using its own confirmed draft and key.
        var otherMark = new DraftMark(new DraftId(randomUUID()), 1);
        var other = new Write(session, id(), null, otherMark, story.replace.id());
        var saved = ok(runtime.commands().replaceSlots(other, swap));
        assertNotEquals(mark.draft(), otherMark.draft());
        assertNotEquals(failed, saved.key());
        var completed = story.read();
        verify(DONE, 2, 0);
        reopen();
        assertEquals(2, swaps().size());
        assertEquals(Status.FAILED, await(runtime.plans().handoff(query(), story.plan, story.replace.id(),
                completed.revision(), Work.REPLACE, null, null)).status());
        var writes = plans.pageWrites();
        var target = ok(PendingPanel.BusinessRoute.resolve(session,
                swaps().stream().filter(op -> op.key().equals(failed)).findFirst().orElseThrow(), plans));
        assertNull(target.plan());
        assertNull(target.exact());
        assertEquals(demo.page().asset(), target.asset());
        assertNull(await(RouteChecks.check(runtime, target)));
        var review = ok(writes.reviewHistory(demo.page().asset()));
        assertEquals(failed, review.key());
        assertEquals(mark, review.mark());
        assertEquals(rejected, review.terminal());
        var entry = review.current().entry();
        assertEquals(View.PAGE, entry.view());
        assertEquals(session, entry.session());
        assertEquals(demo.page(), entry.exact());
        assertEquals(story.plan, entry.plan());
        assertEquals(story.replace.id(), entry.step());
        assertTrue(review.historical());
        assertEquals(DONE, review.current().step().state());
        assertEquals(2, swaps().size());
        ok(writes.confirmHistory(review));
        assertEquals(List.of(saved.key()), swaps().stream().map(PendingOperation::key).toList());
        assertEquals(completed, story.read());
        assertEquals(rejected, receipt(failed));
        assertEquals(saved, receipt(saved.key()).value());
        assertNotEquals(Status.OK, await(writes.reviewHistory(demo.page().asset())).status());
        ok(runtime.acknowledge(runtime.session(), saved.key(), Status.OK));
        verify(DONE, 2, 0);
    }

    @Test void committedHistoricalAckCanBeVerifiedAfterItsReplyWasLost() throws Exception {
        var key = failSwap(true);
        story.report(story.replace, Fact.FAILED);
        var resumed = story.report(story.replace, Fact.READY_TO_ACCEPT);
        var otherTab = ok(review(key));
        var lose = new AtomicBoolean(true);
        var projects = (ProjectService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ProjectService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("acknowledge") && key.equals(args[1])
                            && lose.compareAndSet(true, false)) {
                        return runtime.acknowledge(runtime.session(), key, (Status) args[2])
                                .thenApply(ignored -> Results.fail(Code.PERSISTENCE_ERROR));
                    }
                    return method.invoke(runtime, args);
                });
        plans = new PlanWorkflow(session, runtime.plans(), runtime.queries(), runtime.commands(), projects,
                new GenerationRepository(), tx);
        var first = ok(review(key));
        assertTrue(first.historical());
        var attempt = await(plans.pageWrites().confirmHistory(first));
        assertFalse(lose.get());
        assertTrue(swaps().isEmpty(), "Core committed the ACK before its reply was lost");
        assertNotEquals(Status.OK, attempt.status());
        ok(plans.pageWrites().confirmHistory(first));
        ok(plans.pageWrites().confirmHistory(otherTab));
        assertEquals(resumed, story.read());
        assertEquals(first.terminal(), receipt(key));
        verify(AWAITING_ACCEPTANCE, 1, 2);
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
        var target = ok(PendingPanel.BusinessRoute.resolve(session, original(saved.key()), plans));
        assertNull(target.plan());
        assertNull(target.exact());
        assertEquals(demo.page().asset(), target.asset());
        assertNull(await(RouteChecks.check(runtime, target)));
        assertEquals(saved.key(), ok(plans.pageWrites().pending(null, demo.page().asset())).orElseThrow().key());
        assertEquals(saved, ok(runtime.commands().receipt(query(), saved.key())).outcome().value());
        ok(runtime.acknowledge(runtime.session(), saved.key(), Status.OK));
        assertTrue(swaps().isEmpty());
        verify(DONE, 2, 0);
    }
}

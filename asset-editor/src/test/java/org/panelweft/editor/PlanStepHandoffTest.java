package org.panelweft.editor;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.panelweft.api.Action;
import org.panelweft.api.Change;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.Fact;
import org.panelweft.api.Kind;
import org.panelweft.api.OpKey;
import org.panelweft.api.Ref;
import org.panelweft.api.Requirement;
import org.panelweft.api.Result;
import org.panelweft.api.StepState;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.editor.model.PlanMode;
import org.panelweft.editor.model.PlanContextModel;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.PlanStepHandoff;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.PlanFlowDouble;
import org.panelweft.editor.support.PlanSaveDouble;
import org.panelweft.editor.support.ProjectFlowDouble;
import org.panelweft.editor.support.QueuedUiScheduler;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;

/** A-DD-T42 / A-DD-T43: manual plan-step handoff state machine and recovery. */
@Timeout(10)
class PlanStepHandoffTest {
    private record Wiring(InMemoryContractFixture fixture, org.panelweft.api.Session session,
                          PlanFlowDouble plan, PlanSaveDouble saves, ProjectFlowDouble projects,
                          ManualUiScheduler ui, Ref base, PlanFlowDouble.Seed seed,
                          SettingsEditorController controller, PlanStepHandoff handoff) { }

    private Wiring open(boolean withPlan) {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var plan = new PlanFlowDouble();
        var saves = new PlanSaveDouble(fixture.commands(), plan);
        var projects = new ProjectFlowDouble();
        var ui = new ManualUiScheduler();
        Ref base = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "小安", "圆形");
        PlanFlowDouble.Seed seed = withPlan ? plan.seedManual(base) : null;
        var controller = SettingsEditorController.open(session, base.asset(), base, fixture.queries(),
                fixture.drafts(), saves, projects, ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        var handoff = new PlanStepHandoff(session, plan, projects, saves, ui, () -> true, null);
        Location target = seed == null
                ? new Location(View.EDIT, session, base.asset(), base, null, null, null, null, null, null, null, null)
                : new Location(View.EDIT, session, base.asset(), base, null, null, null, null, null, null,
                seed.plan(), seed.step());
        handoff.load(target).toCompletableFuture().join();
        controller.saves().attachPlanStep(handoff);
        return new Wiring(fixture, session, plan, saves, projects, ui, base, seed, controller, handoff);
    }

    private static <T> Result<T> join(java.util.concurrent.CompletionStage<Result<T>> stage) {
        return stage.toCompletableFuture().join();
    }

    @Test
    void openOnlyLocatesAndExplicitStartActivatesWithStepOnWrite() {
        var w = open(true);
        assertEquals(PlanMode.LOCATED, w.handoff().mode());
        assertTrue(w.plan().feedbacks.isEmpty(), "打开只定位，不发 STARTED");
        w.controller().onDescriptionChanged("方形");
        assertEquals(Status.FAILED, join(w.controller().save()).status());
        assertEquals(Code.STATE_CONFLICT, join(w.controller().save()).problem().code());
        assertEquals(0, w.saves().saveCalls, "未开始步骤零保存调用");

        var started = join(w.handoff().start());
        assertEquals(Status.OK, started.status(), String.valueOf(started.problem()));
        assertEquals(PlanMode.ACTIVE, w.handoff().mode());
        assertEquals(1, w.plan().feedbacks.size());
        assertEquals(Fact.STARTED, w.plan().feedbacks.getFirst().fact());
        assertEquals(w.seed().step(), w.plan().writes.getFirst().step(), "反馈 Write.step 指向同一步骤");
        assertEquals(w.seed().step(), w.handoff().activeStepId());

        var saved = join(w.controller().save());
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertEquals(w.seed().step(), w.saves().saveWrites.getLast().step(), "有效保存携带 Write.step");
        assertEquals(StepState.DONE, w.plan().step(w.seed()).state(), "Core 同事务推进 DONE");
        assertEquals(PlanMode.BLOCKED, w.handoff().mode(), "成功提交后本步保存入口关闭");
        assertEquals("步骤已完成", w.handoff().blockReason());
        assertEquals(1, w.plan().feedbacks.size(), "不发送 SAVED 反馈");
    }

    @Test
    void blockedLocationKeepsViewingAndBlocksSaveWithoutWriting() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var plan = new PlanFlowDouble();
        var saves = new PlanSaveDouble(fixture.commands(), plan);
        var projects = new ProjectFlowDouble();
        var ui = new ManualUiScheduler();
        Ref base = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "小安", "圆形");
        var seed = plan.seedManual(base);
        plan.changeStepBase(seed, new Ref(base.asset(), new org.panelweft.api.VersionId(UUID.randomUUID())));
        var controller = SettingsEditorController.open(session, base.asset(), base, fixture.queries(),
                fixture.drafts(), saves, projects, ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        var handoff = new PlanStepHandoff(session, plan, projects, saves, ui, () -> true, null);
        handoff.load(new Location(View.EDIT, session, base.asset(), base, null, null, null, null, null, null,
                seed.plan(), seed.step())).toCompletableFuture().join();
        controller.saves().attachPlanStep(handoff);
        assertEquals(PlanMode.BLOCKED, handoff.mode(), "目标不符直接阻断");
        assertTrue(handoff.blockReason().contains("目标"));
        controller.onDescriptionChanged("方形");
        var blocked = join(controller.save());
        assertEquals(Status.FAILED, blocked.status());
        assertEquals(Code.STATE_CONFLICT, blocked.problem().code());
        assertEquals(0, saves.saveCalls);
        assertTrue(plan.feedbacks.isEmpty(), "阻断分支零反馈");
        assertEquals("方形", controller.state().description(), "保留本地输入");

        // Missing step identity with a plan present is blocked too.
        var partial = new PlanStepHandoff(session, plan, projects, saves, ui, () -> true, null);
        partial.load(new Location(View.EDIT, session, base.asset(), base, null, null, null, null, null, null,
                seed.plan(), null)).toCompletableFuture().join();
        assertEquals(PlanMode.BLOCKED, partial.mode());
        assertFalse(partial.canSave());
    }

    @Test
    void failedOrReadFailureStartBlocksWithoutAnySave() {
        var w = open(true);
        w.controller().onDescriptionChanged("方形");
        w.plan().failNextGet(Code.PERSISTENCE_ERROR);
        var failed = join(w.handoff().start());
        assertEquals(Status.FAILED, failed.status());
        assertEquals(PlanMode.BLOCKED, w.handoff().mode());
        assertTrue(w.plan().feedbacks.isEmpty(), "读取失败不发 STARTED");
        assertEquals(Status.FAILED, join(w.controller().save()).status());
        assertEquals(0, w.saves().saveCalls);

        var w2 = open(true);
        w2.plan().nextFeedback(EditorResults.failed(Code.STATE_CONFLICT, "步骤不可开始"));
        var rejected = join(w2.handoff().start());
        assertEquals(Status.FAILED, rejected.status());
        assertEquals(PlanMode.BLOCKED, w2.handoff().mode());
        assertEquals(1, w2.plan().feedbacks.size());
        assertEquals(0, w2.saves().saveCalls);
    }

    @Test
    void startedUnknownOnlyVerifiesOriginalFeedbackKeyThenActivates() {
        var w = open(true);
        w.plan().loseNextFeedbackReply(Fact.STARTED);
        var started = join(w.handoff().start());
        assertEquals(Status.UNKNOWN, started.status());
        assertEquals(PlanMode.FEEDBACK_UNKNOWN, w.handoff().mode());
        OpKey feedbackKey = w.handoff().activeFeedbackKey();
        assertNotNull(feedbackKey);
        w.controller().onDescriptionChanged("方形");
        var blocked = join(w.controller().save());
        assertEquals(Status.UNKNOWN, blocked.status(), "反馈未决期间保存阻断为待核对");
        assertEquals(0, w.saves().saveCalls);

        var verified = join(w.handoff().verifyFeedbackUnknown());
        assertEquals(Status.OK, verified.status(), String.valueOf(verified.problem()));
        assertEquals(PlanMode.ACTIVE, w.handoff().mode());
        assertEquals(1, w.plan().feedbacks.size(), "未知只查原键，不重发 STARTED");
        assertTrue(w.projects().acknowledgements.stream().anyMatch(a -> a.key().equals(feedbackKey)
                && a.seen() == Status.OK));
        assertEquals(Status.OK, join(w.controller().save()).status());
        assertEquals(w.seed().step(), w.saves().saveWrites.getLast().step());
    }

    @Test
    void explicitExitAllowsIndependentSaveWithoutStepAndClearsOldAuthorization() {
        var w = open(true);
        join(w.handoff().start());
        w.controller().onDescriptionChanged("方形");
        assertEquals(Status.OK, w.handoff().exitPlanContext(false).status());
        assertEquals(PlanMode.EXITED, w.handoff().mode());
        assertNull(w.handoff().activeStepId());
        assertTrue(w.handoff().canSave());
        var saved = join(w.controller().save());
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertNull(w.saves().saveWrites.getLast().step(), "显式退出后独立保存不带步骤");
        assertEquals(StepState.RUNNING, w.plan().step(w.seed()).state(), "退出不推进原计划");

        var w2 = open(true);
        w2.plan().loseNextFeedbackReply(Fact.STARTED);
        assertEquals(Status.UNKNOWN, join(w2.handoff().start()).status());
        assertEquals(PlanMode.FEEDBACK_UNKNOWN, w2.handoff().mode());
        assertEquals(Status.FAILED, w2.handoff().exitPlanContext(false).status(),
                "反馈未决时拒绝退出");
        assertEquals(PlanMode.FEEDBACK_UNKNOWN, w2.handoff().mode());
    }

    @Test
    void planRevisionChangeInvalidatesConfirmAndRebaseWithZeroNewWrites() {
        // Duplicate-name CHECK: confirming after the plan revision changed is rejected.
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var plan = new PlanFlowDouble();
        var saves = new PlanSaveDouble(fixture.commands(), plan);
        var projects = new ProjectFlowDouble();
        var ui = new ManualUiScheduler();
        Ref base = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "小安", "圆形");
        EditorTestKit.createText(fixture, session, Kind.CHARACTER, "阿澈", "方形");
        var seed = plan.seedManual(base);
        var controller = SettingsEditorController.open(session, base.asset(), base, fixture.queries(),
                fixture.drafts(), saves, projects, ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        var handoff = new PlanStepHandoff(session, plan, projects, saves, ui, () -> true, null);
        handoff.load(new Location(View.EDIT, session, base.asset(), base, null, null, null, null, null, null,
                seed.plan(), seed.step())).toCompletableFuture().join();
        controller.saves().attachPlanStep(handoff);
        join(handoff.start());
        controller.onNameChanged("阿澈");
        var check = join(controller.save());
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.DUPLICATE_NAME, check.problem().code());
        assertEquals(seed.step(), saves.saveWrites.getLast().step());
        int calls = saves.saveCalls;
        plan.revisePlan(seed);
        var stale = join(controller.confirmDuplicate());
        assertEquals(Status.FAILED, stale.status());
        assertEquals(Code.STATE_CONFLICT, stale.problem().code());
        assertEquals(calls, saves.saveCalls, "修订过期后确认零新写入");
        assertEquals(PlanMode.BLOCKED, handoff.mode());
        assertEquals("阿澈", controller.state().name(), "保留本地输入");

        // Version conflict rebase against the plan target is rejected as well.
        var fixture2 = new InMemoryContractFixture();
        var session2 = fixture2.reset();
        var plan2 = new PlanFlowDouble();
        var saves2 = new PlanSaveDouble(fixture2.commands(), plan2);
        var projects2 = new ProjectFlowDouble();
        Ref base2 = EditorTestKit.createText(fixture2, session2, Kind.CHARACTER, "小安", "圆形");
        var seed2 = plan2.seedManual(base2);
        var controller2 = SettingsEditorController.open(session2, base2.asset(), base2, fixture2.queries(),
                fixture2.drafts(), saves2, projects2, ui, () -> true, null);
        controller2.loading().toCompletableFuture().join();
        var handoff2 = new PlanStepHandoff(session2, plan2, projects2, saves2, ui, () -> true, null);
        handoff2.load(new Location(View.EDIT, session2, base2.asset(), base2, null, null, null, null, null, null,
                seed2.plan(), seed2.step())).toCompletableFuture().join();
        controller2.saves().attachPlanStep(handoff2);
        join(handoff2.start());
        controller2.onDescriptionChanged("方形");
        Ref v2 = EditorTestKit.reviseText(fixture2, session2, base2, Kind.CHARACTER, "小安", "圆形二", 0);
        var conflict = join(controller2.save());
        assertEquals(Status.CHECK, conflict.status());
        assertEquals(Code.VERSION_CONFLICT, conflict.problem().code());
        Change change = conflict.problem().differences().getFirst();
        assertEquals(v2, change.current());
        assertEquals(Status.OK, controller2.loadRebasePreview().toCompletableFuture().join().status());
        int calls2 = saves2.saveCalls;
        var rebased = join(controller2.rebaseAndSave());
        assertEquals(Status.FAILED, rebased.status());
        assertEquals(Code.STATE_CONFLICT, rebased.problem().code());
        assertEquals(calls2, saves2.saveCalls, "计划目标版本变化后重定基准零写入");

        // Explicit exit drops the plan context and lets the user rebase independently without a step.
        assertEquals(Status.OK, handoff2.exitPlanContext(false).status());
        assertEquals(Status.OK, controller2.loadRebasePreview().toCompletableFuture().join().status());
        var independent = join(controller2.rebaseAndSave());
        assertEquals(Status.OK, independent.status(), String.valueOf(independent.problem()));
        assertNull(saves2.saveWrites.getLast().step());
    }

    @Test
    void saveFailureReportsFailedThenReadyToAcceptAndOnlyOriginalManuscriptCanResave() {
        var w = open(true);
        join(w.handoff().start());
        w.controller().onDescriptionChanged("方形");
        w.saves().failNextSave(Code.PERSISTENCE_ERROR);
        var failed = join(w.controller().save());
        assertEquals(Status.FAILED, failed.status());
        assertEquals(List.of(Fact.STARTED, Fact.FAILED, Fact.READY_TO_ACCEPT),
                w.plan().feedbacks.stream().map(f -> f.fact()).toList());
        assertEquals(PlanMode.ACTIVE, w.handoff().mode(), "反馈成功且查回待采纳后回到受限 ACTIVE");
        assertNotNull(w.handoff().retrySource());
        assertEquals(StepState.AWAITING_ACCEPTANCE, w.plan().step(w.seed()).state());
        assertEquals("方形", w.controller().state().description(), "失败保留原稿");

        // The same protected manuscript may be re-saved with a new key and the same step UUID.
        OpKey firstKey = new OpKey(w.session().project(), org.panelweft.api.Action.SAVE_ASSET,
                w.saves().saveWrites.getLast().id());
        var resaved = join(w.controller().save());
        assertEquals(Status.OK, resaved.status(), String.valueOf(resaved.problem()));
        assertNotEquals(firstKey, resaved.value().key(), "重存使用新操作号");
        assertEquals(w.seed().step(), w.saves().saveWrites.getLast().step());
        assertEquals(StepState.DONE, w.plan().step(w.seed()).state());
    }

    @Test
    void restrictedResaveRejectsChangedManuscriptThenExplicitExitAllowsIndependentSave() {
        var w = open(true);
        join(w.handoff().start());
        w.controller().onDescriptionChanged("方形");
        w.saves().failNextSave(Code.PERSISTENCE_ERROR);
        join(w.controller().save());
        assertEquals(PlanMode.ACTIVE, w.handoff().mode());
        int calls = w.saves().saveCalls;

        w.controller().onDescriptionChanged("三角形");
        var blocked = join(w.controller().save());
        assertEquals(Status.FAILED, blocked.status());
        assertEquals(Code.STATE_CONFLICT, blocked.problem().code());
        assertEquals(calls, w.saves().saveCalls, "改稿后不能沿用受限重存授权");
        assertEquals(PlanMode.BLOCKED, w.handoff().mode());

        assertEquals(Status.OK, w.handoff().exitPlanContext(false).status());
        var independent = join(w.controller().save());
        assertEquals(Status.OK, independent.status(), String.valueOf(independent.problem()));
        assertNull(w.saves().saveWrites.getLast().step());
        assertEquals("三角形", w.controller().state().description());
    }

    @Test
    void saveFailureWithChangedManuscriptBlocksBeforeReadyToAccept() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var plan = new PlanFlowDouble();
        var saves = new PlanSaveDouble(fixture.commands(), plan);
        var projects = new ProjectFlowDouble();
        var ui = new QueuedUiScheduler();
        Ref base = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "小安", "圆形");
        var seed = plan.seedManual(base);
        var controller = SettingsEditorController.open(session, base.asset(), base, fixture.queries(),
                fixture.drafts(), saves, projects, ui, () -> true, null);
        ui.drain();
        assertTrue(controller.loading().toCompletableFuture().isDone());
        var handoff = new PlanStepHandoff(session, plan, projects, saves, ui, () -> true, null);
        var located = handoff.load(new Location(View.EDIT, session, base.asset(), base, null, null, null, null,
                null, null, seed.plan(), seed.step()));
        ui.drain();
        assertTrue(located.toCompletableFuture().isDone());
        controller.saves().attachPlanStep(handoff);
        var started = handoff.start();
        ui.drain();
        assertEquals(Status.OK, started.toCompletableFuture().join().status());
        controller.onDescriptionChanged("方形");
        saves.failNextSave(Code.PERSISTENCE_ERROR);
        var held = plan.holdNextFeedback(); // hold the FAILED feedback reply
        var failed = controller.save();
        ui.drain();
        assertTrue(failed.toCompletableFuture().isDone(), "确定失败已落实");
        assertEquals(PlanMode.RESTORING, handoff.mode());
        assertEquals(Status.FAILED, handoff.exitPlanContext(false).status(), "恢复中不能退出");

        controller.onDescriptionChanged("方形改"); // manuscript changes while the FAILED feedback is in flight
        held.complete(EditorResults.ok(new org.panelweft.api.Receipt(
                new OpKey(session.project(), org.panelweft.api.Action.FEEDBACK,
                        new org.panelweft.api.OperationId(UUID.randomUUID())),
                java.time.Instant.now(), List.of(), null, List.of(seed.step()), 0, true, UUID.randomUUID())));
        ui.drain();
        assertEquals(Status.FAILED, failed.toCompletableFuture().join().status());
        assertEquals(PlanMode.BLOCKED, handoff.mode());
        assertTrue(handoff.blockReason().contains("原稿"), handoff.blockReason());
        assertFalse(plan.feedbacks.stream().anyMatch(f -> f.fact() == Fact.READY_TO_ACCEPT),
                "原稿变化后不反馈 READY_TO_ACCEPT");
        assertEquals(StepState.BLOCKED, plan.step(seed).state());
        assertTrue(saves.saveWrites.stream().allMatch(w -> w.step() != null));
    }

    @Test
    void lostSaveReplyIsVerifiedByOriginalKeyAndCompletesStepOnce() {
        var w = open(true);
        join(w.handoff().start());
        w.controller().onDescriptionChanged("方形");
        w.saves().loseNextSaveReply();
        var lost = join(w.controller().save());
        assertEquals(Status.UNKNOWN, lost.status());
        assertTrue(w.controller().hasPendingUnknown());
        assertEquals(SaveStatus.AWAITING_VERIFY, w.controller().saveStatus());
        OpKey original = new OpKey(w.session().project(), org.panelweft.api.Action.SAVE_ASSET,
                w.saves().saveWrites.getLast().id());
        int calls = w.saves().saveCalls;
        var again = join(w.controller().save());
        assertEquals(Status.UNKNOWN, again.status());
        assertEquals(calls, w.saves().saveCalls, "未决期间零新保存");
        assertEquals(StepState.DONE, w.plan().step(w.seed()).state());

        var verified = join(w.controller().verifyUnknown());
        assertEquals(Status.OK, verified.status(), String.valueOf(verified.problem()));
        assertFalse(w.controller().hasPendingUnknown());
        assertEquals(original, verified.value().key());
        assertEquals(calls, w.saves().saveCalls, "核对原键不重提");
        assertEquals(PlanMode.BLOCKED, w.handoff().mode());
        assertEquals(1, w.plan().feedbacks.size(), "SAVED 不经反馈推进步骤");
    }

    @Test
    void readyToAcceptUnknownOnlyVerifiesOriginalFeedbackKeyThenRestoresRestrictedActive() {
        var w = open(true);
        join(w.handoff().start());
        w.controller().onDescriptionChanged("方形");
        w.saves().failNextSave(Code.PERSISTENCE_ERROR);
        // First feedback (FAILED) succeeds; the READY_TO_ACCEPT reply is lost.
        w.plan().loseNextFeedbackReply(Fact.READY_TO_ACCEPT);
        // Actually lose the second feedback: queue only for READY_TO_ACCEPT is evaluated after FAILED is consumed.
        var failed = join(w.controller().save());
        assertEquals(Status.FAILED, failed.status());
        assertEquals(PlanMode.FEEDBACK_UNKNOWN, w.handoff().mode());
        OpKey pendingKey = w.handoff().activeFeedbackKey();
        assertNotNull(pendingKey);
        int feedbacks = w.plan().feedbacks.size();
        var blocked = join(w.controller().save());
        assertEquals(Status.UNKNOWN, blocked.status());
        assertEquals(1, w.saves().saveCalls, "反馈未决期间不重发保存");

        var verified = join(w.handoff().verifyFeedbackUnknown());
        assertEquals(Status.OK, verified.status(), String.valueOf(verified.problem()));
        assertEquals(feedbacks, w.plan().feedbacks.size(), "未知只查原键，不重发反馈");
        assertEquals(PlanMode.ACTIVE, w.handoff().mode());
        assertNotNull(w.handoff().retrySource());
        assertTrue(w.projects().acknowledgements.stream().anyMatch(a -> a.key().equals(pendingKey)));
        var saved = join(w.controller().save());
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertEquals(w.seed().step(), w.saves().saveWrites.getLast().step());
        assertEquals(StepState.DONE, w.plan().step(w.seed()).state());
    }

    @Test
    void noPlanContextSavesIndependentlyWithNullStep() {
        var w = open(false);
        assertEquals(PlanMode.NONE, w.handoff().mode());
        assertTrue(w.handoff().canSave());
        w.controller().onDescriptionChanged("方形");
        var saved = join(w.controller().save());
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertNull(w.saves().saveWrites.getLast().step());
    }

    @Test
    void panelAndWorkbenchSaveStayLockedUntilExplicitStart() {
        var w = open(true);
        w.controller().onDescriptionChanged("方形");
        assertFalse(w.controller().canSave(), "未开始步骤时面板保存禁用");
        assertFalse(w.handoff().canSave(), "未开始步骤时工作台保存禁用");
        assertEquals(Code.STATE_CONFLICT, join(w.controller().save()).problem().code());
        assertEquals(0, w.saves().saveCalls);

        assertEquals(Status.OK, join(w.handoff().start()).status());
        assertTrue(w.controller().canSave(), "开始后脏面板可保存");
        assertTrue(w.handoff().canSave());
        assertEquals(Status.OK, join(w.controller().save()).status());
        assertEquals(w.seed().step(), w.saves().saveWrites.getLast().step());
    }

    @Test
    void feedbackAcknowledgementFailureKeepsOriginalKeyAndRetryOnlyConfirms() {
        var w = open(true);
        w.projects().ackResults.add(ProjectFlowDouble.fail(Code.PENDING));
        var started = join(w.handoff().start());
        assertEquals(Status.OK, started.status(), String.valueOf(started.problem()));
        assertEquals(PlanMode.ACTIVE, w.handoff().mode());
        var pending = w.handoff().pendingAcknowledgements();
        assertEquals(1, pending.size());
        OpKey key = pending.iterator().next();
        assertNotNull(w.handoff().ackProblem());
        assertEquals(1, w.plan().feedbacks.size());
        assertEquals(1, w.plan().writes.size());
        long revision = w.plan().revision(w.seed());

        var model = PlanContextModel.of(w.handoff(), false, false, false, false);
        assertTrue(model.showRetryAck());
        assertTrue(model.canRetryAck());
        assertTrue(model.ackText().contains("重试"));
        assertTrue(model.ackText().contains("不会重发反馈"));

        var retried = join(w.handoff().retryAcknowledge());
        assertEquals(Status.OK, retried.status(), String.valueOf(retried.problem()));
        assertTrue(w.handoff().pendingAcknowledgements().isEmpty());
        assertNull(w.handoff().ackProblem());
        assertEquals(1, w.plan().feedbacks.size(), "重试确认不重发反馈");
        assertEquals(1, w.plan().writes.size(), "重试确认不产生新操作号");
        assertEquals(revision, w.plan().revision(w.seed()), "重试确认不增加计划修订");
        assertEquals(2, w.projects().acknowledgements.size());
        assertEquals(List.of(key, key),
                w.projects().acknowledgements.stream().map(ProjectFlowDouble.Ack::key).toList());
        assertEquals(key, new OpKey(w.session().project(), Action.FEEDBACK, w.plan().writes.getFirst().id()));
        var after = PlanContextModel.of(w.handoff(), false, false, false, false);
        assertFalse(after.showRetryAck());
    }

    @Test
    void unmetPredecessorBlocksStartSaveAndContextModel() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var plan = new PlanFlowDouble();
        var saves = new PlanSaveDouble(fixture.commands(), plan);
        var projects = new ProjectFlowDouble();
        var ui = new ManualUiScheduler();
        Ref base = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "小安", "圆形");
        Ref other = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "阿澈", "方形");
        var seed = plan.seedManual(base);
        UUID predecessor = plan.addPredecessor(seed, other, StepState.WAITING, null);
        plan.addInput(seed, new Requirement(null, predecessor));
        var controller = SettingsEditorController.open(session, base.asset(), base, fixture.queries(),
                fixture.drafts(), saves, projects, ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        var handoff = new PlanStepHandoff(session, plan, projects, saves, ui, () -> true, null);
        handoff.load(new Location(View.EDIT, session, base.asset(), base, null, null, null, null, null, null,
                seed.plan(), seed.step())).toCompletableFuture().join();
        controller.saves().attachPlanStep(handoff);

        assertEquals(PlanMode.BLOCKED, handoff.mode());
        assertTrue(handoff.blockReason().contains("前置"));
        assertEquals(Code.STATE_CONFLICT, join(handoff.start()).problem().code());
        assertTrue(plan.feedbacks.isEmpty(), "前置未完成不发送 STARTED");
        controller.onDescriptionChanged("方形");
        assertFalse(controller.canSave());
        assertEquals(0, saves.saveCalls);
        var model = PlanContextModel.of(handoff, false, false, false, false);
        assertFalse(model.showStart());
        assertFalse(model.canStart());
        assertFalse(model.showVerify());
        assertTrue(model.reason().contains("前置"));
    }

    @Test
    void exitingInvalidatesLateReloadAndPreventsRebinding() {
        var w = open(true);
        var held = w.plan().holdNextGet();
        var reload = w.handoff().reloadPlan();
        assertEquals(PlanMode.LOCATED, w.handoff().mode());
        assertEquals(Status.OK, w.handoff().exitPlanContext(false).status());
        assertEquals(PlanMode.EXITED, w.handoff().mode());
        held.complete(EditorResults.ok(w.plan().view(w.seed())));
        var late = join(reload);
        assertEquals(Status.FAILED, late.status());
        assertEquals(Code.SESSION_INVALID, late.problem().code());
        assertEquals(PlanMode.EXITED, w.handoff().mode(), "迟到的重读不能重新绑定旧步骤");
        assertNull(w.handoff().activeStepId());
        assertEquals(Code.STATE_CONFLICT, join(w.handoff().reloadPlan()).problem().code());
        assertEquals(Code.STATE_CONFLICT, join(w.handoff().start()).problem().code());
        w.controller().onDescriptionChanged("方形");
        assertTrue(w.controller().canSave());
        var saved = join(w.controller().save());
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertNull(w.saves().saveWrites.getLast().step());
        assertEquals(StepState.READY, w.plan().step(w.seed()).state(), "退出后独立保存不推进步骤");
    }

    @Test
    void contextModelExposesStartExitReloadAndUnknownVerify() {
        var w = open(true);
        var located = PlanContextModel.of(w.handoff(), false, false, false, false);
        assertTrue(located.showStart() && located.canStart());
        assertTrue(located.showReload() && located.canReload());
        assertTrue(located.showExit() && located.canExit());
        assertFalse(located.showVerify());
        assertFalse(located.showRetryAck());
        assertTrue(located.reason().contains("尚未开始"));

        assertEquals(Status.OK, join(w.handoff().start()).status());
        var active = PlanContextModel.of(w.handoff(), false, false, false, false);
        assertFalse(active.showStart());
        assertTrue(active.showExit() && active.canExit());
        assertTrue(active.reason().contains("执行中"));
        assertEquals(Status.OK, w.handoff().exitPlanContext(false).status());
        var exited = PlanContextModel.of(w.handoff(), false, false, false, false);
        assertTrue(exited.exited());
        assertFalse(exited.showStart());
        assertFalse(exited.showReload());
        assertFalse(exited.showExit());
        assertFalse(exited.showVerify());
        assertTrue(exited.reason().contains("独立编辑"));

        var w2 = open(true);
        w2.plan().loseNextFeedbackReply(Fact.STARTED);
        assertEquals(Status.UNKNOWN, join(w2.handoff().start()).status());
        var unknown = PlanContextModel.of(w2.handoff(), false, false, false, false);
        assertTrue(unknown.showVerify() && unknown.canVerify());
        assertFalse(unknown.showStart());
        assertTrue(unknown.showReload());
        assertFalse(unknown.canReload());
        assertFalse(unknown.canExit(), "反馈未决期间不能退出");
        var verifying = PlanContextModel.of(w2.handoff(), false, true, false, false);
        assertFalse(verifying.canVerify());
        assertEquals(Status.OK, join(w2.handoff().verifyFeedbackUnknown()).status());
        var resumed = PlanContextModel.of(w2.handoff(), false, false, false, false);
        assertFalse(resumed.showVerify());
        assertTrue(resumed.showExit() && resumed.canExit());
    }

    @Test
    void lateReloadCannotOverrideStartedModeOrReEnableStart() {
        var w = open(true);
        w.controller().onDescriptionChanged("方形");
        var held = w.plan().holdNextGet();
        var reload = w.handoff().reloadPlan();
        assertEquals(PlanMode.LOCATED, w.handoff().mode());
        var reloading = PlanContextModel.of(w.handoff(), false, false, false, true);
        assertTrue(reloading.showStart());
        assertFalse(reloading.canStart(), "重读计划在途时禁用开始执行");

        var started = join(w.handoff().start());
        assertEquals(Status.OK, started.status(), String.valueOf(started.problem()));
        assertEquals(PlanMode.ACTIVE, w.handoff().mode());
        held.complete(EditorResults.ok(w.plan().view(w.seed())));
        var late = join(reload);
        assertEquals(Status.FAILED, late.status());
        assertEquals(Code.SESSION_INVALID, late.problem().code());
        assertEquals(PlanMode.ACTIVE, w.handoff().mode(), "迟到的旧状态重读不能覆盖已开始模式");
        assertTrue(w.controller().canSave());
    }
}

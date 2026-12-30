package org.panelweft.editor;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.panelweft.api.Action;
import org.panelweft.api.Code;
import org.panelweft.api.Context;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.ProjectId;
import org.panelweft.api.ProjectInfo;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.Status;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.model.ProjectForm;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.NewDraftOpener;
import org.panelweft.editor.service.ProjectEntryController;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.FailingPutDrafts;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.ProjectFlowDouble;
import org.panelweft.editor.support.QueuedUiScheduler;
import org.panelweft.editor.support.RecordingWorkbench;
import org.panelweft.editor.ui.ProjectsTab;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.ui.Leave;

import static org.junit.jupiter.api.Assertions.*;

/** Regression tests for the 2026-12-28 PR #18 review (project entry/create/open/threading). */
class ProjectReviewTest {
    private static ProjectInfo info(String name, Path dir) {
        return new ProjectInfo(new ProjectId(UUID.randomUUID()), name, "简介", dir, true, true);
    }

    private static Context context(ProjectInfo info) {
        return new Context(new Session(info.id(), new SessionId(UUID.randomUUID())), info);
    }

    private static Receipt receipt(OpKey key) {
        return new Receipt(key, Instant.now(), List.of(), null, List.of(), 0, true, UUID.randomUUID());
    }

    private static EditorServices services(InMemoryContractFixture fixture, ProjectFlowDouble flow) {
        return new EditorServices(flow, fixture.queries(), fixture.commands(), fixture.structures(),
                fixture.drafts(), fixture.resources(), fixture.dependencies(), fixture.plans(),
                fixture.tasks(), fixture.events());
    }

    // [1] The project page must not veto the switch handoff it initiated itself.
    @Test
    void projectSwitchHandoffIsNotVetoedByOwnLeaveCheck() {
        var fixture = new InMemoryContractFixture();
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var tab = new ProjectsTab(services(fixture, flow), workbench, ui);
        var projectA = info("甲", Path.of("D:/tmp/a"));
        var projectB = info("乙", Path.of("D:/tmp/b"));
        var contextA = context(projectA);
        var contextB = context(projectB);
        flow.currentResult = ProjectFlowDouble.ok(Optional.of(contextA));
        tab.controller().syncCurrent();
        assertEquals(contextA.session(), tab.controller().currentSession());
        assertFalse(tab.dirty());

        flow.holdNextOpen = true;
        var opening = tab.controller().open(projectB.id(), projectB.directory());
        assertTrue(tab.controller().openInFlight());
        // Workbench prepareLeave invokes requestLeave while the switch is in flight: must not CANCEL.
        var leave = tab.requestLeave().toCompletableFuture().join();
        assertEquals(Status.OK, leave.status());
        assertEquals(Leave.CLEAN, leave.value());
        assertFalse(tab.dirty(), "正在进行的切换本身不是未决操作");
        flow.completeOpen(ProjectFlowDouble.ok(contextB));
        assertEquals(Status.OK, opening.toCompletableFuture().join().status());
        assertEquals(contextB.session(), tab.controller().currentSession());
        assertFalse(tab.controller().openInFlight());
        assertFalse(tab.dirty());
        tab.close();
    }

    // [1] Failed load after precheck keeps A; duplicate open rejected; form still leave-protected.
    @Test
    void failedSwitchKeepsOldContextAndFormProtectionStillWorks() {
        var fixture = new InMemoryContractFixture();
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var tab = new ProjectsTab(services(fixture, flow), workbench, ui);
        var projectA = info("甲", Path.of("D:/tmp/a"));
        var projectB = info("乙", Path.of("D:/tmp/b"));
        var contextA = context(projectA);
        var contextB = context(projectB);
        flow.currentResult = ProjectFlowDouble.ok(Optional.of(contextA));
        tab.controller().syncCurrent();
        flow.openResults.add(ProjectFlowDouble.fail(Code.PERSISTENCE_ERROR));
        var failed = tab.controller().open(projectB.id(), projectB.directory()).toCompletableFuture().join();
        assertEquals(Status.FAILED, failed.status());
        assertEquals(contextA.session(), tab.controller().currentSession());
        assertFalse(tab.controller().openInFlight());

        // Retry after failure works.
        flow.openResults.add(ProjectFlowDouble.ok(contextB));
        flow.holdNextOpen = true;
        var first = tab.controller().open(projectB.id(), projectB.directory());
        var duplicate = tab.controller().open(projectB.id(), projectB.directory()).toCompletableFuture().join();
        assertEquals(Status.FAILED, duplicate.status());
        assertEquals(Code.STATE_CONFLICT, duplicate.problem().code());
        assertEquals(2, flow.openTargets.size(), "在途时的重复点击不得再次调用服务");
        flow.completeOpen(ProjectFlowDouble.ok(contextB));
        assertEquals(Status.OK, first.toCompletableFuture().join().status());

        // Unsaved form input still blocks leaving (DISCARD) even when no switch is in flight.
        tab.form().name("未提交");
        assertTrue(tab.dirty());
        assertEquals(Leave.DISCARD, tab.requestLeave().toCompletableFuture().join().value());
        tab.form().clear();
        assertFalse(tab.dirty());
        tab.close();
    }

    // [1] Creation auto-open passes through the same non-vetoing handoff path.
    @Test
    void creationAutoOpenCompletesWithActualPreviousSession() {
        var fixture = new InMemoryContractFixture();
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var tab = new ProjectsTab(services(fixture, flow), workbench, ui);
        var projectA = info("甲", Path.of("D:/tmp/a"));
        var contextA = context(projectA);
        flow.currentResult = ProjectFlowDouble.ok(Optional.of(contextA));
        tab.controller().syncCurrent();
        flow.answerCreate("乙", "简介");
        flow.holdNextOpen = true;
        tab.form().name("乙");
        tab.form().directory(Path.of("D:/tmp/b"));
        tab.form().autoOpen(true);
        tab.create();
        assertEquals(1, flow.createCalls.size());
        assertEquals(1, flow.openTargets.size());
        assertEquals(contextA.session(), flow.openPrevious.getFirst());
        // While auto-open is in flight the page still does not veto the handoff.
        assertEquals(Leave.CLEAN, tab.requestLeave().toCompletableFuture().join().value());
        assertFalse(tab.dirty());
        var createdProject = new ProjectInfo(flow.createCalls.getFirst().id(), "乙", "简介",
                Path.of("D:/tmp/b"), true, true);
        flow.completeOpen(ProjectFlowDouble.ok(context(createdProject)));
        assertEquals(createdProject.id(), tab.controller().currentSession().project());
        tab.close();
    }

    // [24] Creation success must not clear form values typed after submission.
    @Test
    void creationSuccessKeepsNewerFormInput() {
        var fixture = new InMemoryContractFixture();
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var tab = new ProjectsTab(services(fixture, flow), workbench, ui);
        flow.holdNextCreate = true;
        tab.form().name("项目A");
        tab.form().description("简介A");
        tab.form().directory(Path.of("D:/tmp/a"));
        tab.create();
        tab.form().name("项目B");
        tab.form().description("简介B");
        var request = flow.createCalls.getFirst();
        flow.completeCreate(ProjectFlowDouble.ok(new ProjectInfo(request.id(), "项目A", "简介A",
                request.directory(), true, true)));
        assertEquals("项目B", tab.form().name(), "提交后输入不得被旧成功回调清掉");
        assertEquals("简介B", tab.form().description());
        assertTrue(tab.dirty(), "后续输入仍受离开保护");
        assertEquals(Leave.DISCARD, tab.requestLeave().toCompletableFuture().join().value());
        // A fresh submission matching the current form clears only that matching snapshot.
        flow.answerCreate("项目B", "简介B");
        tab.form().clear();
        tab.form().name("项目B");
        tab.form().description("简介B");
        tab.form().directory(Path.of("D:/tmp/b"));
        tab.create();
        assertFalse(tab.form().isDirty(), "表单与提交快照一致时才清理");
        tab.close();
    }

    // [25] Direct FAILED creation acknowledges only the exact durable problem; retry never recreates.
    @Test
    void failedCreationAcknowledgedOnlyWhenDurableProblemMatches() {
        var fixture = new InMemoryContractFixture();
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var controller = new ProjectEntryController(flow, workbench, new ManualUiScheduler(), null);
        Result<ProjectInfo> failure = EditorResults.failed(Code.PERSISTENCE_ERROR);
        flow.createResults.add(failure);
        var created = controller.create(new ProjectForm("甲", null, Path.of("D:/tmp/a"), false))
                .toCompletableFuture().join();
        assertEquals(Status.FAILED, created.status());
        // First delivery attempt reads the durable problem; without a lookup it stays retryable.
        assertEquals(1, flow.createCalls.size());
        assertTrue(controller.hasPendingDelivery());
        assertTrue(flow.acknowledgements.isEmpty());
        OpKey key = new OpKey(flow.createCalls.getFirst().id(), Action.CREATE_PROJECT,
                flow.createCalls.getFirst().operation());

        Result<Receipt> sameFailure = new Result<>(failure.status(), null, failure.problem());
        flow.creationResults.add(ProjectFlowDouble.ok(new Lookup(key, sameFailure)));
        var retried = controller.retryDelivery().toCompletableFuture().join();
        assertEquals(Status.OK, retried.status());
        assertFalse(controller.hasPendingDelivery());
        assertEquals(1, flow.acknowledgements.size());
        assertEquals(Status.FAILED, flow.acknowledgements.getFirst().seen());
        assertEquals(Optional.empty(), flow.acknowledgements.getFirst().scope());
        assertEquals(1, flow.createCalls.size(), "重试确认交付不得重新初始化");
        controller.close();
    }

    // [25] Outcome mismatch / registration-preceding rejection is never acknowledged as FAILED.
    @Test
    void registrationPrecedingRejectionIsNotAcknowledged() {
        var fixture = new InMemoryContractFixture();
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var controller = new ProjectEntryController(flow, workbench, new ManualUiScheduler(), null);
        Result<ProjectInfo> failure = EditorResults.failed(Code.PERSISTENCE_ERROR);
        flow.createResults.add(failure);
        controller.create(new ProjectForm("甲", null, Path.of("D:/tmp/a"), false))
                .toCompletableFuture().join();
        OpKey key = new OpKey(flow.createCalls.getFirst().id(), Action.CREATE_PROJECT,
                flow.createCalls.getFirst().operation());
        // Durable outcome differs (e.g. pre-registration rejection is absent → PENDING):
        flow.creationResults.add(ProjectFlowDouble.ok(new Lookup(key, EditorResults.<Receipt>failed(Code.PENDING))));
        var retried = controller.retryDelivery().toCompletableFuture().join();
        assertEquals(Status.OK, retried.status(), "不同持久结果不再继续重试同一显示状态");
        assertTrue(flow.acknowledgements.isEmpty(), "不得确认未持久化的失败");
        assertFalse(controller.hasPendingDelivery());
        controller.close();
    }

    // [8] Creation future failing exceptionally is UNKNOWN (may have initialized), not FAILED.
    @Test
    void exceptionalCreateFutureKeepsPendingCreation() {
        var fixture = new InMemoryContractFixture();
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var controller = new ProjectEntryController(flow, workbench, new ManualUiScheduler(), null);
        flow.failNextCreateWithException = true;
        var result = controller.create(new ProjectForm("甲", null, Path.of("D:/tmp/a"), false))
                .toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, result.status());
        OpKey key = controller.pendingCreation();
        assertNotNull(key);
        assertEquals(1, flow.createCalls.size());

        // A second create() must only verify the original key, never initialize again.
        flow.creationResults.add(ProjectFlowDouble.ok(new Lookup(key, ProjectFlowDouble.pending())));
        controller.create(new ProjectForm("甲", null, Path.of("D:/tmp/a"), false))
                .toCompletableFuture().join();
        assertEquals(1, flow.createCalls.size());
        assertEquals(1, flow.creationCalls.size());
        assertNotNull(controller.pendingCreation());
        assertTrue(flow.acknowledgements.isEmpty());
        controller.close();
    }

    // [9] Verification resolves on the UI scheduler, acknowledges once, and duplicate clicks do not re-open.
    @Test
    void verificationDeliversOnUiSchedulerAndResolvesOnce() {
        var fixture = new InMemoryContractFixture();
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var ui = new QueuedUiScheduler();
        var listenerThread = new AtomicReference<Thread>();
        var controller = new ProjectEntryController(flow, workbench, ui,
                () -> listenerThread.set(Thread.currentThread()));
        flow.createResults.add(ProjectFlowDouble.pending());
        var form = new ProjectForm("甲", null, Path.of("D:/tmp/a"), false);
        var first = controller.create(form);
        assertTrue(controller.creationInFlight());
        assertTrue(ui.pendingUi() > 0, "回调应排队到 UI 调度器");
        // Before draining the UI queue the listener has not run on the caller.
        ui.drain();
        assertEquals(Status.UNKNOWN, first.toCompletableFuture().join().status());
        OpKey key = controller.pendingCreation();
        assertNotNull(key);

        var project = new ProjectInfo(key.project(), "甲", null, Path.of("D:/tmp/a"), true, true);
        flow.creationResults.add(ProjectFlowDouble.ok(new Lookup(key, ProjectFlowDouble.ok(receipt(key)))));
        flow.creationResults.add(ProjectFlowDouble.ok(new Lookup(key, ProjectFlowDouble.ok(receipt(key)))));
        flow.recentResult = ProjectFlowDouble.ok(List.of(project));
        var verify1 = controller.verifyCreation(key);
        var verify2 = controller.verifyCreation(key);
        assertNotNull(controller.pendingCreation(), "出队前不得提前改状态");
        ui.drain();
        assertEquals(Status.OK, verify1.toCompletableFuture().join().status());
        assertEquals(Status.OK, verify2.toCompletableFuture().join().status());
        assertNull(controller.pendingCreation());
        assertEquals(1, flow.acknowledgements.size(), "重复核对不得重复确认交付");
        assertEquals(Thread.currentThread(), listenerThread.get());
        controller.close();
    }

    // [10] NewDraftOpener checks liveness on the UI scheduler; closed pane never opens or leaves intent.
    @Test
    void newDraftOpenerHonorsLivenessAndUiQueue() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var intents = new NewDraftIntentCache();
        var ui = new QueuedUiScheduler();
        var alive = new AtomicBoolean(true);
        var opener = new NewDraftOpener(fixture.drafts(), workbench, intents, ui, alive::get);
        var result = opener.openSettings(session, org.panelweft.api.Kind.CHARACTER);
        assertTrue(workbench.opened.isEmpty(), "出队前不得打开工作台");
        alive.set(false);
        ui.drain();
        assertEquals(Status.FAILED, result.toCompletableFuture().join().status());
        assertTrue(workbench.opened.isEmpty());
        assertTrue(intents.isEmpty());
        assertEquals(2, fixture.inspect(session.project()).versions(), "未打开且占位稿已清理");
    }

    @Test
    void newDraftOpenerFailureOnBackgroundStaysFailedWithoutOpen() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var intents = new NewDraftIntentCache();
        var ui = new QueuedUiScheduler();
        var opener = new NewDraftOpener(new FailingPutDrafts(fixture.drafts()), workbench, intents, ui, () -> true);
        var result = opener.openSettings(session, org.panelweft.api.Kind.PROP);
        ui.drain();
        assertEquals(Status.FAILED, result.toCompletableFuture().join().status());
        assertTrue(workbench.opened.isEmpty());
        assertTrue(intents.isEmpty());
    }
}

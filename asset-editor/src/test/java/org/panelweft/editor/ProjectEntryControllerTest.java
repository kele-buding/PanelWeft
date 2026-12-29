package org.panelweft.editor;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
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
import org.panelweft.editor.model.ProjectForm;
import org.panelweft.editor.service.ProjectEntryController;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.ProjectFlowDouble;
import org.panelweft.editor.support.RecordingWorkbench;

import static org.junit.jupiter.api.Assertions.*;

class ProjectEntryControllerTest {
    private static ProjectInfo info(String name, Path dir) {
        return new ProjectInfo(new ProjectId(UUID.randomUUID()), name, "简介", dir, true, true);
    }

    private static Context context(ProjectInfo info) {
        return new Context(new Session(info.id(), new SessionId(UUID.randomUUID())), info);
    }

    private static Receipt receipt(OpKey key) {
        return new Receipt(key, Instant.now(), List.of(), null, List.of(), 0, true, UUID.randomUUID());
    }

    private static ProjectEntryController controller(ProjectFlowDouble flow, RecordingWorkbench workbench) {
        return new ProjectEntryController(flow, workbench, new ManualUiScheduler(), null);
    }

    @Test
    void blankNameFailsLocallyWithoutServiceCall() {
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var controller = controller(flow, workbench);
        var result = controller.create(new ProjectForm("   ", null, Path.of("D:/tmp/p"), false))
                .toCompletableFuture().join();
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.INVALID_ARGUMENT, result.problem().code());
        assertEquals("name", result.problem().location());
        assertTrue(flow.createCalls.isEmpty());
        assertTrue(workbench.opened.isEmpty());
        assertNull(controller.pendingCreation());
    }

    @Test
    void createSuccessListsProjectAndAcknowledgesInEmptyScope() {
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        flow.answerCreate("星港", "简介");
        var controller = controller(flow, workbench);
        var result = controller.create(new ProjectForm(" 星港 ", "简介", Path.of("D:/tmp/xinggang"), false))
                .toCompletableFuture().join();
        assertEquals(Status.OK, result.status());
        assertEquals("星港", flow.createCalls.getFirst().name());
        assertEquals(1, controller.recent().size());
        var project = controller.recent().getFirst();
        assertEquals("星港", project.name());
        assertEquals("简介", project.description());
        assertEquals(flow.createCalls.getFirst().id(), project.id());
        assertEquals(1, flow.acknowledgements.size());
        assertEquals(Optional.empty(), flow.acknowledgements.getFirst().scope());
        assertEquals(Status.OK, flow.acknowledgements.getFirst().seen());
        assertTrue(workbench.opened.isEmpty(), "创建只初始化，不自动导航");
        assertNull(controller.currentSession());
    }

    @Test
    void doubleClickCreatesOnceWithSameProjectAndOperationId() {
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        flow.holdNextCreate = true;
        var controller = controller(flow, workbench);
        var form = new ProjectForm("星港", null, Path.of("D:/tmp/xinggang"), false);
        CompletionStage<Result<ProjectInfo>> first = controller.create(form);
        CompletionStage<Result<ProjectInfo>> second = controller.create(form);
        assertSame(first, second);
        assertEquals(1, flow.createCalls.size());
        assertTrue(controller.creationInFlight());
        var request = flow.createCalls.getFirst();
        flow.completeCreate(ProjectFlowDouble.ok(new ProjectInfo(request.id(), "星港", null,
                request.directory(), true, true)));
        assertEquals(Status.OK, first.toCompletableFuture().join().status());
        assertEquals(Status.OK, second.toCompletableFuture().join().status());
        assertFalse(controller.creationInFlight());
        assertEquals(1, flow.createCalls.size());
        assertEquals(1, flow.acknowledgements.size());
    }

    @Test
    void unknownCreationOnlyVerifiesOriginalKeyAndDeliversTerminalState() {
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var project = info("星港", Path.of("D:/tmp/xinggang"));
        flow.createResults.add(ProjectFlowDouble.pending());
        var controller = controller(flow, workbench);
        var result = controller.create(new ProjectForm("星港", null, project.directory(), false))
                .toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, result.status());
        OpKey key = controller.pendingCreation();
        assertNotNull(key);
        assertEquals(1, flow.createCalls.size());

        // Outer failure keeps pending, no acknowledge.
        flow.creationResults.add(ProjectFlowDouble.fail(Code.PERSISTENCE_ERROR));
        controller.verifyCreation(key);
        assertNotNull(controller.pendingCreation());
        assertTrue(flow.acknowledgements.isEmpty());

        // Outer OK + inner UNKNOWN keeps pending.
        flow.creationResults.add(ProjectFlowDouble.ok(new Lookup(key, ProjectFlowDouble.pending())));
        controller.verifyCreation(key);
        assertNotNull(controller.pendingCreation());
        assertTrue(flow.acknowledgements.isEmpty());

        // Outer OK + inner OK resolves the real ProjectInfo via recent() and acknowledges in empty scope.
        flow.creationResults.add(ProjectFlowDouble.ok(new Lookup(key, ProjectFlowDouble.ok(receipt(key)))));
        var real = new ProjectInfo(key.project(), "星港", null, project.directory(), true, true);
        flow.recentResult = ProjectFlowDouble.ok(List.of(real));
        controller.verifyCreation(key);
        assertNull(controller.pendingCreation());
        assertEquals(1, flow.acknowledgements.size());
        assertEquals(Optional.empty(), flow.acknowledgements.getFirst().scope());
        assertEquals(key, flow.acknowledgements.getFirst().key());
        assertEquals(Status.OK, flow.acknowledgements.getFirst().seen());
        assertEquals(List.of(real), controller.recent());
        assertEquals(1, flow.createCalls.size(), "核对不得重复创建");
    }

    @Test
    void unknownCreationInnerFailedAcknowledgesOriginalStatusAndAllowsNewConfirmation() {
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var project = info("星港", Path.of("D:/tmp/xinggang"));
        flow.createResults.add(ProjectFlowDouble.pending());
        var controller = controller(flow, workbench);
        controller.create(new ProjectForm("星港", null, project.directory(), false));
        OpKey key = controller.pendingCreation();
        var innerFailed = new Lookup(key, ProjectFlowDouble.fail(Code.PERSISTENCE_ERROR));
        flow.creationResults.add(ProjectFlowDouble.ok(innerFailed));
        flow.creationResults.add(ProjectFlowDouble.ok(innerFailed)); // confirmDisplayed re-reads the same terminal result
        controller.verifyCreation(key);
        assertNull(controller.pendingCreation());
        assertEquals(1, flow.acknowledgements.size());
        assertEquals(Status.FAILED, flow.acknowledgements.getFirst().seen());

        // A new confirmation uses a fresh ProjectId/OperationId.
        flow.createResults.add(ProjectFlowDouble.ok(project));
        var retry = controller.create(new ProjectForm("星港", null, project.directory(), false))
                .toCompletableFuture().join();
        assertEquals(Status.OK, retry.status());
        assertEquals(2, flow.createCalls.size());
        assertNotEquals(flow.createCalls.get(0).id(), flow.createCalls.get(1).id());
        assertNotEquals(flow.createCalls.get(0).operation(), flow.createCalls.get(1).operation());
    }

    @Test
    void autoOpenUsesActualActiveSessionAsPrevious() {
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var projectA = info("甲", Path.of("D:/tmp/a"));
        var projectB = info("乙", Path.of("D:/tmp/b"));
        var contextA = context(projectA);
        var contextB = context(projectB);
        flow.currentResult = ProjectFlowDouble.ok(Optional.of(contextA));
        flow.createResults.add(ProjectFlowDouble.ok(projectB));
        flow.openResults.add(ProjectFlowDouble.ok(contextB));
        var controller = controller(flow, workbench);
        controller.syncCurrent();
        assertEquals(contextA.session(), controller.currentSession());
        var result = controller.create(new ProjectForm("乙", null, projectB.directory(), true))
                .toCompletableFuture().join();
        assertEquals(Status.OK, result.status());
        assertEquals(1, flow.openPrevious.size());
        assertEquals(contextA.session(), flow.openPrevious.getFirst());
        assertEquals(projectB.id(), flow.openTargets.getFirst());
        assertEquals(contextB.session(), controller.currentSession());
        assertTrue(workbench.opened.isEmpty(), "A 不重复 Workbench.open");
    }

    @Test
    void openFailureKeepsPreviousContextAndInput() {
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var projectA = info("甲", Path.of("D:/tmp/a"));
        var contextA = context(projectA);
        flow.currentResult = ProjectFlowDouble.ok(Optional.of(contextA));
        var controller = controller(flow, workbench);
        controller.syncCurrent();
        var projectB = info("乙", Path.of("D:/tmp/b"));
        flow.openResults.add(ProjectFlowDouble.fail(Code.PERSISTENCE_ERROR));
        var result = controller.open(projectB.id(), projectB.directory()).toCompletableFuture().join();
        assertEquals(Status.FAILED, result.status());
        assertEquals(contextA.session(), controller.currentSession());
        assertEquals(contextA.project().name(), controller.currentProjectName());
        assertTrue(workbench.opened.isEmpty());
        assertNotNull(controller.lastMessage());
        assertFalse(controller.openInFlight());
    }

    @Test
    void openUnknownChecksCurrentAndAdoptsOnlyMatchingTarget() {
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var projectA = info("甲", Path.of("D:/tmp/a"));
        var projectB = info("乙", Path.of("D:/tmp/b"));
        var contextA = context(projectA);
        var contextB = context(projectB);
        flow.currentResult = ProjectFlowDouble.ok(Optional.of(contextA));
        var controller = controller(flow, workbench);
        controller.syncCurrent();
        flow.openResults.add(ProjectFlowDouble.pending());
        var result = controller.open(projectB.id(), projectB.directory()).toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, result.status());
        assertEquals(contextA.session(), controller.currentSession());
        assertTrue(controller.openPending());
        assertEquals(1, flow.openTargets.size(), "UNKNOWN 后不再次 open");

        flow.currentResult = ProjectFlowDouble.ok(Optional.of(contextB));
        controller.verifyOpen();
        assertFalse(controller.openPending());
        assertEquals(contextB.session(), controller.currentSession());
        assertEquals(1, flow.openTargets.size());
    }

    @Test
    void openInFlightRejectsSecondSwitchWithoutAnotherCall() {
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var projectB = info("乙", Path.of("D:/tmp/b"));
        var contextB = context(projectB);
        flow.holdNextOpen = true;
        var controller = controller(flow, workbench);
        var first = controller.open(projectB.id(), projectB.directory());
        var second = controller.open(projectB.id(), projectB.directory()).toCompletableFuture().join();
        assertEquals(Status.FAILED, second.status());
        assertEquals(Code.STATE_CONFLICT, second.problem().code());
        assertEquals(1, flow.openTargets.size());
        flow.completeOpen(ProjectFlowDouble.ok(contextB));
        assertEquals(Status.OK, first.toCompletableFuture().join().status());
        assertEquals(contextB.session(), controller.currentSession());
    }

    @Test
    void sameNameProjectsRemainDistinctByIdentity() {
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var first = info("星港", Path.of("D:/tmp/one"));
        var second = info("星港", Path.of("D:/tmp/two"));
        flow.recentResult = ProjectFlowDouble.ok(List.of(first, second));
        var controller = controller(flow, workbench);
        controller.refreshRecent();
        assertEquals(2, controller.recent().size());
        assertNotEquals(controller.recent().get(0).id(), controller.recent().get(1).id());
        assertEquals("星港", controller.recent().get(0).name());
        assertEquals("星港", controller.recent().get(1).name());
    }
}

package org.panelweft.editor;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Code;
import org.panelweft.api.Context;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.Kind;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.ProjectId;
import org.panelweft.api.ProjectInfo;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.Status;
import org.panelweft.api.TextContent;
import org.panelweft.editor.model.ImportItemInput;
import org.panelweft.editor.model.ImportItemState;
import org.panelweft.editor.model.ImportPhase;
import org.panelweft.editor.model.ProjectForm;
import org.panelweft.editor.service.DraftCoordinator;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.ImageImportController;
import org.panelweft.editor.service.ProjectEntryController;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.ProjectFlowDouble;
import org.panelweft.editor.support.RecordingWorkbench;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A-S4-02 / T02/T03/T11/T16/T33/T36-T39 scripted restart and leave faults:
 * creation UNKNOWN, lost import reply, late put after discard and failed project switch.
 */
@Timeout(20)
class D8FaultSuiteTest {
    @TempDir Path temp;

    private static ProjectInfo info(String name, Path dir) {
        return new ProjectInfo(new ProjectId(UUID.randomUUID()), name, "简介", dir, true, true);
    }

    private static Context context(ProjectInfo info) {
        return new Context(new Session(info.id(), new SessionId(UUID.randomUUID())), info);
    }

    private static Receipt receipt(OpKey key) {
        return new Receipt(key, Instant.now(), List.of(), null, List.of(), 0, true, UUID.randomUUID());
    }

    private Path png(String name) throws Exception {
        Path path = temp.resolve(name);
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xFF44AA);
        ImageIO.write(image, "png", path.toFile());
        return path;
    }

    private static AssetEdit edit(String text) {
        return new AssetEdit(Kind.CHARACTER, null, null, "小安", new TextContent(text, "", ""),
                List.of(), null, null, null);
    }

    @Test
    void creationUnknownOnlyVerifiesOriginalKeyAndDeliversSuccessOnce() {
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var controller = new ProjectEntryController(flow, workbench, ui, null);
        var directory = Path.of("D:/tmp/xinggang");
        var form = new ProjectForm("星港", "简介", directory, false);
        flow.createResults.add(ProjectFlowDouble.pending());
        var unknown = controller.create(form).toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, unknown.status());
        OpKey key = controller.pendingCreation();
        assertNotNull(key);
        assertEquals(1, flow.createCalls.size(), "UNKNOWN 保留表单与创建键，不重提");

        // Records are not visible yet: outer NO_RECORD / READ retry keeps the pending key.
        flow.creationResults.add(ProjectFlowDouble.fail(Code.PENDING));
        controller.verifyCreation(key);
        assertNotNull(controller.pendingCreation());
        assertTrue(flow.acknowledgements.isEmpty());

        // Retry creation button also only verifies the pending key.
        controller.create(form);
        assertEquals(1, flow.createCalls.size(), "待核对期间不产生第二个创建操作");

        var real = new ProjectInfo(key.project(), "星港", "简介", directory, true, true);
        flow.recentResult = ProjectFlowDouble.ok(List.of(real));
        flow.creationResults.add(ProjectFlowDouble.ok(new Lookup(key, ProjectFlowDouble.ok(receipt(key)))));
        controller.verifyCreation(key);
        assertNull(controller.pendingCreation());
        assertEquals(1, flow.acknowledgements.size(), "终态只交付确认一次");
        assertEquals(Optional.empty(), flow.acknowledgements.getFirst().scope());
        assertEquals(Status.OK, flow.acknowledgements.getFirst().seen());
        assertEquals(List.of(real), controller.recent());
        assertEquals(1, flow.createCalls.size(), "核对不得重复创建");
        controller.close();
    }

    @Test
    void lostImportReplyIsVerifiedByOriginalKeyAndAppliedOnce() throws Exception {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = new ImageImportController(session, fixture.resources(), fixture.commands(),
                fixture.tasks(), fixture.projects(), ui, () -> true, null);
        int versions = fixture.inspect(session.project()).versions();
        fixture.next("AssetCommandService.importImage", Injection.LOST_REPLY);
        controller.startBatch(Kind.IMAGE, List.of(ImportItemInput.of(png("lost.png"), "lost")));
        var item = controller.batch().items().getFirst();
        assertEquals(ImportPhase.UNKNOWN, item.phase());
        OpKey original = item.currentKey();
        assertEquals(Code.STATE_CONFLICT, controller.submitOne(item, controller.batch(), null)
                .toCompletableFuture().join().problem().code(), "UNKNOWN 不换号重提");

        fixture.next("AssetCommandService.receipt", Injection.NO_RECORD);
        controller.verifyItem(item).toCompletableFuture().join();
        assertEquals(ImportPhase.UNKNOWN, item.phase(), "查无记录保持待核对");
        fixture.next("AssetCommandService.receipt", Injection.READ_FAILURE);
        controller.verifyItem(item).toCompletableFuture().join();
        assertEquals(ImportPhase.UNKNOWN, item.phase(), "读取失败保持待核对");

        var verified = controller.verifyItem(item).toCompletableFuture().join();
        assertEquals(Status.OK, verified.status());
        assertEquals(ImportPhase.SUCCESS, item.phase());
        assertEquals(original, item.receipt().key());
        assertEquals(versions + 1, fixture.inspect(session.project()).versions(), "核对只应用一次版本");
        assertTrue(controller.dirty() == false);

        // Terminal delivery happened once; a second verification cannot acknowledge again.
        assertEquals(Status.FAILED, controller.verifyItem(item).toCompletableFuture().join().status());
        assertEquals(versions + 1, fixture.inspect(session.project()).versions());
        controller.close();
    }

    @Test
    void latePutAfterEarlierDiscardKeepsNewerInputAndNeverRevivesOldDraft() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        DraftId draftId = new DraftId(UUID.randomUUID());
        var drafts = new DraftCoordinator(session, draftId, fixture.drafts(), ui, () -> true, null);
        fixture.next("DraftService.put", Injection.HOLD);
        DraftMark first = drafts.markNewEdit(edit("旧输入"));
        ui.fireAll();
        assertTrue(drafts.putInFlight());
        drafts.markNewEdit(edit("新输入"));
        assertEquals(0, ui.pendingScheduled(), "在途暂存时新输入排队");

        var discarded = drafts.discard(first).toCompletableFuture().join();
        assertEquals(Status.OK, discarded.status());
        assertEquals("新输入", ((TextContent) ((AssetEdit) drafts.latestSnapshot()).content()).text());
        assertTrue(drafts.dirty(), "旧放弃不删除新输入");
        fixture.deliver(draftId.value()); // late put for the retired mark
        assertEquals(2, drafts.sequence());
        assertEquals("新输入", ((TextContent) ((AssetEdit) drafts.latestSnapshot()).content()).text());
        assertTrue(drafts.dirty(), "迟到旧暂存不把新稿标为已完成");
        var stored = drafts.putNow(new DraftMark(draftId, 2), drafts.latestSnapshot())
                .toCompletableFuture().join();
        if (stored.status() != Status.OK) stored = drafts.putNow(new DraftMark(draftId, 2), drafts.latestSnapshot())
                .toCompletableFuture().join();
        assertEquals(Status.OK, stored.status(), String.valueOf(stored.problem()));
        var saved = fixture.drafts().read(new org.panelweft.api.Query(session, UUID.randomUUID()), draftId)
                .toCompletableFuture().join().value().orElseThrow();
        assertEquals(2, saved.head().sequence());
        assertEquals("新输入", ((TextContent) ((AssetEdit) saved.edit()).content()).text());
    }

    @Test
    void failedProjectOpenKeepsOriginalSessionAndRetryWorks() {
        var flow = new ProjectFlowDouble();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var controller = new ProjectEntryController(flow, workbench, ui, null);
        var projectA = info("甲", Path.of("D:/tmp/a"));
        var projectB = info("乙", Path.of("D:/tmp/b"));
        var contextA = context(projectA);
        var contextB = context(projectB);
        flow.currentResult = ProjectFlowDouble.ok(Optional.of(contextA));
        controller.syncCurrent();
        assertEquals(contextA.session(), controller.currentSession());

        flow.openResults.add(ProjectFlowDouble.fail(Code.PERSISTENCE_ERROR));
        var failed = controller.open(projectB.id(), projectB.directory()).toCompletableFuture().join();
        assertEquals(Status.FAILED, failed.status());
        assertEquals(contextA.session(), controller.currentSession(), "打开失败停在原项目");
        assertEquals("甲", controller.currentProjectName());
        assertFalse(controller.openInFlight());
        assertTrue(workbench.opened.isEmpty());

        flow.openResults.add(ProjectFlowDouble.ok(contextB));
        var retried = controller.open(projectB.id(), projectB.directory()).toCompletableFuture().join();
        assertEquals(Status.OK, retried.status());
        assertEquals(contextB.session(), controller.currentSession());
        controller.close();
    }
}

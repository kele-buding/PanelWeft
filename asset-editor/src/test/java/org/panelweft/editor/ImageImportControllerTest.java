package org.panelweft.editor;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.Code;
import org.panelweft.api.Kind;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.editor.model.ImportItemInput;
import org.panelweft.editor.model.ImportItemState;
import org.panelweft.editor.model.ImportPhase;
import org.panelweft.editor.service.ImageImportController;
import org.panelweft.editor.support.CapturingCommands;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.RecordingResources;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;

import static org.junit.jupiter.api.Assertions.*;

class ImageImportControllerTest {
    @TempDir Path tempDir;

    private record Wiring(InMemoryContractFixture fixture, org.panelweft.api.Session session,
                          CapturingCommands commands, RecordingResources resources,
                          ImageImportController controller, ManualUiScheduler ui) { }

    private Wiring wiring() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var commands = new CapturingCommands(fixture.commands());
        var resources = new RecordingResources(fixture.resources());
        var ui = new ManualUiScheduler();
        var controller = new ImageImportController(session, resources, commands, fixture.tasks(),
                fixture.projects(), ui, () -> true, null);
        return new Wiring(fixture, session, commands, resources, controller, ui);
    }

    private Path png(String name) throws Exception {
        Path path = tempDir.resolve(name);
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xFF00FF);
        ImageIO.write(image, "png", path.toFile());
        return path;
    }

    @Test
    void serialBatchPreparesSubmitsAndPausesForFormatConfirmation() throws Exception {
        var w = wiring();
        Path valid = png("ref_01.png");
        Path renamed = tempDir.resolve("renamed.jpg");
        Files.copy(valid, renamed);
        Path fake = tempDir.resolve("fake.png");
        Files.writeString(fake, "not an image");

        Result<org.panelweft.api.Unit> started = w.controller().startBatch(Kind.IMAGE, List.of(
                ImportItemInput.of(valid, "ref_01"),
                new ImportItemInput(renamed, "renamed", "来源", null),
                ImportItemInput.of(fake, "fake")));
        assertEquals(Status.OK, started.status());
        var batch = w.controller().batch();
        assertEquals(3, batch.total());
        ImportItemState first = batch.items().get(0);
        ImportItemState second = batch.items().get(1);
        ImportItemState third = batch.items().get(2);

        assertEquals(ImportPhase.SUCCESS, first.phase());
        assertEquals(ImportPhase.WAITING_FORMAT, second.phase(), "格式差异必须先确认");
        assertEquals(ImportPhase.WAITING, third.phase(), "等待格式确认时不启动下一项");
        assertTrue(batch.running());
        assertEquals(1, w.commands().importWrites.size(), "未确认格式前不提交第二项");
        assertNull(w.commands().importWrites.getFirst().submitted(), "批量导入不携带编辑草稿");
        assertFalse(w.commands().images.getFirst().formatSeen());
        assertNotNull(first.savedRef());

        Result<org.panelweft.api.Unit> confirmed = w.controller().confirmFormat(second);
        assertEquals(Status.OK, confirmed.status());
        assertEquals(ImportPhase.SUCCESS, second.phase());
        assertEquals(ImportPhase.FAILED, third.phase());
        assertTrue(batch.summaryBalanced());
        assertEquals(2, batch.successCount());
        assertEquals(1, batch.failureCount());
        assertEquals(0, batch.pendingCount());
        assertEquals(0, batch.notStartedCount());
        assertFalse(batch.running());
        assertEquals(2, w.commands().importWrites.size());
        assertTrue(w.commands().images.get(1).formatSeen(), "确认差异后 formatSeen 为 true");
        assertNotEquals(w.commands().importWrites.get(0).id(), w.commands().importWrites.get(1).id());
        assertNotEquals(first.savedRef(), second.savedRef());
        assertEquals("fake", third.name());
        assertNotNull(third.problem());
        assertEquals(4, w.fixture().inspect(w.session().project()).versions(), "初态 2 项文本 + 2 项导入素材");
    }

    @Test
    void abandonOnlyReleasesItsOwnPreparationAndCountsAsFailure() throws Exception {
        var w = wiring();
        Path valid = png("one.png");
        Path renamed = tempDir.resolve("two.jpg");
        Files.copy(valid, renamed);
        w.controller().startBatch(Kind.FRAME, List.of(
                ImportItemInput.of(valid, "one"), ImportItemInput.of(renamed, "两个")));
        var batch = w.controller().batch();
        ImportItemState second = batch.items().get(1);
        assertEquals(ImportPhase.WAITING_FORMAT, second.phase());
        int holdsBefore = w.fixture().inspect(w.session().project()).holds();
        assertEquals(Status.OK, w.controller().abandonItem(second).status());
        assertTrue(second.abandoned());
        assertEquals(ImportPhase.FAILED, second.phase());
        assertTrue(second.preparationReleased());
        assertTrue(w.resources().released().contains(second.prepared().preparation()));
        assertFalse(batch.running());
        assertTrue(batch.summaryBalanced());
        assertEquals(1, batch.successCount());
        assertEquals(1, batch.failureCount());
        assertEquals(holdsBefore - 1, w.fixture().inspect(w.session().project()).holds());
        assertEquals(1, w.commands().importWrites.size(), "放弃项不提交");
    }

    @Test
    void cancelRemainingStopsOnlyNotStartedRows() throws Exception {
        var w = wiring();
        Path a = png("a.png");
        Path b = png("b.png");
        Path c = png("c.png");
        Path d = png("d.png");
        w.resources().holdPrepareAtCall(3);
        w.controller().startBatch(Kind.IMAGE, List.of(
                ImportItemInput.of(a, "a"), ImportItemInput.of(b, "b"),
                ImportItemInput.of(c, "c"), ImportItemInput.of(d, "d")));
        var batch = w.controller().batch();
        assertEquals(ImportPhase.SUCCESS, batch.items().get(0).phase());
        assertEquals(ImportPhase.SUCCESS, batch.items().get(1).phase());
        assertEquals(ImportPhase.PREPARING, batch.items().get(2).phase());

        w.controller().cancelRemaining();
        assertEquals(ImportPhase.NOT_STARTED, batch.items().get(3).phase());
        assertEquals(ImportPhase.PREPARING, batch.items().get(2).phase(), "在途项继续收尾");
        assertEquals(3, w.resources().prepareCalls(), "未开始项零 prepare");

        w.resources().releaseHeldPrepare(w.session(), c);
        assertEquals(ImportPhase.SUCCESS, batch.items().get(2).phase());
        assertEquals(ImportPhase.NOT_STARTED, batch.items().get(3).phase());
        assertFalse(batch.running());
        assertTrue(batch.summaryBalanced());
        assertEquals(3, batch.successCount());
        assertEquals(1, batch.notStartedCount());
        assertEquals(3, w.commands().importWrites.size());
        assertEquals(3, w.resources().prepareCalls());
    }

    @Test
    void unknownImportKeepsOriginalKeyAndPreparationUntilVerified() throws Exception {
        var w = wiring();
        Path a = png("lost.png");
        w.fixture().next("AssetCommandService.importImage", Injection.LOST_REPLY);
        w.controller().startBatch(Kind.IMAGE, List.of(ImportItemInput.of(a, "lost")));
        var batch = w.controller().batch();
        ImportItemState item = batch.items().getFirst();
        assertEquals(ImportPhase.UNKNOWN, item.phase());
        assertNotNull(item.currentKey());
        assertNotNull(item.prepared());
        assertFalse(item.preparationReleased(), "待核对项保留准备");
        assertTrue(w.resources().released().isEmpty());
        assertEquals(1, w.commands().importWrites.size());

        // No new key is allowed while unresolved.
        var blocked = w.controller().submitOne(item, batch, null).toCompletableFuture().join();
        assertEquals(Code.STATE_CONFLICT, blocked.problem().code());
        assertEquals(1, w.commands().importWrites.size(), "待核对项不换号重提");

        w.fixture().next("AssetCommandService.receipt", Injection.NO_RECORD);
        w.controller().verifyItem(item).toCompletableFuture().join();
        assertEquals(ImportPhase.UNKNOWN, item.phase(), "查无记录保持待核对");
        w.fixture().next("AssetCommandService.receipt", Injection.READ_FAILURE);
        w.controller().verifyItem(item).toCompletableFuture().join();
        assertEquals(ImportPhase.UNKNOWN, item.phase(), "读取失败保持待核对");

        var verified = w.controller().verifyItem(item).toCompletableFuture().join();
        assertEquals(Status.OK, verified.status());
        assertEquals(ImportPhase.SUCCESS, item.phase());
        assertNotNull(item.savedRef());
        assertEquals(1, w.commands().importWrites.size(), "核对不换号重提");
        assertTrue(batch.summaryBalanced());
        assertTrue(w.fixture().projects().pending(java.util.Optional.of(w.session()))
                .toCompletableFuture().join().value().isEmpty(), "成功后按原键确认交付");
    }

    @Test
    void duplicateNameCheckConfirmsWithNewKeyAndEvidence() throws Exception {
        var w = wiring();
        Path a = png("dup1.png");
        Path b = png("dup2.png");
        w.controller().startBatch(Kind.IMAGE, List.of(
                ImportItemInput.of(a, "同名素材"), ImportItemInput.of(b, "同名素材")));
        var batch = w.controller().batch();
        ImportItemState first = batch.items().get(0);
        ImportItemState second = batch.items().get(1);
        assertEquals(ImportPhase.SUCCESS, first.phase());
        assertEquals(ImportPhase.NEEDS_CONFIRM, second.phase());
        assertEquals(Code.DUPLICATE_NAME, second.problem().code());
        assertNotNull(second.problem().evidence());
        assertTrue(batch.running(), "等待同名确认期间批次暂停");
        assertEquals(2, w.commands().importWrites.size(), "第二项遇到 CHECK 后停在该项，不换号重提");

        var confirmed = w.controller().confirmDuplicate(second).toCompletableFuture().join();
        assertEquals(Status.OK, confirmed.status(), String.valueOf(confirmed.problem()));
        assertEquals(ImportPhase.SUCCESS, second.phase());
        assertEquals(3, w.commands().importWrites.size(), "确认使用新操作号");
        assertNotNull(w.commands().importWrites.get(2).confirmed());
        assertNotEquals(w.commands().importWrites.get(1).id(), w.commands().importWrites.get(2).id());
        assertNotEquals(first.savedRef(), second.savedRef());
        assertTrue(batch.summaryBalanced());
        assertEquals(2, batch.successCount());
    }

    @Test
    void blankNameFailsLocallyWithoutPreparingFile() throws Exception {
        var w = wiring();
        Path a = png("blank.png");
        w.controller().startBatch(Kind.IMAGE, List.of(ImportItemInput.of(a, "   ")));
        var item = w.controller().batch().items().getFirst();
        assertEquals(ImportPhase.FAILED, item.phase());
        assertEquals(Code.INVALID_ARGUMENT, item.problem().code());
        assertEquals("name", item.problem().location());
        assertEquals(0, w.resources().prepareCalls());
        assertEquals(0, w.commands().importWrites.size());
        assertTrue(w.controller().batch().summaryBalanced());
    }

    @Test
    void rejectsEmptySelectionAndSecondRunningBatch() throws Exception {
        var w = wiring();
        assertEquals(Code.INVALID_ARGUMENT, w.controller().startBatch(Kind.IMAGE, List.of()).problem().code());
        Path a = png("run.png");
        w.resources().holdPrepareAtCall(1);
        w.controller().startBatch(Kind.IMAGE, List.of(ImportItemInput.of(a, "held")));
        var second = w.controller().startBatch(Kind.IMAGE, List.of(ImportItemInput.of(a, "again")));
        assertEquals(Status.FAILED, second.status());
        assertEquals(Code.STATE_CONFLICT, second.problem().code());
        w.controller().close();
    }
}

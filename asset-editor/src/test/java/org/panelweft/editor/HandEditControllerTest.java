package org.panelweft.editor;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.Code;
import org.panelweft.api.ImageContent;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Origin;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.Use;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.HandEditController;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.ImageSaveFlowDouble;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.RecordingResources;
import org.panelweft.editor.support.StructuredDraftDouble;
import org.panelweft.testing.InMemoryContractFixture;

import static org.junit.jupiter.api.Assertions.*;

class HandEditControllerTest {
    @TempDir Path tempDir;

    private record Wiring(InMemoryContractFixture fixture, org.panelweft.api.Session session,
                          ImageSaveFlowDouble flow, RecordingResources resources,
                          StructuredDraftDouble drafts, ManualUiScheduler ui,
                          HandEditController controller, Ref frame, Ref base) { }

    private Wiring wiring() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var flow = new ImageSaveFlowDouble(fixture.queries(), fixture.commands());
        var resources = new RecordingResources(fixture.resources());
        var drafts = new StructuredDraftDouble();
        var ui = new ManualUiScheduler();
        Ref frame = flow.seedFrame("甲", new org.panelweft.api.ResourceId(UUID.randomUUID()), 5);
        var controller = new HandEditController(session, resources, flow, flow, drafts,
                fixture.projects(), ui, () -> true, null);
        return new Wiring(fixture, session, flow, resources, drafts, ui, controller, frame, frame);
    }

    private Path png(String name) throws Exception {
        Path path = tempDir.resolve(name);
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xFFAA00);
        ImageIO.write(image, "png", path.toFile());
        return path;
    }

    private void targetAndFile(Wiring w, Path file) {
        Result<org.panelweft.api.Detail> target = w.controller().selectTarget(w.frame().asset(), w.base())
                .toCompletableFuture().join();
        assertEquals(Status.OK, target.status());
        assertEquals("甲", w.controller().state().name());
        assertEquals(5L, w.controller().state().baseLinkRevision());
        Result<org.panelweft.api.PreparedImage> prepared = w.controller().chooseFile(file)
                .toCompletableFuture().join();
        assertEquals(Status.OK, prepared.status(), String.valueOf(prepared.problem()));
        assertEquals(1, w.controller().sequence());
    }

    @Test
    void appendsHandEditedVersionWithNotesAndOptionalReferenceWhileOldVersionStays() throws Exception {
        var w = wiring();
        targetAndFile(w, png("手修.png"));
        Ref reference = EditorTestKit.createText(w.fixture(), w.session(), Kind.CHARACTER, "小安", "描述");
        var added = w.controller().addReference(reference, Use.CHARACTER, "主角")
                .toCompletableFuture().join();
        assertEquals(Status.OK, added.status());
        Link link = added.value();
        assertTrue(w.controller().state().inputs().contains(link));

        w.controller().onNameChanged("  甲 手修  ");
        w.controller().onSourceNoteChanged("   ");
        w.controller().onChangeNoteChanged(" 手动修图 ");
        var saved = w.controller().save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertEquals(2, saved.value().versions().getFirst().versionNumber());
        assertEquals(1, w.flow().saveWrites.size());
        var write = w.flow().saveWrites.getFirst();
        assertNotNull(write.submitted());
        assertNull(write.confirmed());
        var edit = w.flow().saveEdits.getFirst();
        assertEquals(Kind.FRAME, edit.kind());
        assertEquals(w.base(), edit.base());
        assertEquals(5L, edit.baseLinkRevision());
        assertNotNull(edit.preparation(), "直接保存可携带有效准备");
        assertEquals("甲 手修", edit.name());
        assertNull(edit.sourceNote());
        assertEquals("手动修图", edit.changeNote());
        assertEquals(1, edit.inputs().size());

        Ref current = w.flow().currentOf(w.frame().asset());
        assertEquals(current, w.controller().savedRef());
        assertEquals(2, w.controller().state().versionNumber());
        assertEquals(SaveStatus.SAVED, w.controller().saveStatus());
        assertTrue(w.controller().state().preparationReleased());
        assertTrue(w.resources().released().contains(w.controller().state().prepared().preparation()));

        var oldDetail = w.flow().detailOf(w.base());
        assertEquals("甲", oldDetail.name());
        assertEquals(5L, oldDetail.linkRevision());
        assertTrue(oldDetail.effective().isEmpty());
        var newDetail = w.flow().detailOf(current);
        assertEquals("甲 手修", newDetail.name());
        assertEquals(Origin.IMPORTED, newDetail.info().origin());
        assertEquals(edit.content(), newDetail.content());
        assertTrue(newDetail.effective().contains(link));
        assertEquals("手动修图", newDetail.info().changeNote());
        assertNull(newDetail.info().sourceNote());
    }

    @Test
    void unchangedHandEditDoesNotAppendVersionButClearsPreparation() throws Exception {
        Path file = png("same.png");
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var flow = new ImageSaveFlowDouble(fixture.queries(), fixture.commands());
        var resources = new RecordingResources(fixture.resources());
        var drafts = new StructuredDraftDouble();
        var ui = new ManualUiScheduler();
        var preparedBase = fixture.resources().prepare(session, file).toCompletableFuture().join().value();
        Ref frame = flow.seedFrame("甲", preparedBase.image().id(), 5);
        var controller = new HandEditController(session, resources, flow, flow, drafts,
                fixture.projects(), ui, () -> true, null);
        var w = new Wiring(fixture, session, flow, resources, drafts, ui, controller, frame, frame);
        targetAndFile(w, file);
        // The default name equals the base and no fields/references changed.
        var saved = w.controller().save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertFalse(saved.value().changed());
        assertEquals(1, saved.value().versions().getFirst().versionNumber());
        assertEquals(w.base(), w.flow().currentOf(w.frame().asset()));
        assertEquals(1, w.controller().state().versionNumber());
        assertTrue(w.controller().state().unchanged());
        assertTrue(w.controller().state().preparationReleased());
        assertEquals(1, w.resources().released().size());
    }

    @Test
    void versionConflictKeepsLocalInputAndPreparationThenRebaseCreatesNextVersion() throws Exception {
        var w = wiring();
        Path file = png("conflict.png");
        targetAndFile(w, file);
        w.controller().onNameChanged("本地手修");
        w.controller().onChangeNoteChanged("保留我");
        var prepared = w.controller().state().prepared();
        Ref v2 = w.flow().reviseFrame(w.base(), "甲", new org.panelweft.api.ResourceId(UUID.randomUUID()));

        var check = w.controller().save().toCompletableFuture().join();
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.VERSION_CONFLICT, check.problem().code());
        assertNotNull(w.controller().pendingCheck());
        assertEquals(w.base(), check.problem().differences().getFirst().seen());
        assertEquals(v2, check.problem().differences().getFirst().current());
        assertEquals(v2, w.flow().currentOf(w.frame().asset()), "冲突不覆盖当前版");
        assertEquals("本地手修", w.controller().state().name());
        assertEquals(prepared, w.controller().state().prepared());
        assertFalse(w.controller().state().preparationReleased(), "冲突保留准备");

        var rebased = w.controller().rebaseAndSave().toCompletableFuture().join();
        assertEquals(Status.OK, rebased.status(), String.valueOf(rebased.problem()));
        Ref v3 = w.controller().savedRef();
        assertNotEquals(v2, v3);
        assertEquals(3, rebased.value().versions().getFirst().versionNumber());
        assertEquals(v3, w.flow().currentOf(w.frame().asset()));
        assertEquals("本地手修", w.flow().detailOf(v3).name());
        assertEquals("保留我", w.flow().detailOf(v3).info().changeNote());
        assertEquals(prepared.image().id(), ((ImageContent) w.flow().detailOf(v3).content()).resource());
        assertNotNull(w.flow().detailOf(v2), "旧版历史保留");
        assertEquals("甲", w.flow().detailOf(v2).name());
        assertNotEquals(w.flow().saveWrites.get(0).id(), w.flow().saveWrites.get(1).id());
        assertTrue(w.controller().state().preparationReleased());
    }

    @Test
    void unknownSaveBlocksCancelAndReleaseThenVerifiesOriginalKeyOnce() throws Exception {
        var w = wiring();
        targetAndFile(w, png("lost.png"));
        w.controller().onNameChanged("待核对手修");
        w.flow().loseNextReply();
        var lost = w.controller().save().toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, lost.status());
        assertTrue(w.controller().hasPendingUnknown());
        assertEquals(SaveStatus.AWAITING_VERIFY, w.controller().saveStatus());
        assertNull(w.controller().savedRef());
        assertFalse(w.controller().state().preparationReleased());
        var blocked = w.controller().cancelAndRelease().toCompletableFuture().join();
        assertEquals(Status.FAILED, blocked.status());
        assertEquals(Code.STATE_CONFLICT, blocked.problem().code());
        assertTrue(w.resources().released().isEmpty());

        w.flow().failNextReceipt(Code.PENDING);
        var pending = w.controller().verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.OK, pending.status());
        assertTrue(w.controller().hasPendingUnknown(), "查无记录保持待核对");

        var verified = w.controller().verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.OK, verified.status());
        assertFalse(w.controller().hasPendingUnknown());
        assertNotNull(w.controller().savedRef());
        assertEquals(2, w.controller().state().versionNumber());
        assertEquals(1, w.flow().saveWrites.size(), "核对不换号重提");
        assertEquals(SaveStatus.SAVED, w.controller().saveStatus());
        assertTrue(w.controller().state().preparationReleased());
        assertEquals(2, w.controller().state().versionCount());
        assertEquals(2, w.controller().state().currentVersionNumber());
    }

    @Test
    void definiteFailureKeepsPreparedThenCancelReleasesAndRetryUsesNewKey() throws Exception {
        var w = wiring();
        targetAndFile(w, png("rollback.png"));
        w.controller().onNameChanged("先失败");
        w.flow().rollbackNext();
        var failed = w.controller().save().toCompletableFuture().join();
        assertEquals(Status.FAILED, failed.status());
        assertEquals(Code.PERSISTENCE_ERROR, failed.problem().code());
        assertEquals(w.base(), w.flow().currentOf(w.frame().asset()));
        assertNull(w.controller().savedRef());
        assertFalse(w.controller().state().preparationReleased());
        assertEquals("先失败", w.controller().state().name());

        var cancelled = w.controller().cancelAndRelease().toCompletableFuture().join();
        assertEquals(Status.OK, cancelled.status());
        assertTrue(w.controller().state().preparationReleased());
        assertEquals(1, w.resources().released().size());

        var retried = w.controller().save().toCompletableFuture().join();
        assertEquals(Status.OK, retried.status(), String.valueOf(retried.problem()));
        assertEquals(2, w.controller().state().versionNumber());
        assertEquals(2, w.flow().saveWrites.size());
        assertNotEquals(w.flow().saveWrites.get(0).id(), w.flow().saveWrites.get(1).id());
        assertNull(w.flow().saveEdits.get(1).preparation(), "释放后走同稿草稿保护再保存");
    }

    @Test
    void formatMismatchMustBeConfirmedBeforeSaving() throws Exception {
        var w = wiring();
        Path png = png("really.png");
        Path mislabeled = tempDir.resolve("renamed.jpg");
        Files.copy(png, mislabeled);
        assertEquals(Status.OK, w.controller().selectTarget(w.frame().asset(), w.base())
                .toCompletableFuture().join().status());
        var prepared = w.controller().chooseFile(mislabeled).toCompletableFuture().join();
        assertEquals(Status.OK, prepared.status());
        assertTrue(prepared.value().extensionMismatch());
        assertTrue(w.controller().needsFormatConfirmation());
        var blocked = w.controller().save().toCompletableFuture().join();
        assertEquals(Status.FAILED, blocked.status());
        assertEquals(Code.INVALID_ARGUMENT, blocked.problem().code());
        assertTrue(w.flow().saveWrites.isEmpty(), "未确认格式差异时零提交");
        w.controller().confirmFormat();
        assertFalse(w.controller().needsFormatConfirmation());
        var saved = w.controller().save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status());
    }

    @Test
    void restoredDraftWithoutPreparationStagesSameDraftMarkBeforeSave() throws Exception {
        var w = wiring();
        targetAndFile(w, png("restore.png"));
        w.controller().onNameChanged("恢复手修");
        w.ui().fireAll();
        assertNotNull(w.drafts().stored(w.controller().draftId()));
        var draftId = w.controller().draftId();
        var savedResource = w.controller().state().contentResource();
        w.controller().close();

        var restored = HandEditController.openDraft(w.session(), draftId, w.resources(), w.flow(), w.flow(),
                w.drafts(), w.fixture().projects(), w.ui(), () -> true, null);
        restored.loading().toCompletableFuture().join();
        assertTrue(restored.state().baseLoaded());
        assertNull(restored.state().prepared(), "恢复草稿无活动准备");
        assertTrue(restored.state().preparationReleased());
        assertEquals("恢复手修", restored.state().name());
        assertEquals(savedResource, restored.state().contentResource());
        assertTrue(restored.dirty());
        assertEquals(w.base(), restored.state().base());

        var saved = restored.save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertEquals(2, restored.state().versionNumber());
        assertEquals(savedResource, ((ImageContent) w.flow().detailOf(restored.savedRef()).content()).resource());
        var edit = w.flow().saveEdits.getLast();
        assertNull(edit.preparation());
        assertEquals(restored.draftId(), w.flow().saveWrites.getLast().submitted().draft());
    }
}

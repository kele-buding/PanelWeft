package org.panelweft.editor;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.panelweft.api.Action;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.Kind;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Query;
import org.panelweft.api.Status;
import org.panelweft.api.TextContent;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.editor.support.DelayedSaveDouble;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;

import static org.junit.jupiter.api.Assertions.*;

class SaveCoordinatorTest {
    private static SettingsEditorController newCharacter(InMemoryContractFixture fixture,
                                                        org.panelweft.api.Session session,
                                                        ManualUiScheduler ui,
                                                        org.panelweft.api.AssetCommandService commands) {
        return EditorTestKit.newSettings(fixture, session, Kind.CHARACTER, new DraftId(UUID.randomUUID()),
                commands, ui, () -> true, null);
    }

    @Test
    void lostReplyBecomesUnknownAndOnlyLooksUpTheOriginalKey() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = newCharacter(fixture, session, ui, fixture.commands());
        controller.onNameChanged("小安");
        controller.onDescriptionChanged("圆形");

        fixture.next("AssetCommandService.save", Injection.LOST_REPLY);
        var first = controller.save().toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, first.status());
        assertTrue(controller.hasPendingUnknown());
        assertEquals(SaveStatus.AWAITING_VERIFY, controller.saveStatus());
        assertTrue(controller.dirty());
        assertEquals(3, fixture.inspect(session.project()).versions(), "服务端实际已提交一版");
        assertEquals(1, fixture.inspect(session.project()).successReceipts());

        // Every save entry is blocked while the original key is unresolved: no new operation.
        var second = controller.save().toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, second.status());
        assertEquals(Code.PENDING, second.problem().code());
        assertEquals(1, fixture.inspect(session.project()).successReceipts());
        assertEquals(3, fixture.inspect(session.project()).versions());
        assertEquals(1, fixture.projects().pending(Optional.of(session)).toCompletableFuture().join().value().size());

        // Outer OK + inner PENDING (NO_RECORD) keeps waiting without acknowledging.
        fixture.next("AssetCommandService.receipt", Injection.NO_RECORD);
        var noRecord = controller.verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.OK, noRecord.status());
        assertEquals(Status.UNKNOWN, noRecord.value().outcome().status());
        assertTrue(controller.hasPendingUnknown());
        assertEquals(1, fixture.projects().pending(Optional.of(session)).toCompletableFuture().join().value().size());

        // Outer failure keeps waiting too.
        fixture.next("AssetCommandService.receipt", Injection.READ_FAILURE);
        var readFailure = controller.verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.FAILED, readFailure.status());
        assertTrue(controller.hasPendingUnknown());
        assertEquals(1, fixture.projects().pending(Optional.of(session)).toCompletableFuture().join().value().size());

        // Original key returns OK: apply once, acknowledge, clean the editor.
        var lookup = controller.verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.OK, lookup.status());
        assertEquals(Status.OK, lookup.value().outcome().status());
        assertFalse(controller.hasPendingUnknown());
        assertFalse(controller.dirty());
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
        assertEquals(3, fixture.inspect(session.project()).versions());
        assertEquals(1, fixture.inspect(session.project()).successReceipts());
        assertTrue(fixture.projects().pending(Optional.of(session)).toCompletableFuture().join().value().isEmpty(),
                "终态落实后才确认交付");
        assertEquals(1, controller.state().versionNumber());
        assertEquals("小安", controller.state().name());

        // Verifying again does not apply or write anything.
        var again = controller.verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.FAILED, again.status());
        assertEquals(Code.STATE_CONFLICT, again.problem().code());
        assertEquals(3, fixture.inspect(session.project()).versions());
    }

    @Test
    void rollbackKeepsInputAndRetryUsesNewOperationId() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = newCharacter(fixture, session, ui, fixture.commands());
        controller.onNameChanged("小安");
        controller.onDescriptionChanged("圆形");

        fixture.next("AssetCommandService.save", Injection.ROLLBACK);
        var failed = controller.save().toCompletableFuture().join();
        assertEquals(Status.FAILED, failed.status());
        assertEquals(Code.PERSISTENCE_ERROR, failed.problem().code());
        assertEquals(2, fixture.inspect(session.project()).versions(), "确定失败不新增版本");
        assertTrue(controller.dirty());
        assertEquals("小安", controller.state().name());
        assertEquals("圆形", controller.state().description());
        assertEquals(SaveStatus.FAILED, controller.saveStatus());
        assertFalse(controller.hasPendingUnknown());
        assertTrue(fixture.projects().pending(Optional.of(session)).toCompletableFuture().join().value().isEmpty(),
                "确定失败经原问题核对后确认交付");

        var ok = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, ok.status());
        assertEquals(3, fixture.inspect(session.project()).versions());
        assertEquals(1, fixture.inspect(session.project()).successReceipts());
        assertFalse(controller.dirty());
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
        assertEquals(1, controller.state().versionNumber());
    }

    @Test
    void doubleClickSaveSharesOneFutureAndRebindsNewerInput() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var delayed = new DelayedSaveDouble(fixture.commands());
        var controller = newCharacter(fixture, session, ui, delayed);
        controller.onNameChanged("小安");
        controller.onDescriptionChanged("圆形");

        delayed.holdNextSave();
        var first = controller.save();
        assertEquals(SaveStatus.SAVING, controller.saveStatus());
        assertEquals(1, delayed.heldCount());
        var second = controller.save();
        assertSame(first, second, "同次双击复用同一 future");
        assertEquals(1, delayed.heldCount(), "同次双击只提交一次");
        assertEquals(1, delayed.writes.size());

        // Type sequence 9 while sequence 8 is saving.
        controller.onDescriptionChanged("菱形");
        assertEquals(3, controller.sequence());
        assertTrue(controller.dirty());
        assertEquals(0, ui.pendingScheduled(), "正式保存在途时暂停新暂存");
        assertEquals(SaveStatus.SAVING, controller.saveStatus());

        delayed.releaseNext();
        var result = first.toCompletableFuture().join();
        assertEquals(Status.OK, result.status());
        assertEquals(3, fixture.inspect(session.project()).versions(), "只新增一版");
        assertEquals(1, fixture.inspect(session.project()).successReceipts());
        var saved = result.value().versions().getFirst().saved();
        assertEquals(saved, controller.base());
        assertEquals(1, controller.state().versionNumber());
        assertTrue(controller.dirty(), "输入 9 改绑后仍脏");
        assertEquals(SaveStatus.DIRTY, controller.saveStatus());
        assertEquals(1, ui.pendingScheduled());

        // Autosave of the newer input uses the rebound base (v1), not the old base.
        ui.fireAll();
        var stored = fixture.drafts().read(new Query(session, UUID.randomUUID()), controller.draftId())
                .toCompletableFuture().join().value().orElseThrow();
        assertEquals(3, stored.head().sequence());
        assertEquals(saved, stored.head().base());
        assertEquals("菱形", ((TextContent) ((AssetEdit) stored.edit()).content()).text());
        assertTrue(controller.dirty(), "草稿已暂存但尚未正式保存");
        assertEquals(SaveStatus.DRAFT_SAVED, controller.drafts().status());

        var next = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, next.status());
        assertEquals(4, fixture.inspect(session.project()).versions());
        assertEquals(2, controller.state().versionNumber());
        assertEquals(2, controller.state().currentVersionNumber());
        assertFalse(controller.dirty());
    }

    @Test
    void inFlightPutBeforeSaveIsDiscardedWhenSaveRetiresIt() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = newCharacter(fixture, session, ui, fixture.commands());
        controller.onNameChanged("小安");
        controller.onDescriptionChanged("圆形");
        fixture.next("DraftService.put", Injection.HOLD);
        ui.fireAll(); // seq2 draft put is held
        assertTrue(controller.drafts().putInFlight());

        controller.onDescriptionChanged("菱形"); // seq3 while seq2 put is still in flight
        var saved = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status());
        assertEquals(3, fixture.inspect(session.project()).versions());
        assertFalse(controller.dirty());
        assertEquals(SaveStatus.SAVED, controller.saveStatus());

        fixture.deliver(controller.draftId().value()); // late seq2 put hits the retired mark
        assertFalse(controller.dirty());
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
        assertEquals(0, ui.pendingScheduled(), "迟到失败不重新排队");
        assertTrue(fixture.drafts().read(new Query(session, UUID.randomUUID()), controller.draftId())
                .toCompletableFuture().join().value().isEmpty());
        assertEquals(3, fixture.inspect(session.project()).versions());
    }

    @Test
    void reopenRecoversPendingSuccessExactlyOnce() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = newCharacter(fixture, session, ui, fixture.commands());
        controller.onNameChanged("小安");
        controller.onDescriptionChanged("圆形");
        fixture.next("AssetCommandService.save", Injection.LOST_REPLY);
        var lost = controller.save().toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, lost.status());
        assertEquals(3, fixture.inspect(session.project()).versions());

        var pending = fixture.projects().pending(Optional.of(session)).toCompletableFuture().join().value();
        assertEquals(1, pending.size());
        PendingOperation operation = pending.getFirst();
        assertEquals(Action.SAVE_ASSET, operation.key().action());
        assertEquals(controller.draftId(), operation.submitted().draft());
        var session2 = fixture.reopen(session.project());
        assertEquals(1, fixture.projects().pending(Optional.of(session2)).toCompletableFuture().join().value().size());
        var recovered = EditorTestKit.forRecovery(fixture, session2, operation.submitted().draft(),
                fixture.commands(), ui, () -> true, null);
        var lookup = recovered.recover(operation).toCompletableFuture().join();
        assertEquals(Status.OK, lookup.status());
        assertEquals(Status.OK, lookup.value().outcome().status());
        assertEquals("小安", recovered.state().name());
        assertEquals("圆形", recovered.state().description());
        assertEquals(1, recovered.state().versionNumber());
        assertEquals(1, recovered.state().currentVersionNumber());
        assertFalse(recovered.dirty());
        assertEquals(SaveStatus.SAVED, recovered.saveStatus());
        assertEquals(3, fixture.inspect(session.project()).versions(), "重开核对不重复建版");
        assertTrue(fixture.projects().pending(Optional.of(session2)).toCompletableFuture().join().value().isEmpty());
        assertTrue(fixture.events(session2).isEmpty(), "重开核对不产生重复成功事件");

        // Replaying the recovery again applies nothing new.
        recovered.recover(operation).toCompletableFuture().join();
        assertEquals(3, fixture.inspect(session.project()).versions());
        assertEquals(1, fixture.inspect(session.project()).successReceipts());
        assertFalse(recovered.dirty());
    }

    @Test
    void reopenedDuplicateCheckCanBeConfirmedWithOriginalEvidence() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = newCharacter(fixture, session, ui, fixture.commands());
        controller.onNameChanged("林遥");
        controller.onDescriptionChanged("另一个描述");
        ui.fireAll(); // draft seq 2 is staged and remains after CHECK
        var check = controller.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.DUPLICATE_NAME, check.problem().code());
        var draftId = controller.draftId();
        assertEquals(2, fixture.inspect(session.project()).versions());
        // Simulate a crash before the CHECK delivery was acknowledged: the operation and draft remain.
        var operation = new PendingOperation(
                new org.panelweft.api.OpKey(session.project(), Action.SAVE_ASSET, check.problem().evidence().prior()),
                new org.panelweft.api.DraftMark(draftId, 2), null, null, null, null, null, null,
                Status.CHECK, java.time.Instant.now());

        var session2 = fixture.reopen(session.project());
        var restored = EditorTestKit.openDraft(fixture, session2, draftId, fixture.commands(),
                ui, () -> true, null);
        restored.loading().toCompletableFuture().join();
        assertEquals("林遥", restored.state().name());
        assertEquals(2, restored.sequence());

        var lookup = restored.recover(operation).toCompletableFuture().join();
        assertEquals(Status.OK, lookup.status());
        assertEquals(Status.CHECK, lookup.value().outcome().status());
        assertNotNull(restored.pendingCheck(), "恢复的内层 CHECK 重新进入核对界面");
        assertEquals(2, fixture.inspect(session.project()).versions(), "CHECK 不写入新版本");

        var confirmed = restored.confirmDuplicate().toCompletableFuture().join();
        assertEquals(Status.OK, confirmed.status());
        assertEquals(3, fixture.inspect(session.project()).versions());
        assertNotEquals(operation.asset(), restored.assetId());
        assertFalse(restored.dirty());
        assertTrue(fixture.projects().pending(Optional.of(session2)).toCompletableFuture().join().value().isEmpty());
    }
}

package org.panelweft.editor;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.Kind;
import org.panelweft.api.Query;
import org.panelweft.api.TextContent;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.DraftCoordinator;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;

import static org.junit.jupiter.api.Assertions.*;

class DraftCoordinatorTest {
    private static AssetEdit edit(String name, String text) {
        return new AssetEdit(Kind.CHARACTER, null, null, name, new TextContent(text, "", ""),
                List.of(), null, null, null);
    }

    @Test
    void editThenAutosaveTickPutsDraftAndMarksDraftSaved() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var draftId = new DraftId(UUID.randomUUID());
        var drafts = new DraftCoordinator(session, draftId, fixture.drafts(), ui, () -> true, null);
        DraftMark mark = drafts.markNewEdit(edit("小安", "描述"));
        assertEquals(1, mark.sequence());
        assertTrue(drafts.dirty());
        assertEquals(1, ui.pendingScheduled());
        ui.fireAll();
        assertTrue(drafts.dirty(), "草稿已暂存仍相对正式版本未保存");
        assertEquals(SaveStatus.DRAFT_SAVED, drafts.status());
        assertEquals(1, drafts.lastAckedSequence());
        var stored = fixture.drafts().read(new Query(session, UUID.randomUUID()), draftId)
                .toCompletableFuture().join().value();
        assertTrue(stored.isPresent());
        assertEquals(1, stored.get().head().sequence());
        assertEquals("小安", ((AssetEdit) stored.get().edit()).name());
    }

    @Test
    void restoredDraftIsStillDirtyUntilFormalSave() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var draftId = new DraftId(UUID.randomUUID());
        var first = new DraftCoordinator(session, draftId, fixture.drafts(), ui, () -> true, null);
        first.markNewEdit(edit("小安", "描述"));
        ui.fireAll();

        var restored = new DraftCoordinator(session, draftId, fixture.drafts(), ui, () -> true, null);
        var read = restored.restore().toCompletableFuture().join();
        assertEquals(org.panelweft.api.Status.OK, read.status());
        assertTrue(read.value().isPresent());
        restored.adoptRestored(read.value().get());
        assertTrue(restored.dirty());
        assertEquals(SaveStatus.DIRTY, restored.status());
        assertEquals(1, restored.sequence());
        assertEquals(1, restored.lastAckedSequence());
    }

    @Test
    void latePutResultDoesNotOverwriteNewerState() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var draftId = new DraftId(UUID.randomUUID());
        var drafts = new DraftCoordinator(session, draftId, fixture.drafts(), ui, () -> true, null);
        fixture.next("DraftService.put", Injection.HOLD);
        drafts.markNewEdit(edit("小安", "第一稿"));
        ui.fireAll();
        assertTrue(drafts.putInFlight());
        assertEquals(0, ui.pendingScheduled(), "暂存在途时新编辑排队而不并发");

        drafts.markNewEdit(edit("小安", "第二稿"));
        assertEquals(0, ui.pendingScheduled());
        fixture.deliver(draftId.value());
        assertEquals(1, drafts.lastAckedSequence());
        assertEquals(2, drafts.sequence());
        assertTrue(drafts.dirty(), "旧的 seq1 回执不能把 seq2 标成干净");
        assertEquals(SaveStatus.DIRTY, drafts.status());
        assertEquals(1, ui.pendingScheduled());

        ui.fireAll();
        assertEquals(2, drafts.lastAckedSequence());
        assertTrue(drafts.dirty());
        assertEquals(SaveStatus.DRAFT_SAVED, drafts.status());
        var stored = fixture.drafts().read(new Query(session, UUID.randomUUID()), draftId)
                .toCompletableFuture().join().value().orElseThrow();
        assertEquals(2, stored.head().sequence());
        assertEquals("第二稿", ((TextContent) ((AssetEdit) stored.edit()).content()).text());
    }

    @Test
    void lateOlderPutAfterDiscardDoesNotReviveDraft() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var draftId = new DraftId(UUID.randomUUID());
        var drafts = new DraftCoordinator(session, draftId, fixture.drafts(), ui, () -> true, null);
        fixture.next("DraftService.put", Injection.HOLD);
        DraftMark mark = drafts.markNewEdit(edit("小安", "第一稿"));
        ui.fireAll();
        var discarded = drafts.discard(mark).toCompletableFuture().join();
        assertEquals(org.panelweft.api.Status.OK, discarded.status());
        assertFalse(drafts.dirty());
        assertEquals(SaveStatus.CLEAN, drafts.status());

        fixture.deliver(draftId.value()); // late put hits a retired mark -> STATE_CONFLICT
        assertFalse(drafts.dirty());
        assertEquals(SaveStatus.CLEAN, drafts.status());
        assertTrue(fixture.drafts().read(new Query(session, UUID.randomUUID()), draftId)
                .toCompletableFuture().join().value().isEmpty());
        assertEquals(0, ui.pendingScheduled());
    }

    @Test
    void discardThroughEarlierSequenceKeepsNewerDraft() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var draftId = new DraftId(UUID.randomUUID());
        var drafts = new DraftCoordinator(session, draftId, fixture.drafts(), ui, () -> true, null);
        drafts.markNewEdit(edit("小安", "第一稿"));
        drafts.markNewEdit(edit("小安", "第二稿"));
        ui.fireAll();
        var result = drafts.discard(new DraftMark(draftId, 1)).toCompletableFuture().join();
        assertEquals(org.panelweft.api.Status.OK, result.status());
        assertTrue(drafts.dirty());
        assertEquals(2, drafts.sequence());
        var stored = fixture.drafts().read(new Query(session, UUID.randomUUID()), draftId)
                .toCompletableFuture().join().value();
        assertTrue(stored.isPresent());
        assertEquals(2, stored.get().head().sequence());
    }

    @Test
    void closedCoordinatorIgnoresLatePutResult() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var draftId = new DraftId(UUID.randomUUID());
        var drafts = new DraftCoordinator(session, draftId, fixture.drafts(), ui, () -> true, null);
        fixture.next("DraftService.put", Injection.HOLD);
        drafts.markNewEdit(edit("小安", "第一稿"));
        ui.fireAll();
        drafts.close();
        fixture.deliver(draftId.value());
        assertTrue(drafts.dirty());
        assertEquals(0, ui.pendingScheduled());
        assertTrue(drafts.closed());
    }

    @Test
    void inFlightPutQueuesOnlyLatestEdit() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var draftId = new DraftId(UUID.randomUUID());
        var drafts = new DraftCoordinator(session, draftId, fixture.drafts(), ui, () -> true, null);
        fixture.next("DraftService.put", Injection.HOLD);
        drafts.markNewEdit(edit("小安", "一"));
        ui.fireAll();
        drafts.markNewEdit(edit("小安", "二"));
        drafts.markNewEdit(edit("小安", "三"));
        assertEquals(0, ui.pendingScheduled());
        fixture.deliver(draftId.value());
        assertEquals(1, ui.pendingScheduled());
        ui.fireAll();
        var stored = fixture.drafts().read(new Query(session, UUID.randomUUID()), draftId)
                .toCompletableFuture().join().value().orElseThrow();
        assertEquals(3, stored.head().sequence());
        assertEquals("三", ((TextContent) ((AssetEdit) stored.edit()).content()).text());
        assertEquals(3, drafts.lastAckedSequence());
    }
}

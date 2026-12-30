package org.panelweft.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.panelweft.api.*;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.editor.support.DelayedSaveDouble;
import org.panelweft.editor.support.QueuedUiScheduler;
import org.panelweft.editor.support.ToggleFailProjects;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;

import static org.junit.jupiter.api.Assertions.*;

/** A18-01. Freeze the service boundary, edit, then deliver the old result from a worker. */
class DraftRebindReviewTest {
    private final InMemoryContractFixture fixture = new InMemoryContractFixture();
    private final Session session = fixture.reset();
    private final QueuedUiScheduler ui = new QueuedUiScheduler();
    private final GatedDrafts drafts = new GatedDrafts();
    private final DelayedSaveDouble commands = new DelayedSaveDouble(fixture.commands());
    private final ToggleFailProjects projects = new ToggleFailProjects(fixture.projects());
    private final AtomicInteger notifications = new AtomicInteger();
    private final SettingsEditorController editor = newEditor();

    private SettingsEditorController newEditor() {
        return SettingsEditorController.newDraft(session, Kind.CHARACTER, new DraftId(UUID.randomUUID()),
                fixture.queries(), drafts, commands, projects, ui, () -> true, notifications::incrementAndGet);
    }

    @BeforeEach
    void typeEightEdits() {
        editor.onNameChanged("小安");
        for (int i = 2; i <= 8; i++) editor.onDescriptionChanged("输入" + i);
        assertEquals(8, editor.sequence());
    }

    private CompletableFuture<Result<Receipt>> saveEightThenTypeNine() {
        commands.holdNextSave();
        var saved = editor.save().toCompletableFuture();
        editor.onDescriptionChanged("输入9");
        commands.releaseNext();
        ui.drain();
        assertEquals(8, commands.writes.getFirst().submitted().sequence());
        assertEquals(9, editor.sequence());
        assertTrue(editor.dirty());
        return saved;
    }

    private void loseReplyThenStageNine() {
        fixture.next("AssetCommandService.save", Injection.LOST_REPLY);
        var saved = editor.save().toCompletableFuture();
        ui.drain();
        assertEquals(Status.UNKNOWN, saved.getNow(null).status());
        editor.onDescriptionChanged("输入9");
        ui.fireTimers();
        assertEquals(9, drafts.putMarks.getFirst().sequence());
        assertTrue(editor.hasPendingUnknown());
    }

    private void release(CompletableFuture<Void> gate) {
        QueuedUiScheduler.awaitBackground(() -> gate.complete(null));
        ui.drain();
    }

    private void assertLatestIsTen() {
        assertNotNull(editor.base());
        assertEquals(10, editor.sequence(), "新编辑已分配序号，不得再递增以重排旧快照");
        assertEquals("输入10", editor.state().description());
        assertTrue(editor.dirty());
        assertEquals(SaveStatus.DIRTY, editor.saveStatus());
        assertEquals(SaveStatus.DRAFT_SAVED, editor.drafts().status());
        assertFalse(editor.hasPendingUnknown());
        assertEquals(1, commands.writes.size());
        assertEquals(1, projects.ackCalls);
        var stored = fixture.drafts().read(new Query(session, UUID.randomUUID()), editor.draftId())
                .toCompletableFuture().getNow(null).value().orElseThrow();
        assertEquals(10, stored.head().sequence());
        assertEquals(editor.base(), stored.head().base());
        assertEquals(editor.drafts().latestSnapshot(), stored.edit());
        var asset = (AssetEdit) stored.edit();
        assertEquals(editor.state().baseLinkRevision(), asset.baseLinkRevision());
        assertEquals("输入10", ((TextContent) asset.content()).text());
        assertEquals(0, ui.pendingTimers());
        assertFalse(editor.drafts().putInFlight());
    }

    @Test
    void readForNineCannotWriteItsContentUnderTen() {
        drafts.readGate = new CompletableFuture<>();
        var saved = saveEightThenTypeNine();
        assertFalse(saved.isDone());
        assertEquals(1, drafts.readCalls);
        editor.onDescriptionChanged("输入10");
        QueuedUiScheduler.awaitBackground(() -> drafts.readGate.complete(null));
        assertTrue(drafts.putMarks.isEmpty(), "后台读完仍要等待 UI 交付");
        ui.drain();
        assertEquals(Status.OK, saved.getNow(null).status());
        assertEquals(List.of(new DraftMark(editor.draftId(), 10)), drafts.putMarks);
        assertLatestIsTen();
    }

    @Test
    void inputDuringStaleDiscardKeepsItsOwnMarkAndSnapshot() {
        loseReplyThenStageNine();
        drafts.discardGate = new CompletableFuture<>();
        editor.verifyUnknown();
        ui.drain();
        assertEquals(List.of(new DraftMark(editor.draftId(), 9)), drafts.discardMarks);
        editor.onDescriptionChanged("输入10");
        assertTrue(editor.dirty());
        assertEquals(0, projects.ackCalls);
        release(drafts.discardGate);
        assertLatestIsTen();
    }

    @Test
    void reboundPutSerializesLaterInputBeforeDelivery() {
        drafts.putGate = new CompletableFuture<>();
        var saved = saveEightThenTypeNine();
        assertFalse(saved.isDone());
        editor.onDescriptionChanged("输入10");
        ui.fireTimers();
        assertEquals(1, drafts.putMarks.size());
        assertTrue(editor.drafts().putInFlight());
        assertEquals(0, projects.ackCalls);
        release(drafts.putGate);
        assertEquals(2, drafts.putMarks.size());
        assertEquals(9, drafts.putMarks.getFirst().sequence());
        assertLatestIsTen();
    }

    @Test
    void failedSupersededPutStillDrainsTenWithoutRetryingNine() {
        drafts.putGate = new CompletableFuture<>();
        drafts.failNextPut = true;
        var saved = saveEightThenTypeNine();
        assertFalse(saved.isDone());
        editor.onDescriptionChanged("输入10");
        release(drafts.putGate);
        assertEquals(List.of(9L, 10L), drafts.putMarks.stream().map(DraftMark::sequence).toList());
        assertLatestIsTen();
    }

    @Test
    void unknownVerificationWaitsForOldPutThenUsesTheNewestEdit() {
        drafts.putGate = new CompletableFuture<>();
        loseReplyThenStageNine();
        editor.verifyUnknown();
        ui.drain();
        assertEquals(0, drafts.readCalls, "旧基准暂存未交付前不并发改绑");
        assertNotNull(editor.base());
        editor.onDescriptionChanged("输入10");
        ui.fireTimers();
        assertEquals(1, drafts.putMarks.size());
        assertEquals(0, projects.ackCalls);
        release(drafts.putGate);
        assertLatestIsTen();
    }

    @Test
    void failedRestageRetainsInputAndRetriesOnlyTheOriginalReceipt() {
        drafts.failNextPut = true;
        var saved = saveEightThenTypeNine();
        assertEquals(Status.UNKNOWN, saved.getNow(null).status());
        assertTrue(editor.hasPendingUnknown());
        assertFalse(editor.canSave());
        assertNotNull(editor.draftProblem());
        assertEquals(0, projects.ackCalls);
        assertEquals(0, ui.pendingTimers());
        assertEquals("输入9", editor.state().description());
        editor.onDescriptionChanged("输入10");
        editor.verifyUnknown();
        ui.drain();
        assertLatestIsTen();
    }

    @Test
    void unknownDiscardCannotClearTheLatestLocalEditOrAcknowledge() {
        loseReplyThenStageNine();
        drafts.throwOnDiscard = true;
        editor.verifyUnknown();
        ui.drain();
        assertTrue(editor.dirty());
        assertTrue(editor.hasPendingUnknown());
        assertEquals(0, projects.ackCalls);
        assertEquals("输入9", editor.state().description());
        drafts.throwOnDiscard = false;
        editor.verifyUnknown();
        ui.drain();
        assertFalse(editor.hasPendingUnknown());
        assertEquals(1, projects.ackCalls);
        assertEquals(1, commands.writes.size());
        assertTrue(editor.dirty());
    }

    @Test
    void closedEditorDropsTheLateReadWithoutTouchingTheNextEditor() {
        drafts.readGate = new CompletableFuture<>();
        saveEightThenTypeNine();
        editor.close();
        var next = newEditor();
        next.onNameChanged("新页");
        int before = notifications.get();
        release(drafts.readGate);
        assertEquals(before, notifications.get());
        assertEquals("新页", next.state().name());
        assertEquals(1, next.sequence());
        assertNull(next.base());
        assertTrue(next.dirty());
        assertTrue(drafts.putMarks.isEmpty());
        assertEquals(0, projects.ackCalls);
        next.close();
    }

    @Test
    void unknownPutReadBackCannotOvertakeANewerEdit() {
        drafts.throwOnPut = true;
        drafts.readGate = new CompletableFuture<>();
        ui.fireTimers();
        assertTrue(editor.drafts().putInFlight());
        editor.onDescriptionChanged("输入9");
        ui.fireTimers();
        assertEquals(1, drafts.putMarks.size());
        drafts.throwOnPut = false;
        release(drafts.readGate);
        ui.fireTimers();
        assertEquals(9, editor.drafts().lastAckedSequence());
        assertEquals(2, drafts.putMarks.size());
        assertTrue(editor.dirty());
        assertNull(editor.draftProblem());
    }

    @ParameterizedTest
    @CsvSource({"9,9", "9,10", "10,9"})
    void unrecognizedStoredEditsAreNotRetiredOrOverwritten(long storedSeq, long localSeq) {
        commands.holdNextSave();
        var result = editor.save().toCompletableFuture();
        editor.onDescriptionChanged("输入9");
        if (localSeq == 10) editor.onDescriptionChanged("输入10");
        Edit foreign = new AssetEdit(Kind.CHARACTER, null, null, "小安", new TextContent("另一处的输入", "", ""),
                List.of(), null, null, null);
        assertEquals(Status.OK, fixture.drafts().put(session, new DraftMark(editor.draftId(), storedSeq), foreign)
                .toCompletableFuture().getNow(null).status());
        commands.releaseNext();
        ui.drain();
        assertEquals(Status.UNKNOWN, result.getNow(null).status());
        assertTrue(editor.hasPendingUnknown());
        assertTrue(editor.dirty());
        assertTrue(editor.draftConflict());
        assertEquals("输入" + localSeq, editor.state().description());
        assertTrue(drafts.discardMarks.isEmpty());
        assertTrue(drafts.putMarks.isEmpty());
        assertEquals(0, projects.ackCalls);
    }

    @Test
    void identicalReboundAtTheSameMarkIsReused() {
        commands.holdNextSave();
        var result = editor.save().toCompletableFuture();
        editor.onDescriptionChanged("输入9");
        assertEquals(Status.OK, fixture.drafts().put(session, new DraftMark(editor.draftId(), 9),
                editor.drafts().latestSnapshot()).toCompletableFuture().getNow(null).status());
        commands.releaseNext();
        ui.drain();
        assertEquals(Status.OK, result.getNow(null).status());
        assertTrue(editor.dirty());
        assertEquals(9, editor.sequence());
        assertEquals(editor.base(), editor.drafts().lastHead().base());
        assertEquals(SaveStatus.DRAFT_SAVED, editor.drafts().status());
        assertTrue(drafts.discardMarks.isEmpty());
        assertTrue(drafts.putMarks.isEmpty());
        assertEquals(1, projects.ackCalls);
        assertEquals(0, ui.pendingTimers());
    }

    private final class GatedDrafts implements DraftService {
        private CompletableFuture<Void> readGate = CompletableFuture.completedFuture(null);
        private CompletableFuture<Void> discardGate = CompletableFuture.completedFuture(null);
        private CompletableFuture<Void> putGate = CompletableFuture.completedFuture(null);
        private final List<DraftMark> putMarks = new ArrayList<>();
        private final List<DraftMark> discardMarks = new ArrayList<>();
        private boolean failNextPut;
        private boolean throwOnPut;
        private boolean throwOnDiscard;
        private int readCalls;

        @Override
        public CompletionStage<Result<Batch<DraftHead>>> list(Window window, AssetId asset) {
            return fixture.drafts().list(window, asset);
        }

        @Override
        public CompletionStage<Result<Optional<Draft>>> read(Query query, DraftId id) {
            readCalls++;
            return fixture.drafts().read(query, id).thenCombine(readGate, (read, ignored) -> read);
        }

        @Override
        public CompletionStage<Result<DraftHead>> put(Session session, DraftMark mark, Edit edit) {
            putMarks.add(mark);
            if (throwOnPut) throw new IllegalStateException("暂存派发状态未知");
            if (failNextPut) {
                failNextPut = false;
                return putGate.thenApply(ignored -> EditorResults.failed(Code.PERSISTENCE_ERROR));
            }
            return putGate.thenCompose(ignored -> fixture.drafts().put(session, mark, edit));
        }

        @Override
        public CompletionStage<Result<Unit>> discard(Session session, DraftMark through) {
            discardMarks.add(through);
            if (throwOnDiscard) throw new IllegalStateException("放弃派发状态未知");
            return discardGate.thenCompose(ignored -> fixture.drafts().discard(session, through));
        }
    }
}

package org.panelweft.editor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.NovelEditorController;
import org.panelweft.editor.support.DelayedDetailQueries;
import org.panelweft.editor.support.ProjectFlowDouble;
import org.panelweft.editor.support.QueuedUiScheduler;
import org.panelweft.editor.support.RecordingWorkbench;
import org.panelweft.editor.support.StructureFlowDouble;
import org.panelweft.editor.support.StructuredDraftDouble;
import org.panelweft.editor.support.ToggleFailQueries;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.editor.support.QueuedUiScheduler.awaitBackground;

/** A18-01/05/06/07. The module double stores the committed reply separately from its delivery. */
class NovelReviewTest {
    private final InMemoryContractFixture fixture = new InMemoryContractFixture();
    private final Session session = fixture.reset();
    private final StructureFlowDouble books = new StructureFlowDouble();
    private final Ref first = books.seedNovel("旧站", "清晨", new StructureFlowDouble.ChapterSeed("开篇", "清晨"));
    private final Replies replies = new Replies();
    private final ProjectFlowDouble projects = new ProjectFlowDouble();
    private final StructuredDraftDouble drafts = new StructuredDraftDouble();
    private final ToggleFailQueries failures = new ToggleFailQueries(books);
    private final DelayedDetailQueries reads = new DelayedDetailQueries(failures);
    private final QueuedUiScheduler ui = new QueuedUiScheduler();
    private final List<Thread> listeners = new ArrayList<>();
    private final RecordingWorkbench workbench = new RecordingWorkbench();

    private NovelEditorController open() {
        var editor = NovelEditorController.open(session, first, reads, replies, replies, drafts,
                projects, ui, () -> true, () -> listeners.add(Thread.currentThread()));
        ui.drain();
        assertTrue(editor.loaded());
        return editor;
    }

    private Location route(Ref exact, DraftId draft) {
        return new Location(View.EDIT, session, exact == null ? null : exact.asset(), exact,
                null, draft, null, null, null, null, null, null);
    }

    private EditTab tab(Location target) {
        var services = new EditorServices(projects, reads, replies, replies, drafts, fixture.resources(),
                fixture.dependencies(), fixture.plans(), fixture.tasks(), fixture.events());
        return new EditTab(services, workbench, ui, target, new NewDraftIntentCache());
    }

    private <T> Result<T> finish(CompletionStage<Result<T>> stage) {
        ui.drain();
        assertTrue(stage.toCompletableFuture().isDone(), "UI delivery did not complete the result");
        return stage.toCompletableFuture().join();
    }

    @Test
    void chapterFirstReceiptStillBindsBookAndChapterByDraftId() {
        var editor = open();
        editor.editBody(0, "午后");
        replies.delivery = List::reversed;
        var result = finish(editor.save());
        assertEquals(Status.OK, result.status());
        Binding chapter = result.value().versions().getFirst();
        assertNotEquals(editor.draftId(), chapter.local());
        assertEquals(books.currentNovel(first), editor.baseN());
        assertEquals(chapter.saved(), editor.state().selectedChapter().baseB());
        assertFalse(editor.dirty());
        assertEquals(1, projects.acknowledgements.size());
    }

    @Test
    void missingRootRequiresOriginalReceiptBeforeAck() {
        replies.delivery = bindings -> List.of(bindings.getLast());
        assertApplicationRecovered(open());
    }

    @Test
    void foreignChapterBindingDoesNotRetireInput() {
        replies.delivery = bindings -> {
            Binding part = bindings.getLast();
            return List.of(bindings.getFirst(), new Binding(new DraftId(UUID.randomUUID()), part.saved(), part.versionNumber()));
        };
        assertApplicationRecovered(open());
    }

    @Test
    void wrongBookAssetCannotBeAppliedEvenWithMatchingDraftId() {
        replies.delivery = bindings -> {
            Binding root = bindings.getFirst();
            Ref wrong = books.seedNovel("别册", "晴天", new StructureFlowDouble.ChapterSeed("始", "晴天"));
            return List.of(new Binding(root.local(), wrong, 1), bindings.getLast());
        };
        assertApplicationRecovered(open());
    }

    @Test
    void missingChangedChapterDetectedAgainstExactSavedCombination() {
        replies.delivery = bindings -> List.of(bindings.getFirst());
        assertApplicationRecovered(open());
    }

    @Test
    void failedExactDetailRecoversWithOriginalKeyWithoutResubmitting() {
        var editor = open();
        failures.failNextDetail = true;
        assertApplicationRecovered(editor);
    }

    private void assertApplicationRecovered(NovelEditorController editor) {
        editor.editBody(0, "午后");
        assertEquals(Status.UNKNOWN, finish(editor.save()).status());
        assertEquals(first, editor.baseN());
        assertNull(editor.savedRef());
        assertEquals("午后", editor.state().selectedChapter().body());
        assertTrue(editor.hasPendingUnknown());
        assertTrue(editor.dirty());
        assertTrue(projects.acknowledgements.isEmpty());
        assertEquals(Status.UNKNOWN, finish(editor.save()).status());
        OpKey key = replies.original.key();
        reads.holdNextDetail();
        var verification = editor.verifyUnknown();
        ui.drain();
        assertFalse(verification.toCompletableFuture().isDone());
        awaitBackground(reads::releaseNext);
        assertTrue(editor.hasPendingUnknown());
        assertTrue(projects.acknowledgements.isEmpty());
        assertEquals(Status.OK, finish(verification).status());
        assertEquals(List.of(key), replies.lookups);
        assertEquals(1, projects.acknowledgements.size());
        assertEquals(key, projects.acknowledgements.getFirst().key());
        assertEquals(1, books.writes.size());
        assertEquals(2, books.novelVersionCount(first));
        assertEquals(books.currentNovel(first), editor.baseN());
        assertFalse(editor.dirty());
        assertFalse(editor.hasPendingUnknown());
        assertTrue(listeners.stream().allMatch(t -> t == Thread.currentThread()));
    }

    @Test
    void unchangedBookKeepsExistingRootWithoutMemberBindings() {
        var editor = open();
        editor.onChangeNoteChanged("仅备注");
        var saved = finish(editor.save());
        assertEquals(Status.OK, saved.status());
        assertFalse(saved.value().changed());
        assertEquals(1, saved.value().versions().size());
        assertEquals(first, editor.savedRef());
        assertEquals(1, books.novelVersionCount(first));
        assertFalse(editor.dirty());
    }

    @Test
    void stagedTitlesAndFormalSnapshotUseSameNormalizationAtOneMark() {
        var editor = open();
        editor.onNameChanged("  旧站  ");
        editor.renameChapter(0, "  午后  ");
        ui.fireTimers();
        Draft draft = drafts.stored(editor.draftId());
        assertEquals(Status.OK, finish(editor.save()).status());
        assertEquals(draft.head().sequence(), books.writes.getFirst().submitted().sequence());
        assertEquals(draft.edit(), books.edits.getFirst());
    }

    private NovelEditorController conflictingBook() {
        var editor = open();
        editor.editBody(0, "午后");
        books.advanceNovel(first, "旧站新版", null, books.entriesOf(first));
        assertEquals(Status.CHECK, finish(editor.save()).status());
        reads.holdNextDetail();
        return editor;
    }

    @Test
    void newerInputCancelsBackgroundRebaseBeforeAnyMutationOrWrite() {
        var editor = conflictingBook();
        var rebase = editor.rebaseAndSave();
        editor.editBody(0, "傍晚");
        awaitBackground(reads::releaseNext);
        assertFalse(rebase.toCompletableFuture().isDone());
        assertEquals(first, editor.baseN());
        assertEquals(Code.STATE_CONFLICT, finish(rebase).problem().code());
        assertEquals(first, editor.baseN());
        assertEquals("傍晚", editor.state().selectedChapter().body());
        assertEquals(1, books.writes.size());
        assertTrue(editor.dirty());
        assertTrue(listeners.stream().allMatch(t -> t == Thread.currentThread()));
    }

    @Test
    void supersededRebaseArrivingLastCannotApplyTwice() {
        var editor = conflictingBook();
        var older = editor.rebaseAndSave();
        reads.holdNextDetail();
        var newer = editor.rebaseAndSave();
        awaitBackground(reads::releaseLast);
        assertEquals(first, editor.baseN());
        assertEquals(1, books.writes.size());
        assertEquals(Status.OK, finish(newer).status());
        Ref applied = editor.baseN();
        awaitBackground(reads::releaseNext);
        assertEquals(Code.STATE_CONFLICT, finish(older).problem().code());
        assertEquals(applied, editor.baseN());
        assertEquals(2, books.writes.size());
        assertTrue(listeners.stream().allMatch(t -> t == Thread.currentThread()));
    }

    @Test
    void closeBeforeRebaseDeliveryDropsWorkAndListener() {
        var editor = conflictingBook();
        var rebase = editor.rebaseAndSave();
        awaitBackground(reads::releaseNext);
        int before = listeners.size();
        editor.close();
        assertEquals(Code.SESSION_INVALID, finish(rebase).problem().code());
        assertEquals(first, editor.baseN());
        assertEquals(1, books.writes.size());
        assertEquals(before, listeners.size());
    }

    @Test
    void restoredNovelWaitsForPendingScanThenUsesTheOriginalReceipt() {
        var editor = open();
        editor.editBody(0, "午后");
        ui.fireTimers();
        replies.delivery = bindings -> List.of(bindings.getLast());
        assertEquals(Status.UNKNOWN, finish(editor.save()).status());
        var pending = new PendingOperation(replies.original.key(), books.writes.getFirst().submitted(),
                first.asset(), null, null, null, null, null, Status.OK, Instant.now());
        editor.close();
        projects.heldPending = new java.util.concurrent.CompletableFuture<>();
        var route = route(null, editor.draftId());
        var restored = tab(route);
        ui.drain();
        assertTrue(restored.ownsPending(pending));
        assertFalse(restored.ready());
        assertTrue(restored.leaveBlocked());
        assertTrue(restored.enabled().isEmpty());
        assertEquals(Status.FAILED, finish(restored.execute(TabAction.SAVE)).status());
        assertEquals(Leave.CANCEL, finish(restored.requestLeave()).value());
        assertEquals(Status.FAILED, finish(restored.discardConfirmed()).status());
        projects.heldPending.completeExceptionally(new IllegalStateException("读取失败"));
        ui.drain();
        assertFalse(restored.ready());
        assertTrue(restored.ownsPending(pending));
        projects.heldPending = null;
        projects.pendingResult = EditorResults.ok(List.of(pending));
        restored.activate(route);
        ui.drain();
        assertTrue(restored.ready());
        assertFalse(restored.ownsPending(pending));
        assertFalse(restored.dirty());
        assertEquals(books.currentNovel(first), restored.baseRef());
        assertEquals(List.of(pending.key()), replies.lookups);
        assertEquals(1, books.writes.size());
        assertEquals(1, projects.acknowledgements.size());
        restored.close();
    }

    @Test
    void restoredBookStateAndCompletionWaitForUiQueue() {
        var editor = open();
        editor.editBody(0, "草稿正文");
        ui.fireTimers();
        editor.close();
        reads.holdNextDetail();
        var restored = NovelEditorController.openDraft(session, editor.draftId(), reads, replies, replies,
                drafts, projects, ui, () -> true, () -> listeners.add(Thread.currentThread()));
        ui.drain();
        awaitBackground(reads::releaseNext);
        assertFalse(restored.loaded());
        assertFalse(restored.loading().toCompletableFuture().isDone());
        ui.drain();
        assertTrue(restored.loaded());
        assertTrue(restored.loading().toCompletableFuture().isDone());
        assertTrue(restored.dirty());
        assertEquals("草稿正文", restored.state().selectedChapter().body());
        assertTrue(listeners.stream().allMatch(t -> t == Thread.currentThread()));
    }

    @Test
    void historyRoutesRemainDistinctReadOnlyAndStableWhenCurrentChanges() {
        Ref second = books.advanceNovel(first, "再版", null, books.entriesOf(first));
        Ref third = books.advanceNovel(second, "三版", null, books.entriesOf(first));
        reads.holdNextDetail();
        var one = tab(route(first, null));
        assertEquals(route(first, null), one.location());
        reads.holdNextDetail();
        awaitBackground(reads::releaseNext);
        ui.drain();
        assertNotNull(one.novelController());
        assertFalse(one.novelController().loaded());
        assertEquals(route(first, null), one.location());
        awaitBackground(reads::releaseNext);
        var two = tab(route(second, null));
        assertEquals(route(second, null), two.location());
        ui.drain();
        assertNotEquals(one.location(), two.location());
        one.activate(route(first, null));
        assertTrue(workbench.notifications.isEmpty());
        one.activate(route(second, null));
        assertEquals(1, workbench.notifications.size());
        Ref fourth = books.advanceNovel(third, "四版", null, books.entriesOf(first));
        fixture.events().publish(new Event(UUID.randomUUID(), session, Topic.CURRENT_CHANGED,
                Instant.now(), null, fourth, null, null, null));
        ui.drain();
        one.novelController().load(fourth);
        ui.drain();
        assertEquals(route(first, null), one.location());
        assertEquals(route(second, null), two.location());
        assertTrue(one.novelController().readOnly());
        assertTrue(two.novelController().readOnly());
        one.novelController().onNameChanged("禁止编辑");
        assertEquals("旧站", one.novelController().state().name());
        assertEquals(Status.FAILED, finish(one.novelController().save()).status());
        assertTrue(books.writes.isEmpty());
        one.close();
        two.close();
    }

    @Test
    void workbenchSaveWaitsForAcknowledgementAndPreservesLaterInput() {
        var tab = tab(route(first, null));
        ui.drain();
        var editor = tab.novelController();
        editor.editBody(0, "送出稿");
        projects.heldAck = new java.util.concurrent.CompletableFuture<>();
        var workbenchSave = tab.execute(TabAction.SAVE).toCompletableFuture();
        ui.drain();
        assertTrue(tab.leaveBlocked());
        assertFalse(workbenchSave.isDone());
        assertEquals(1, projects.acknowledgements.size());
        editor.editBody(0, "新输入");
        awaitBackground(() -> projects.heldAck.complete(EditorResults.ok(Unit.DONE)));
        assertFalse(workbenchSave.isDone());
        assertEquals(Status.OK, finish(workbenchSave).status());
        assertTrue(tab.dirty());
        assertFalse(tab.leaveBlocked());
        assertEquals("新输入", editor.state().selectedChapter().body());
        assertEquals(1, books.writes.size());
        tab.close();
    }

    @Test
    void failedDeliveryAfterWorkbenchSaveBlocksCloseWithoutResubmitting() {
        var tab = tab(route(first, null));
        ui.drain();
        tab.novelController().editBody(0, "河边");
        projects.ackResults.add(EditorResults.failed(Code.PERSISTENCE_ERROR));
        assertEquals(Status.OK, finish(tab.execute(TabAction.SAVE)).status(), "确认交付失败不能改写已知保存结果");
        assertTrue(tab.leaveBlocked());
        assertTrue(tab.dirty());
        assertTrue(tab.novelController().saves().hasPendingAck());
        assertTrue(workbench.notifications.stream().anyMatch(text -> text.contains("结果确认失败")));
        assertEquals(Leave.CANCEL, finish(tab.requestLeave()).value());
        assertEquals(Status.OK, finish(tab.novelController().saves().retryAcknowledge()).status());
        assertFalse(tab.leaveBlocked());
        assertFalse(tab.dirty());
        assertEquals(1, books.writes.size());
        assertEquals(projects.acknowledgements.getFirst(), projects.acknowledgements.getLast());
        tab.close();
    }

    @Test
    void pointerChangeKeepsCleanBookPinnedAndLeavesUnsavedDraftUntouched() {
        var clean = tab(route(first, null));
        var dirty = tab(route(first, null));
        ui.drain();
        dirty.novelController().editBody(0, "输入仍在");
        Ref second = books.advanceNovel(first, "新版", null, books.entriesOf(first));
        fixture.events().publish(new Event(UUID.randomUUID(), session, Topic.CURRENT_CHANGED,
                Instant.now(), null, second, null, null, null));
        ui.drain();
        assertTrue(clean.isReadOnly());
        assertTrue(clean.displayTitle().contains("只读"));
        assertEquals(first, clean.baseRef());
        assertFalse(dirty.isReadOnly());
        assertTrue(dirty.dirty());
        assertEquals(first, dirty.baseRef());
        assertTrue(dirty.novelController().state().baseChanged());
        assertEquals("输入仍在", dirty.novelController().state().selectedChapter().body());
        assertEquals(Status.OK, finish(dirty.keepDraft()).status());
        assertTrue(dirty.dirty());
        assertTrue(drafts.hasDraft(dirty.draftId()));
        clean.close();
        dirty.close();
    }

    @Test
    void editableExactRouteFollowsSavedBookAndAckFailureOnlyRetriesDelivery() {
        var tab = tab(route(first, null));
        ui.drain();
        assertEquals(route(first, null), tab.location());
        var editor = tab.novelController();
        editor.editBody(0, "黄昏");
        projects.ackResults.add(EditorResults.failed(Code.PERSISTENCE_ERROR));
        assertEquals(Status.OK, finish(editor.save()).status());
        assertEquals(route(books.currentNovel(first), null), tab.location());
        assertEquals(Leave.CANCEL, finish(tab.requestLeave()).value());
        assertTrue(tab.dirty());
        assertEquals(Status.OK, finish(editor.saves().retryAcknowledge()).status());
        assertEquals(Leave.CLEAN, finish(tab.requestLeave()).value());
        assertFalse(tab.dirty());
        assertEquals(1, books.writes.size());
        assertEquals(2, projects.acknowledgements.size());
        assertEquals(projects.acknowledgements.getFirst(), projects.acknowledgements.getLast());
        tab.close();
    }

    @Test
    void importDraftBecomesExactBookWhileLaterChapterInputAndRemovalStayDirty() {
        DraftId draft = new DraftId(UUID.randomUUID());
        DraftId a = new DraftId(UUID.randomUUID());
        DraftId b = new DraftId(UUID.randomUUID());
        var imported = new NovelEdit(null, "晨光", "甲乙", List.of(
                new ChapterEdit(a, null, "上", "甲", new Span(0, 1)),
                new ChapterEdit(b, null, "下", "乙", new Span(1, 2))), Set.of(), null, null);
        assertEquals(Status.OK, finish(drafts.put(session, new DraftMark(draft, 8), imported)).status());
        var wrong = tab(new Location(View.EDIT, session, first.asset(), null, null, draft,
                null, null, null, null, null, null));
        ui.drain();
        assertNull(wrong.novelController(), "首次导入稿不能作为另一资产的整书稿恢复");
        assertEquals(1, workbench.notifications.size());
        wrong.close();
        var tab = tab(route(null, draft));
        assertEquals(route(null, draft), tab.location());
        ui.drain();
        var editor = tab.novelController();
        assertEquals(route(null, draft), tab.location());
        reads.holdNextDetail();
        var save = editor.save();
        ui.drain();
        editor.editBody(a, "新甲");
        editor.removeChapter(b);
        awaitBackground(reads::releaseNext);
        assertEquals(route(null, draft), tab.location());
        assertEquals(Status.OK, finish(save).status());
        Ref saved = editor.savedRef();
        assertEquals(route(saved, null), tab.location());
        assertTrue(editor.dirty());
        assertEquals(10, editor.sequence());
        Draft staged = drafts.stored(draft);
        NovelEdit updated = assertInstanceOf(NovelEdit.class, staged.edit());
        assertEquals(10, staged.head().sequence());
        assertEquals(saved, updated.base());
        assertNull(updated.source());
        assertEquals(Set.of(books.entriesOf(saved).getLast().chapter().asset()), updated.removed());
        ChapterEdit remaining = updated.chapters().getFirst();
        assertEquals(books.entriesOf(saved).getFirst().chapter(), remaining.base());
        assertEquals("新甲", remaining.body());
        assertNull(remaining.original());
        assertEquals(1, projects.acknowledgements.size());
        tab.close();
    }

    private final class Replies implements StructureService, AssetCommandService {
        private Receipt original;
        private UnaryOperator<List<Binding>> delivery = UnaryOperator.identity();
        private final List<OpKey> lookups = new ArrayList<>();

        @Override public CompletionStage<Result<Receipt>> saveNovel(Write write, NovelEdit edit) {
            return books.saveNovel(write, edit).thenApply(result -> {
                if (result.status() != Status.OK) return result;
                original = result.value();
                return EditorResults.ok(new Receipt(original.key(), original.recorded(),
                        delivery.apply(original.versions()), original.structureRevision(), original.objects(),
                        original.affected(), original.changed(), original.diagnostic()));
            });
        }

        @Override public CompletionStage<Result<Lookup>> receipt(Query query, OpKey key) {
            lookups.add(key);
            return EditorResults.completed(EditorResults.ok(new Lookup(key, EditorResults.ok(original))));
        }

        @Override public CompletionStage<Result<List<ChapterEntry>>> chapters(Query query, Ref ref) {
            return books.chapters(query, ref);
        }
        @Override public CompletionStage<Result<Receipt>> saveShots(Write write, ShotOrder order) { throw new AssertionError(); }
        @Override public CompletionStage<Result<Receipt>> reorderPages(Write write, PageOrder order) { throw new AssertionError(); }
        @Override public CompletionStage<Result<Order>> order(Query query, OrderKind kind) { throw new AssertionError(); }
        @Override public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) { throw new AssertionError(); }
        @Override public CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) { throw new AssertionError(); }
        @Override public CompletionStage<Result<Receipt>> savePage(Write write, PageEdit page) { throw new AssertionError(); }
        @Override public CompletionStage<Result<Receipt>> replaceSlots(Write write, Swap change) { throw new AssertionError(); }
    }
}

package org.panelweft.editor;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.panelweft.api.Change;
import org.panelweft.api.ChapterEdit;
import org.panelweft.api.ChapterEntry;
import org.panelweft.api.Code;
import org.panelweft.api.NovelEdit;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.model.ChapterDraft;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.NovelEditorController;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.RecordingWorkbench;
import org.panelweft.editor.support.StructureFlowDouble;
import org.panelweft.editor.support.StructuredDraftDouble;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.editor.ui.contribution.EditorTabProvider;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;

class NovelEditorControllerTest {
    private record Wiring(InMemoryContractFixture fixture, org.panelweft.api.Session session,
                          StructureFlowDouble structures, StructuredDraftDouble drafts, ManualUiScheduler ui,
                          Ref novelV1, List<ChapterEntry> entries) { }

    private Wiring wiring() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var structures = new StructureFlowDouble(fixture.queries());
        var drafts = new StructuredDraftDouble();
        var ui = new ManualUiScheduler();
        Ref novelV1 = structures.seedNovel("长夜将明", "第一段\n第二段",
                new StructureFlowDouble.ChapterSeed("第一章 初雪", "上章正文"),
                new StructureFlowDouble.ChapterSeed("第二章 旧站", "下章正文"));
        return new Wiring(fixture, session, structures, drafts, ui, novelV1,
                structures.entriesOf(novelV1));
    }

    private NovelEditorController open(Wiring w) {
        var controller = NovelEditorController.open(w.session(), w.novelV1(), w.structures(), w.structures(),
                w.fixture().commands(), w.drafts(), w.fixture().projects(), w.ui(), () -> true, null);
        controller.loading().toCompletableFuture().join();
        return controller;
    }

    private NovelEditorController reopenDraft(Wiring w, org.panelweft.api.DraftId draftId) {
        var controller = NovelEditorController.openDraft(w.session(), draftId, w.structures(), w.structures(),
                w.fixture().commands(), w.drafts(), w.fixture().projects(), w.ui(), () -> true, null);
        controller.loading().toCompletableFuture().join();
        return controller;
    }

    @Test
    void loadsCombinationEditsChaptersAndRestoresWholeBookDraft() {
        var w = wiring();
        var controller = open(w);
        assertTrue(controller.loaded());
        assertEquals("长夜将明", controller.state().name());
        assertEquals(w.novelV1(), controller.baseN());
        assertEquals(w.novelV1(), controller.state().currentNovel());
        assertEquals(2, controller.state().chapters().size());
        ChapterDraft a = controller.state().chapters().get(0);
        ChapterDraft b = controller.state().chapters().get(1);
        assertEquals(w.entries().get(0).chapter(), a.baseM());
        assertEquals(w.entries().get(0).chapter(), a.baseB());
        assertEquals(w.entries().get(0).chapter(), a.currentC());
        assertEquals("上章正文", a.body());
        assertEquals(a.local(), controller.state().selectedLocal());
        assertFalse(controller.readOnly());

        assertEquals(Status.OK, controller.renameChapter(a.local(), "第一章 初雪（改）").status());
        assertEquals(Status.OK, controller.editBody(a.local(), "上章新正文").status());
        var added = controller.addChapter();
        assertEquals(Status.OK, added.status());
        org.panelweft.api.DraftId nLocal = added.value().local();
        assertEquals(Status.OK, controller.renameChapter(nLocal, "第三章 归途").status());
        assertEquals(Status.OK, controller.editBody(nLocal, "末章正文").status());
        assertEquals(nLocal, controller.state().selectedLocal());
        assertEquals(3, controller.state().chapters().size());

        assertEquals(Status.OK, controller.moveChapterUp(2).status());
        assertEquals(nLocal, controller.state().selectedLocal(), "移动保持选中");
        assertEquals("末章正文", controller.state().selectedChapter().body(), "移动保持正文");
        assertEquals(Status.OK, controller.moveChapterUp(1).status());
        assertEquals(List.of(nLocal, a.local(), b.local()),
                controller.state().chapters().stream().map(ChapterDraft::local).toList());

        assertEquals(Status.OK, controller.cancelReorder().status());
        assertEquals(List.of(a.local(), b.local(), nLocal),
                controller.state().chapters().stream().map(ChapterDraft::local).toList());
        assertEquals(nLocal, controller.state().selectedLocal());
        assertEquals("末章正文", controller.state().selectedChapter().body(), "取消调序不丢正文");
        assertFalse(controller.reorderPending());

        assertEquals(Status.OK, controller.moveChapterUp(2).status());
        controller.onNameChanged("长夜将明2");
        controller.onChangeNoteChanged(" 整书修改 ");
        long sequence = controller.sequence();
        assertTrue(controller.dirty());
        w.ui().fireAll();

        var stored = w.drafts().stored(controller.draftId());
        assertNotNull(stored, "整书草稿已暂存");
        assertTrue(stored.edit() instanceof NovelEdit);
        NovelEdit draftEdit = (NovelEdit) stored.edit();
        assertNull(draftEdit.source());
        assertEquals(w.novelV1(), draftEdit.base());
        assertEquals("长夜将明2", draftEdit.name());
        assertEquals("整书修改", draftEdit.changeNote());
        assertTrue(draftEdit.removed().isEmpty());
        assertEquals(3, draftEdit.chapters().size());
        ChapterEdit draftA = draftEdit.chapters().get(0);
        ChapterEdit draftN = draftEdit.chapters().get(1);
        ChapterEdit draftB = draftEdit.chapters().get(2);
        assertEquals(a.local(), draftA.local());
        assertEquals(w.entries().get(0).chapter(), draftA.base());
        assertEquals("第一章 初雪（改）", draftA.title());
        assertEquals("上章新正文", draftA.body());
        assertEquals(b.local(), draftB.local());
        assertEquals(w.entries().get(1).chapter(), draftB.base());
        assertEquals("第二章 旧站", draftB.title());
        assertEquals("下章正文", draftB.body());
        assertEquals(nLocal, draftN.local());
        assertNull(draftN.base());
        assertEquals("第三章 归途", draftN.title());
        assertEquals("末章正文", draftN.body());
        assertTrue(w.structures().writes.isEmpty(), "暂存不产生正式版本");

        controller.close();
        var restored = reopenDraft(w, stored.head().id());
        assertTrue(restored.loaded());
        assertEquals("长夜将明2", restored.state().name());
        assertEquals(w.novelV1(), restored.baseN());
        assertEquals(w.novelV1(), restored.state().currentNovel());
        assertFalse(restored.state().baseChanged());
        assertTrue(restored.dirty(), "恢复后仍标未保存");
        assertEquals(sequence, restored.sequence());
        assertEquals(SaveStatus.DIRTY, restored.saveStatus());
        assertEquals(List.of(a.local(), nLocal, b.local()),
                restored.state().chapters().stream().map(ChapterDraft::local).toList());
        ChapterDraft restoredA = restored.state().chapters().get(0);
        assertEquals(w.entries().get(0).chapter(), restoredA.baseM(), "按 N 还原组合锁定章版 M");
        assertEquals(w.entries().get(0).chapter(), restoredA.baseB());
        assertEquals("第一章 初雪（改）", restoredA.title());
        assertEquals("上章新正文", restoredA.body());
        ChapterDraft restoredN = restored.state().chapters().get(1);
        assertTrue(restoredN.isNew());
        assertEquals("末章正文", restoredN.body());
        assertEquals(a.local(), restored.state().selectedLocal());
        assertTrue(w.structures().writes.isEmpty(), "恢复草稿不写正式版本");
        restored.close();
    }

    @Test
    void blankTitleIsLocatedAndBlockedBeforeAnyWrite() {
        var w = wiring();
        var controller = open(w);
        org.panelweft.api.DraftId first = controller.state().chapters().getFirst().local();
        assertEquals(Status.OK, controller.renameChapter(first, "   ").status());
        var blocked = controller.save().toCompletableFuture().join();
        assertEquals(Status.FAILED, blocked.status());
        assertEquals(Code.INVALID_ARGUMENT, blocked.problem().code());
        assertEquals("chapterTitle", blocked.problem().location());
        assertTrue(w.structures().writes.isEmpty(), "空标题零提交");
        assertEquals("   ", controller.state().chapter(first).title(), "本地输入保留");

        assertEquals(Status.OK, controller.renameChapter(first, "第一章 初雪（改）").status());
        var saved = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertEquals(1, w.structures().writes.size());
        NovelEdit edit = w.structures().edits.getFirst();
        assertEquals(w.novelV1(), edit.base());
        assertNull(edit.source());
        assertEquals("第一章 初雪（改）", edit.chapters().getFirst().title());
        assertEquals(2, saved.value().versions().size(), "正文版 + 改动章版");
        assertEquals(2, controller.state().versionNumber());
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
        assertFalse(controller.dirty());
    }

    @Test
    void reorderOnlySaveAddsOnlyNovelVersionAndReusesChapters() {
        var w = wiring();
        var controller = open(w);
        var a = controller.state().chapters().get(0);
        var b = controller.state().chapters().get(1);
        assertEquals(Status.OK, controller.moveChapterDown(0).status());
        assertEquals(List.of(b.local(), a.local()),
                controller.state().chapters().stream().map(ChapterDraft::local).toList());
        var saved = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertEquals(1, saved.value().versions().size(), "纯调序不新增章版");
        assertEquals(2, controller.state().versionNumber());
        NovelEdit edit = w.structures().edits.getFirst();
        assertEquals(w.novelV1(), edit.base());
        assertEquals(w.entries().get(1).chapter(), edit.chapters().get(0).base());
        assertEquals(w.entries().get(0).chapter(), edit.chapters().get(1).base());
        assertTrue(edit.removed().isEmpty());
        assertEquals(1, w.structures().chapterVersionCount(w.entries().get(0).chapter()));
        assertEquals(1, w.structures().chapterVersionCount(w.entries().get(1).chapter()));
        assertEquals(2, w.structures().novelVersionCount(w.novelV1()));
        assertEquals(List.of("第二章 旧站", "第一章 初雪"),
                controller.state().chapters().stream().map(ChapterDraft::title).toList());
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
        assertFalse(controller.dirty());

        controller.close();
        var reopened = NovelEditorController.open(w.session(), w.structures().currentNovel(w.novelV1),
                w.structures(), w.structures(), w.fixture().commands(), w.drafts(), w.fixture().projects(),
                w.ui(), () -> true, null);
        reopened.loading().toCompletableFuture().join();
        assertEquals(List.of("第二章 旧站", "第一章 初雪"),
                reopened.state().chapters().stream().map(ChapterDraft::title).toList());
        reopened.close();
    }

    @Test
    void chapterCurrentConflictKeepsInputAndRebaseRetainsOldVersions() {
        var w = wiring();
        var controller = open(w);
        var a = controller.state().chapters().get(0);
        assertEquals(Status.OK, controller.editBody(a.local(), "本地修改").status());
        controller.onChangeNoteChanged("冲突后保留");
        Ref chapterC = w.structures().reviseChapter(w.entries().get(0).chapter(), "第一章 初雪", "上章正文");

        var check = controller.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.VERSION_CONFLICT, check.problem().code());
        assertNotNull(controller.pendingCheck());
        Change change = check.problem().differences().getFirst();
        assertEquals(w.entries().get(0).chapter(), change.seen());
        assertEquals(chapterC, change.current());
        assertEquals(1, w.structures().novelVersionCount(w.novelV1()), "冲突整单不写");
        assertEquals("本地修改", controller.state().chapter(a.local()).body());
        assertEquals("冲突后保留", controller.state().changeNote());
        assertEquals(SaveStatus.CHECK, controller.saveStatus());
        assertTrue(controller.dirty());

        var rebased = controller.rebaseAndSave().toCompletableFuture().join();
        assertEquals(Status.OK, rebased.status(), String.valueOf(rebased.problem()));
        assertEquals(2, w.structures().novelVersionCount(w.novelV1()));
        assertEquals(3, w.structures().chapterVersionCount(w.entries().get(0).chapter()));
        assertEquals(2, controller.state().versionNumber());
        NovelEdit submitted = w.structures().edits.getLast();
        assertEquals(chapterC, submitted.chapters().getFirst().base(), "重定基准采用 C");
        assertEquals("本地修改", submitted.chapters().getFirst().body());
        assertEquals(w.structures().currentNovel(w.novelV1()), controller.baseN());
        assertEquals(controller.state().chapters().getFirst().baseB(),
                controller.state().chapters().getFirst().baseM());
        assertNotEquals(w.structures().writes.get(0).id(), w.structures().writes.get(1).id());
        assertNotNull(w.structures().detailOf(w.entries().get(0).chapter()), "旧章版保留");
        assertFalse(controller.dirty());
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
    }

    @Test
    void novelBaseConflictRebasesToCurrentCombinationAndResavesLocalEdit() {
        var w = wiring();
        var controller = open(w);
        var b = controller.state().chapters().get(1);
        assertEquals(Status.OK, controller.editBody(b.local(), "下章本地改").status());
        Ref novelV2 = w.structures().advanceNovel(w.novelV1(), "长夜将明", null, w.entries());
        assertNotEquals(w.novelV1(), novelV2);

        var check = controller.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.VERSION_CONFLICT, check.problem().code());
        Change change = check.problem().differences().getFirst();
        assertEquals(w.novelV1(), change.seen());
        assertEquals(novelV2, change.current());
        assertEquals(2, w.structures().novelVersionCount(w.novelV1()), "advanceNovel 的现行版存在，冲突不增版");

        var rebased = controller.rebaseAndSave().toCompletableFuture().join();
        assertEquals(Status.OK, rebased.status(), String.valueOf(rebased.problem()));
        assertEquals(3, w.structures().novelVersionCount(w.novelV1()));
        assertEquals(novelV2, w.structures().edits.getLast().base());
        assertEquals("下章本地改", w.structures().edits.getLast().chapters().get(1).body());
        assertEquals(2, w.structures().chapterVersionCount(w.entries().get(1).chapter()));
        assertFalse(controller.state().baseChanged());
        assertFalse(controller.dirty());
    }

    @Test
    void removingChapterOnlyLeavesCompositionAndKeepsChapterAsset() {
        var w = wiring();
        var controller = open(w);
        var removed = controller.removeChapter(1);
        assertEquals(Status.OK, removed.status());
        var b = removed.value();
        assertEquals(w.entries().get(1).chapter().asset(), b.assetId());
        assertTrue(controller.state().removed().contains(b.assetId()));
        assertEquals(1, controller.state().chapters().size());

        var saved = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        NovelEdit edit = w.structures().edits.getFirst();
        assertEquals(1, edit.chapters().size());
        assertEquals(java.util.Set.of(b.assetId()), edit.removed());
        assertEquals(1, w.structures().entriesOf(w.structures().currentNovel(w.novelV1())).size());
        assertEquals(2, w.structures().entriesOf(w.novelV1()).size(), "旧组合仍保留两章");
        assertEquals(1, w.structures().chapterVersionCount(w.entries().get(1).chapter()), "移除不删章资产/版本");
        assertNotNull(w.structures().detailOf(w.entries().get(1).chapter()));
    }

    @Test
    void editTabOpensNovelAssetAndDispatchesNovelDraft() {
        var w = wiring();
        var services = new EditorServices(w.fixture().projects(), w.structures(), w.fixture().commands(),
                w.structures(), w.drafts(), w.fixture().resources(), w.fixture().dependencies(),
                w.fixture().plans(), w.fixture().tasks(), w.fixture().events());
        var workbench = new RecordingWorkbench();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(services, workbench, intents, w.ui());

        var tab = (EditTab) provider.create(new Location(View.EDIT, w.session(), w.novelV1().asset(), w.novelV1(),
                null, null, null, null, null, null, null, null));
        assertNotNull(tab.novelController(), "NOVEL 资产交给整书编辑器");
        assertNull(tab.controller());
        var controller = tab.novelController();
        assertTrue(controller.loaded());
        assertEquals(w.novelV1().asset(), tab.location().asset());
        assertNull(tab.location().draft());
        assertFalse(tab.dirty());

        var first = controller.state().chapters().getFirst().local();
        controller.renameChapter(first, "第一章 改");
        assertTrue(tab.dirty());
        assertTrue(tab.enabled().contains(TabAction.SAVE));
        assertEquals(Status.OK, tab.execute(TabAction.SAVE).toCompletableFuture().join().status());
        assertEquals(1, w.structures().writes.size());

        controller.editBody(first, "新正文");
        w.ui().fireAll();
        var draftId = controller.draftId();
        assertNotNull(w.drafts().stored(draftId));
        tab.close();

        var restored = (EditTab) provider.create(new Location(View.EDIT, w.session(), w.novelV1().asset(), null,
                null, draftId, null, null, null, null, null, null));
        assertNotNull(restored.novelController());
        assertEquals("新正文", restored.novelController().state().chapters().getFirst().body());
        assertTrue(restored.dirty(), "恢复整书草稿仍标未保存");
        assertEquals(draftId, restored.location().draft(), "恢复整书草稿以草稿身份定位，避免与同资产正式稿复用");
        assertNull(restored.location().asset());
        restored.close();
    }
}

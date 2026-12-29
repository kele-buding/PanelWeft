package org.panelweft.editor;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.panelweft.api.Change;
import org.panelweft.api.ChapterEdit;
import org.panelweft.api.ChapterEntry;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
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

    @Test
    void switchToOldBookReorderOnlyAddsBookVersionAndChapterCurrentStays() {
        var w = wiring();
        Ref chUp1 = w.entries().get(0).chapter();
        Ref chDown1 = w.entries().get(1).chapter();
        Ref chDown2 = w.structures().reviseChapter(chDown1, "第二章 旧站", "下章新版");
        Ref book2 = w.structures().advanceNovel(w.novelV1(), "长夜将明", null,
                List.of(w.entries().get(0), new ChapterEntry(chDown2, "第二章 旧站")));
        assertEquals(book2, w.structures().currentNovel(w.novelV1()));
        // Independently switch the current pointer back to book 1: switching never adds a version.
        w.structures().switchNovelCurrent(w.novelV1());
        assertEquals(2, w.structures().novelVersionCount(w.novelV1()));
        var controller = open(w);
        assertEquals(w.novelV1(), controller.baseN());
        var b = controller.state().chapters().get(1);
        assertEquals(chDown1, b.baseM());
        assertEquals(chDown2, b.currentC(), "章独立当前版 C 另查，与组合锁定 M 分离");
        assertEquals(Status.OK, controller.moveChapterDown(0).status());
        var saved = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertEquals(1, saved.value().versions().size(), "纯调序只增书版");
        assertEquals(3, w.structures().novelVersionCount(w.novelV1()));
        Ref book3 = w.structures().currentNovel(w.novelV1());
        assertEquals(List.of(chDown1, chUp1),
                w.structures().entriesOf(book3).stream().map(ChapterEntry::chapter).toList());
        assertEquals(chDown2, w.structures().current(w.structures().detailOf(chDown1).info().ref().asset()),
                "独立切章只移指针，下章当前仍为 2");
        assertEquals(1, w.structures().chapterVersionCount(chUp1));
        assertEquals(2, w.structures().chapterVersionCount(chDown1));

        // Independently switching a chapter later leaves book 3's combination untouched.
        Ref chUp2 = w.structures().reviseChapter(chUp1, "第一章 初雪", "上章新版");
        assertEquals(List.of(chDown1, chUp1),
                w.structures().entriesOf(book3).stream().map(ChapterEntry::chapter).toList(),
                "独立切章不改组合");
        assertEquals(chUp2, w.structures().current(chUp1.asset()));
        controller.close();
    }

    @Test
    void historicalBookIsReadOnlyUntilCoreSwitchesOrRestores() {
        var w = wiring();
        Ref chDown2 = w.structures().reviseChapter(w.entries().get(1).chapter(), "第二章 旧站", "下章新版");
        w.structures().advanceNovel(w.novelV1(), "长夜将明", null,
                List.of(w.entries().get(0), new ChapterEntry(chDown2, "第二章 旧站")));
        var controller = NovelEditorController.open(w.session(), w.novelV1(), w.structures(), w.structures(),
                w.fixture().commands(), w.drafts(), w.fixture().projects(), w.ui(), () -> true, null);
        controller.loading().toCompletableFuture().join();
        assertTrue(controller.readOnly(), "历史整书只读，不能直接当现行组合提交");
        assertTrue(controller.state().baseChanged());
        controller.onNameChanged("禁止改名");
        assertEquals("长夜将明", controller.state().name());
        assertEquals(Status.FAILED, controller.save().toCompletableFuture().join().status());
        assertTrue(w.structures().writes.isEmpty());
        controller.close();
    }

    @Test
    void chapterConflictCanKeepMOrAdoptCWithoutSilentlyFollowingC() {
        var w = wiring();
        var controller = open(w);
        ChapterDraft down = controller.state().chapters().get(1);
        Ref chDown1 = down.baseM();
        assertEquals(Status.OK, controller.editBody(down.local(), "本地修改").status());
        Ref chDown2 = w.structures().reviseChapter(chDown1, "第二章 旧站", "下章新版");
        var check = controller.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.VERSION_CONFLICT, check.problem().code());
        Change change = check.problem().differences().getFirst();
        assertEquals(chDown1, change.seen());
        assertEquals(chDown2, change.current());
        assertEquals("本地修改", controller.state().chapter(down.local()).body(), "冲突不静默跟随 C");

        var comparison = controller.compareChapter(down.local()).toCompletableFuture().join();
        assertEquals(Status.OK, comparison.status());
        assertEquals("下章正文", ((org.panelweft.api.TextContent) comparison.value().mDetail().content()).text());
        assertEquals("下章新版", ((org.panelweft.api.TextContent) comparison.value().cDetail().content()).text());
        assertEquals("本地修改", comparison.value().localBody());

        // Keep M: restores M text/base, drops the check, and a no-op save creates no new version.
        var kept = controller.keepCombinationVersion(down.local()).toCompletableFuture().join();
        assertEquals(Status.OK, kept.status(), String.valueOf(kept.problem()));
        ChapterDraft afterKeep = controller.state().chapter(down.local());
        assertEquals("下章正文", afterKeep.body());
        assertEquals(chDown1, afterKeep.baseB());
        assertNull(controller.pendingCheck());
        var noop = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, noop.status(), String.valueOf(noop.problem()));
        assertFalse(noop.value().changed());
        assertEquals(1, w.structures().novelVersionCount(w.novelV1()));
        assertEquals(2, w.structures().chapterVersionCount(chDown1));

        // Edit again -> new CHECK -> adopt C: local becomes C with B=C; save reuses C.
        assertEquals(Status.OK, controller.editBody(down.local(), "又改").status());
        var check2 = controller.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, check2.status());
        assertEquals(Code.VERSION_CONFLICT, check2.problem().code());
        var adopted = controller.adoptCurrentVersion(down.local()).toCompletableFuture().join();
        assertEquals(Status.OK, adopted.status(), String.valueOf(adopted.problem()));
        ChapterDraft afterAdopt = controller.state().chapter(down.local());
        assertEquals("下章新版", afterAdopt.body());
        assertEquals(chDown2, afterAdopt.baseB());
        assertEquals(chDown2, afterAdopt.currentC());
        assertNull(controller.pendingCheck());
        var saved = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertEquals(2, w.structures().chapterVersionCount(chDown1), "采用 C 复用章版，不新建章版");
        assertEquals(2, w.structures().novelVersionCount(w.novelV1()), "仅组合指针随采用而增书版");
        assertEquals(List.of(w.entries().get(0).chapter(), chDown2),
                w.structures().entriesOf(w.structures().currentNovel(w.novelV1())).stream()
                        .map(ChapterEntry::chapter).toList());
        controller.close();
    }

    @Test
    void combinedChangeAddRemoveAfterRebaseRollsBackOnFailureAndKeepsRemovedAsset() {
        var w = wiring();
        Ref chUp1 = w.entries().get(0).chapter();
        Ref chDown1 = w.entries().get(1).chapter();
        Ref chDown2 = w.structures().reviseChapter(chDown1, "第二章 旧站", "下章新版");
        w.structures().advanceNovel(w.novelV1(), "长夜将明", null,
                List.of(new ChapterEntry(chUp1, "第一章 初雪"), new ChapterEntry(chDown2, "第二章 旧站")));
        w.structures().switchNovelCurrent(w.novelV1());
        var setup = open(w);
        assertEquals(Status.OK, setup.moveChapterDown(0).status());
        assertEquals(Status.OK, setup.save().toCompletableFuture().join().status());
        Ref book3 = w.structures().currentNovel(w.novelV1());
        assertEquals(List.of(chDown1, chUp1),
                w.structures().entriesOf(book3).stream().map(ChapterEntry::chapter).toList());
        setup.close();

        var controller = NovelEditorController.open(w.session(), book3, w.structures(), w.structures(),
                w.fixture().commands(), w.drafts(), w.fixture().projects(), w.ui(), () -> true, null);
        controller.loading().toCompletableFuture().join();
        ChapterDraft down = controller.state().chapters().get(0);
        assertEquals(Status.OK, controller.editBody(down.local(), "下章本地改").status());
        var added = controller.addChapter();
        assertEquals(Status.OK, added.status());
        DraftId newLocal = added.value().local();
        assertEquals(Status.OK, controller.renameChapter(newLocal, "末章").status());
        assertEquals(Status.OK, controller.editBody(newLocal, "末章正文").status());
        // remove the upper chapter (now at index 1)
        var removed = controller.removeChapter(1);
        assertEquals(Status.OK, removed.status());
        assertEquals(chUp1.asset(), removed.value().assetId());
        assertTrue(controller.state().removed().contains(chUp1.asset()));
        var check = controller.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.VERSION_CONFLICT, check.problem().code());
        assertEquals(3, w.structures().novelVersionCount(w.novelV1()), "冲突整单不写");
        assertEquals(2, w.structures().chapterVersionCount(chDown1));
        assertEquals(List.of(down.local(), newLocal),
                controller.state().chapters().stream().map(ChapterDraft::local).toList());

        // Rebase explicitly (B=C=下2), keeping the new content/new chapter/removal in one commit.
        var rebased = controller.rebaseAndSave().toCompletableFuture().join();
        assertEquals(Status.OK, rebased.status(), String.valueOf(rebased.problem()));
        assertEquals(4, w.structures().novelVersionCount(w.novelV1()));
        Ref book4 = w.structures().currentNovel(w.novelV1());
        List<ChapterEntry> book4Entries = w.structures().entriesOf(book4);
        assertEquals(2, book4Entries.size());
        assertEquals("末章", book4Entries.get(1).title());
        assertEquals(3, w.structures().chapterVersionCount(chDown1));
        assertEquals(chDown2, w.structures().edits.getLast().chapters().getFirst().base());
        assertEquals("下章本地改", w.structures().body(book4Entries.get(0).chapter()));
        assertEquals("末章正文", w.structures().body(book4Entries.get(1).chapter()));
        // Removed chapter asset, pointer, history and old combinations remain.
        assertEquals(chUp1, w.structures().current(chUp1.asset()));
        assertEquals(1, w.structures().chapterVersionCount(chUp1));
        assertEquals(2, w.structures().entriesOf(w.novelV1()).size());
        assertEquals(2, w.structures().entriesOf(book3).size());
        assertFalse(controller.dirty());
        controller.close();

        // A removal set that omits an old member is rejected by the structure double (no partial write).
        var missingRemoval = new NovelEdit(book4, "长夜将明",
                null, List.of(new org.panelweft.api.ChapterEdit(new DraftId(java.util.UUID.randomUUID()),
                book4Entries.get(0).chapter(), "第二章 旧站", "下章本地改", null)),
                java.util.Set.of(), null, null);
        var write = new org.panelweft.api.Write(w.session(), new org.panelweft.api.OperationId(java.util.UUID.randomUUID()),
                null, new org.panelweft.api.DraftMark(new DraftId(java.util.UUID.randomUUID()), 1), null);
        var rejected = w.structures().saveNovel(write, missingRemoval).toCompletableFuture().join();
        assertEquals(Status.FAILED, rejected.status());
        assertEquals(Code.INVALID_ARGUMENT, rejected.problem().code());
        assertEquals(4, w.structures().novelVersionCount(w.novelV1()));

        // A failure while committing the combination rolls back the whole order (no new versions).
        var rollback = NovelEditorController.open(w.session(), book4, w.structures(), w.structures(),
                w.fixture().commands(), w.drafts(), w.fixture().projects(), w.ui(), () -> true, null);
        rollback.loading().toCompletableFuture().join();
        assertEquals(Status.OK, rollback.editBody(0, "中断前修改").status());
        w.structures().nextSaveNovel(org.panelweft.editor.service.EditorResults.failed(Code.PERSISTENCE_ERROR, "中断"));
        var failed = rollback.save().toCompletableFuture().join();
        assertEquals(Status.FAILED, failed.status());
        assertEquals("中断前修改", rollback.state().chapters().getFirst().body(), "失败保留输入");
        assertEquals(4, w.structures().novelVersionCount(w.novelV1()));
        assertEquals(3, w.structures().chapterVersionCount(chDown1));
        assertEquals(5, w.structures().writes.size(), "setup 1 + 冲突 1 + 重定 1 + 漏确认 1 + 失败 1");
        rollback.close();
    }
}

package org.panelweft.editor;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.ChapterEntry;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.TextContent;
import org.panelweft.api.Use;
import org.panelweft.editor.model.LinkSlot;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.model.ScriptEditState;
import org.panelweft.editor.model.SourceSelection;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.ScriptEditorController;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.ProjectFlowDouble;
import org.panelweft.editor.support.ScriptSaveFlowDouble;
import org.panelweft.editor.support.StructureFlowDouble;
import org.panelweft.editor.support.StructuredDraftDouble;
import org.panelweft.testing.InMemoryContractFixture;

import static org.junit.jupiter.api.Assertions.*;

/** A-DD-T26: script authoring, exact source and reference validation. */
@Timeout(15)
class ScriptEditorControllerTest {
    private final InMemoryContractFixture fixture = new InMemoryContractFixture();
    private final org.panelweft.api.Session session = fixture.reset();
    private final StructureFlowDouble books = new StructureFlowDouble();
    private final ScriptSaveFlowDouble flows = new ScriptSaveFlowDouble(books, books);
    private final StructuredDraftDouble drafts = new StructuredDraftDouble();
    private final ProjectFlowDouble projects = new ProjectFlowDouble();
    private final ManualUiScheduler ui = new ManualUiScheduler();

    private final Ref novelV1 = books.seedNovel("长夜将明", "原文正文",
            new StructureFlowDouble.ChapterSeed("第一章 初雪", "上章正文"),
            new StructureFlowDouble.ChapterSeed("第二章 旧站", "下章正文"));
    private final List<ChapterEntry> chapters = books.entriesOf(novelV1);

    private ScriptEditorController newDraft() {
        var controller = ScriptEditorController.newDraft(session, new DraftId(UUID.randomUUID()), flows, books,
                flows, drafts, projects, ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        return controller;
    }

    private ScriptEditorController open(Ref script) {
        var controller = ScriptEditorController.open(session, script, flows, books, flows, drafts, projects,
                ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        return controller;
    }

    private static <T> Result<T> join(java.util.concurrent.CompletionStage<Result<T>> stage) {
        return stage.toCompletableFuture().join();
    }

    private void fillValid(ScriptEditorController c) {
        c.onNameChanged("第一话 初到");
        c.onPlotChanged("雨夜抵达旧站");
    }

    @Test
    void chapterSourceLocksExactBookAndChapterAndSurvivesNovelUpgrade() {
        var controller = newDraft();
        fillValid(controller);
        var chosen = join(controller.chooseChapter(novelV1, chapters.get(1).chapter()));
        assertEquals(Status.OK, chosen.status(), String.valueOf(chosen.problem()));
        SourceSelection source = chosen.value();
        assertEquals(SourceSelection.Mode.CHAPTER, source.mode());
        assertEquals(novelV1, source.novelRef());
        assertEquals(chapters.get(1).chapter(), source.chapterRef());
        assertEquals(1, source.chapterIndex());
        assertEquals("第二章 旧站", source.chapterTitle());
        assertTrue(controller.state().sourceVerified());
        assertEquals("长夜将明", controller.state().source().novelName(), "来源显示精确原文名称与版本");

        var saved = join(controller.save());
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        AssetEdit submitted = flows.edits.getLast();
        Link sourceLink = submitted.inputs().stream().filter(l -> l.use() == Use.SOURCE).findFirst().orElseThrow();
        assertEquals(chapters.get(1).chapter(), sourceLink.input());
        assertEquals("source", sourceLink.position());
        assertEquals(novelV1, sourceLink.sourceNovel());
        assertEquals(1, sourceLink.chapterIndex());
        Ref savedRef = saved.value().versions().getFirst().saved();

        // Upgrading the novel does not move the old script source.
        books.advanceNovel(novelV1, "长夜将明", null, List.of(chapters.get(0)));
        int writesBeforeReopen = flows.writes.size();
        controller.close();
        var reopened = open(savedRef);
        assertTrue(reopened.loaded());
        assertEquals(SourceSelection.Mode.CHAPTER, reopened.state().source().mode());
        assertEquals(novelV1, reopened.state().source().novelRef());
        assertEquals(chapters.get(1).chapter(), reopened.state().source().chapterRef());
        assertEquals(1, reopened.state().source().chapterIndex());
        assertEquals("第二章 旧站", reopened.state().source().chapterTitle());
        assertEquals("长夜将明", reopened.state().source().novelName(),
                "重开历史脚本仍定位到原书版及章节");
        assertTrue(reopened.state().sourceVerified());
        assertFalse(reopened.dirty());
        assertEquals(writesBeforeReopen, flows.writes.size(), "重开不产生写入");
        reopened.close();
    }

    @Test
    void storedSourceChapterMissingOrWrongIndexBlocksSaveWithoutWrites() {
        Ref missingChapter = new Ref(new org.panelweft.api.AssetId(UUID.randomUUID()),
                new org.panelweft.api.VersionId(UUID.randomUUID()));
        Link missingLink = new Link(missingChapter, Use.SOURCE, "source", null, novelV1, 0);
        Ref missingScript = flows.seedScript("缺章脚本", "旧剧情", "", "", List.of(missingLink));
        var missing = open(missingScript);
        assertEquals(SourceSelection.Mode.CHAPTER, missing.state().source().mode());
        assertFalse(missing.state().sourceVerified(), "章节不存在时不得视为已核对");
        missing.onPlotChanged("保留的新剧情");
        int writesBefore = flows.writes.size();
        var blocked = join(missing.save());
        assertEquals(Status.FAILED, blocked.status());
        assertEquals(Code.INVALID_ARGUMENT, blocked.problem().code());
        assertEquals("source", blocked.problem().location());
        assertEquals(writesBefore, flows.writes.size(), "来源无效零提交");
        assertEquals("保留的新剧情", missing.state().plot());
        missing.close();

        // The chapter exists in the old book version but at a different zero-based position.
        Link wrongIndex = new Link(chapters.get(1).chapter(), Use.SOURCE, "source", null, novelV1, 0);
        Ref wrongScript = flows.seedScript("错序脚本", "旧剧情", "", "", List.of(wrongIndex));
        var wrong = open(wrongScript);
        assertFalse(wrong.state().sourceVerified(), "章序不匹配按无效来源阻止");
        var wrongSave = join(wrong.save());
        assertEquals(Status.FAILED, wrongSave.status());
        assertEquals("source", wrongSave.problem().location());
        assertEquals(writesBefore, flows.writes.size());
        // Re-selecting the exact chapter restores the verified position and allows saving.
        assertEquals(Status.OK, join(wrong.chooseChapter(novelV1,
                chapters.get(1).chapter())).status());
        assertTrue(wrong.state().sourceVerified());
        assertEquals("长夜将明", wrong.state().source().novelName());
        assertEquals(Status.OK, join(wrong.save()).status());
        wrong.close();
    }

    @Test
    void wholeNovelSourceAndInvalidChapterKeepPreviousSelection() {
        var controller = newDraft();
        fillValid(controller);
        assertEquals(Status.OK, join(controller.chooseWholeNovel(novelV1)).status());
        assertEquals(SourceSelection.Mode.WHOLE_NOVEL, controller.state().source().mode());
        assertEquals(novelV1, controller.state().source().novelRef());

        Ref wrongChapter = new Ref(chapters.get(0).chapter().asset(),
                new org.panelweft.api.VersionId(UUID.randomUUID()));
        var bad = join(controller.chooseChapter(novelV1, wrongChapter));
        assertEquals(Status.FAILED, bad.status());
        assertEquals(Code.INVALID_ARGUMENT, bad.problem().code());
        assertEquals("source", bad.problem().location());
        assertEquals(SourceSelection.Mode.WHOLE_NOVEL, controller.state().source().mode(),
                "无效章节保留原有来源");
        assertEquals("雨夜抵达旧站", controller.state().plot());

        var badIndex = join(controller.chooseChapterAt(novelV1, 5));
        assertEquals(Status.FAILED, badIndex.status());
        assertEquals(SourceSelection.Mode.WHOLE_NOVEL, controller.state().source().mode());

        var saved = join(controller.save());
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        Link sourceLink = flows.edits.getLast().inputs().stream()
                .filter(l -> l.use() == Use.SOURCE).findFirst().orElseThrow();
        assertEquals(novelV1, sourceLink.input());
        assertNull(sourceLink.sourceNovel());
        assertNull(sourceLink.chapterIndex());
    }

    @Test
    void blankNameAndEmptyContentBlockLocallyWithoutAnyWrite() {
        var controller = newDraft();
        assertEquals(Status.OK, join(controller.chooseWholeNovel(novelV1)).status());
        controller.onPlotChanged("   ");
        controller.onActionChanged("");
        controller.onDialogueChanged("  ");
        controller.onNameChanged("   ");
        var noName = join(controller.save());
        assertEquals(Status.FAILED, noName.status());
        assertEquals(Code.INVALID_ARGUMENT, noName.problem().code());
        assertEquals("name", noName.problem().location());
        assertEquals(0, flows.writes.size());

        controller.onNameChanged("第一话");
        var noContent = join(controller.save());
        assertEquals(Status.FAILED, noContent.status());
        assertEquals(Code.INVALID_ARGUMENT, noContent.problem().code());
        assertEquals("content", noContent.problem().location());
        assertEquals(0, flows.writes.size());
        assertEquals("第一话", controller.state().name(), "保留输入");

        controller.onDialogueChanged("小安：到了。");
        assertEquals(Status.OK, join(controller.save()).status());
        assertEquals(1, flows.writes.size());
    }

    @Test
    void referencesCheckUseKindAndMaterialRulesThenSaveExactVersions() {
        Ref r1v1 = flows.seedText(Kind.CHARACTER, "小安", "圆形");
        Ref r1v2 = flows.reviseText(r1v1, "小安", "菱形");
        Ref scene = flows.seedText(Kind.SCENE, "旧车站", "雨棚");
        Ref prop = flows.seedText(Kind.PROP, "旧钥匙", "铜");
        Ref image = flows.seedImage("素材图");
        Ref frame = flows.seedFrame("画格图");
        Ref otherScript = flows.seedScript("旧脚本", "剧情", "", "", List.of());

        var controller = newDraft();
        fillValid(controller);
        var slot = join(controller.addReference(r1v1, Use.CHARACTER, "主角"));
        assertEquals(Status.OK, slot.status(), String.valueOf(slot.problem()));
        assertEquals("ref-1", slot.value().position());
        assertEquals(r1v1, slot.value().ref(), "历史版仍按所选确切版本引用");
        assertEquals(1, slot.value().versionNumber());

        // Same ref+use is rejected; same ref with wrong use is rejected by detail kind check.
        assertEquals(Status.FAILED, join(controller.addReference(r1v1, Use.CHARACTER)).status());
        var wrongUse = join(controller.addReference(r1v1, Use.SCENE));
        assertEquals(Status.FAILED, wrongUse.status());
        assertEquals(Code.INVALID_ARGUMENT, wrongUse.problem().code());
        assertEquals(Code.INVALID_ARGUMENT, join(controller.addReference(r1v1, Use.MATERIAL)).problem().code());
        assertEquals(Code.INVALID_ARGUMENT, join(controller.addReference(r1v1, Use.SOURCE)).problem().code());
        assertEquals(Code.INVALID_ARGUMENT, join(controller.addReference(otherScript, Use.SCRIPT)).problem().code());

        assertEquals(Status.OK, join(controller.addReference(scene, Use.SCENE)).status());
        assertEquals(Status.OK, join(controller.addReference(prop, Use.PROP)).status());
        assertEquals(Status.OK, join(controller.addReference(image, Use.MATERIAL)).status());
        assertEquals(Status.OK, join(controller.addReference(frame, Use.MATERIAL)).status());
        assertEquals(5, controller.state().references().size());

        // Staged removal keeps the link until the formal save succeeds.
        LinkSlot sceneSlot = controller.state().references().stream()
                .filter(s -> s.ref().equals(scene)).findFirst().orElseThrow();
        controller.toggleReferenceRemoval(sceneSlot);
        var saved = join(controller.save());
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        List<Link> links = flows.edits.getLast().inputs();
        assertTrue(links.stream().anyMatch(l -> l.input().equals(r1v1) && l.use() == Use.CHARACTER
                && "主角".equals(l.note())));
        assertTrue(links.stream().anyMatch(l -> l.input().equals(prop) && l.use() == Use.PROP));
        assertTrue(links.stream().anyMatch(l -> l.input().equals(image) && l.use() == Use.MATERIAL));
        assertTrue(links.stream().anyMatch(l -> l.input().equals(frame) && l.use() == Use.MATERIAL));
        assertFalse(links.stream().anyMatch(l -> l.input().equals(scene)), "移除引用在保存前保留、保存后不提交");
        assertTrue(flows.contentOf(saved.value().versions().getFirst().saved()) instanceof TextContent t
                && t.text().equals("雨夜抵达旧站"));
        // Selecting a later version of the same character does not rewrite the old reference.
        assertNotEquals(r1v1, r1v2);
        var reloaded = open(saved.value().versions().getFirst().saved());
        assertTrue(reloaded.state().references().stream().anyMatch(s -> s.ref().equals(r1v1)));
        reloaded.close();
    }

    @Test
    void duplicateNameConfirmAndVersionConflictRebaseKeepInputAndOldVersions() {
        Ref existing = flows.seedScript("第一话 初到", "旧剧情", "", "", List.of());
        var controller = newDraft();
        controller.onNameChanged("第一话 初到");
        controller.onPlotChanged("新剧情");
        var check = join(controller.save());
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.DUPLICATE_NAME, check.problem().code());
        assertFalse(check.problem().matches().isEmpty());
        assertEquals(1, flows.versionCount(existing.asset()), "重名不写正式版");
        assertEquals("新剧情", controller.state().plot(), "保留输入");
        var confirmed = join(controller.confirmDuplicate());
        assertEquals(Status.OK, confirmed.status(), String.valueOf(confirmed.problem()));
        assertEquals(1, flows.versionCount(existing.asset()), "确认后新建独立脚本资产");
        assertNotEquals(existing.asset(), controller.assetId());
        assertEquals(1, flows.versionCount(controller.assetId()));
        assertFalse(controller.dirty());
        controller.close();

        Ref v1 = flows.seedScript("第二话", "旧剧情", "", "", List.of());
        var editor = open(v1);
        editor.onPlotChanged("本地修改");
        Ref v2 = flows.revise(v1, "第二话", new TextContent("别人改的", "", ""), List.of());
        var conflict = join(editor.save());
        assertEquals(Status.CHECK, conflict.status());
        assertEquals(Code.VERSION_CONFLICT, conflict.problem().code());
        assertEquals(v2, conflict.problem().differences().getFirst().current());
        assertEquals("本地修改", editor.state().plot(), "冲突保留本地输入");
        assertEquals(2, flows.versionCount(v1.asset()), "冲突不增版");
        assertEquals(Status.OK, join(editor.loadRebasePreview()).status());
        var rebased = join(editor.rebaseAndSave());
        assertEquals(Status.OK, rebased.status(), String.valueOf(rebased.problem()));
        assertEquals(3, flows.versionCount(v1.asset()));
        assertEquals("本地修改", ((TextContent) flows.contentOf(rebased.value().versions().getFirst().saved())).text());
        assertEquals(v2, flows.edits.getLast().base());
        assertNotNull(flows.contentOf(v1), "旧版保留");
        editor.close();
    }

    @Test
    void cycleAndSelfReferenceFailWithCyclePathAndKeepInput() {
        // 甲1 already references shot1; shot1 must not reference 甲1 back.
        Ref shot1 = flows.seedText(Kind.SHOT, "分镜1", "描述");
        Ref jia1 = flows.seed(Kind.CHARACTER, "甲1", new TextContent("", "", ""),
                List.of(new Link(shot1, Use.MATERIAL, "ref-1", null, null, null)));
        Ref script1 = flows.seedScript("脚本1", "剧情", "", "", List.of());
        // Script 1 -> 甲1 -> Shot 1 is legal because Shot 1 has no path back to Script 1.
        var editor = open(script1);
        editor.onPlotChanged("改剧情");
        assertEquals(Status.OK, join(editor.addReference(jia1, Use.CHARACTER)).status());
        var ok = join(editor.save());
        assertEquals(Status.OK, ok.status(), String.valueOf(ok.problem()));
        editor.close();

        // Now make shot1 reference script1 (legal path script1 -> jia1 -> shot1 would cycle if shot1 -> script1).
        // Reopen script1 and reference shot1: 甲1 -> shot1 is not a cycle unless shot1 reaches script1.
        Ref script2 = flows.seedScript("脚本2", "剧情", "", "", List.of());
        var editor2 = open(script2);
        editor2.onPlotChanged("借鉴甲1");
        assertEquals(Status.OK, join(editor2.addReference(jia1, Use.CHARACTER)).status());
        assertEquals(Status.OK, join(editor2.save()).status(), "无返回路径时允许借鉴甲1");
        editor2.close();

        // Build the closed loop: shot2 references 甲1, and a script references shot2 -> script -> ... no cycle.
        // Direct cycle: script3 references 甲1 where 甲1 references script3.
        Ref script3 = flows.seedScript("脚本3", "剧情", "", "", List.of());
        Ref jia2 = flows.seed(Kind.CHARACTER, "甲2", new TextContent("", "", ""),
                List.of(new Link(script3, Use.MATERIAL, "ref-1", null, null, null)));
        var loop = open(script3);
        loop.onPlotChanged("闭环测试");
        assertEquals(Status.OK, join(loop.addReference(jia2, Use.CHARACTER)).status());
        var cycle = join(loop.save());
        assertEquals(Status.FAILED, cycle.status());
        assertEquals(Code.REFERENCE_CYCLE, cycle.problem().code());
        assertFalse(cycle.problem().cycle().isEmpty(), "展示闭环路径");
        assertEquals(1, flows.versionCount(script3.asset()), "成环不写正式版");
        assertEquals("闭环测试", loop.state().plot(), "保留输入");
        assertEquals(1, loop.state().references().size(), "保留引用槽位");
        // Removing the cyclic reference makes the save succeed.
        loop.toggleReferenceRemoval(loop.state().references().getFirst());
        assertEquals(Status.OK, join(loop.save()).status());
        loop.close();
    }

    @Test
    void draftAutosaveRestoreKeepsExactSourceAndDoesNotCreateVersions() {
        Ref r1 = flows.seedText(Kind.CHARACTER, "小安", "圆形");
        var controller = newDraft();
        controller.onNameChanged("草稿脚本");
        controller.onPlotChanged("草稿剧情");
        assertEquals(Status.OK, join(controller.chooseChapter(novelV1, chapters.get(0).chapter())).status());
        assertEquals(Status.OK, join(controller.addReference(r1, Use.CHARACTER)).status());
        ui.fireAll();
        var draftId = controller.draftId();
        var stored = drafts.stored(draftId);
        assertNotNull(stored);
        assertTrue(stored.edit() instanceof AssetEdit edit && edit.kind() == Kind.SCRIPT);
        assertEquals(0, flows.writes.size(), "暂存不写正式版");
        controller.close();

        var restored = ScriptEditorController.openDraft(session, draftId, flows, books, flows, drafts, projects,
                ui, () -> true, null);
        restored.loading().toCompletableFuture().join();
        assertTrue(restored.loaded());
        assertTrue(restored.dirty());
        assertEquals("草稿脚本", restored.state().name());
        assertEquals("草稿剧情", restored.state().plot());
        assertEquals(SourceSelection.Mode.CHAPTER, restored.state().source().mode());
        assertEquals(chapters.get(0).chapter(), restored.state().source().chapterRef());
        assertEquals(1, restored.state().references().size());
        assertEquals(r1, restored.state().references().getFirst().ref());
        assertEquals(0, flows.writes.size());
        assertEquals(SaveStatus.DIRTY, restored.saveStatus());

        var discarded = join(restored.discardConfirmed());
        assertEquals(Status.OK, discarded.status());
        assertFalse(restored.dirty());
        assertFalse(drafts.hasDraft(draftId));
        restored.close();
    }

    @Test
    void saveFailureKeepsInputAndLostReplyIsVerifiedByOriginalKey() {
        Ref r1 = flows.seedText(Kind.CHARACTER, "小安", "圆形");
        var controller = newDraft();
        fillValid(controller);
        assertEquals(Status.OK, join(controller.addReference(r1, Use.CHARACTER)).status());
        flows.nextSave(EditorResults.failed(Code.PERSISTENCE_ERROR, "写失败"));
        var failed = join(controller.save());
        assertEquals(Status.FAILED, failed.status());
        assertEquals("第一话 初到", controller.state().name());
        assertEquals(1, controller.state().references().size());
        assertEquals(SaveStatus.FAILED, controller.saveStatus());

        flows.loseNextSaveReply();
        var lost = join(controller.save());
        assertEquals(Status.UNKNOWN, lost.status());
        assertTrue(controller.hasPendingUnknown());
        int writes = flows.writes.size();
        var again = join(controller.save());
        assertEquals(Status.UNKNOWN, again.status());
        assertEquals(writes, flows.writes.size(), "未决期间不重复提交");
        var verified = join(controller.verifyUnknown());
        assertEquals(Status.OK, verified.status(), String.valueOf(verified.problem()));
        assertFalse(controller.hasPendingUnknown());
        assertEquals(1, flows.versionCount(flows.current(controller.assetId()).asset()));
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
        controller.close();
    }
}

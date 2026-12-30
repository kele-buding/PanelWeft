package org.panelweft.editor;

import java.util.List;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.panelweft.api.Change;
import org.panelweft.api.ChapterEntry;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.NovelEdit;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.editor.model.ChapterDraft;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.NovelEditorController;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.StructureFlowDouble;
import org.panelweft.editor.support.StructuredDraftDouble;
import org.panelweft.testing.InMemoryContractFixture;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A-S4-01 / T25/T44/T45 fault samples: a chapter current pointer moves again during
 * rebase and a structure Pareto transaction is interrupted. Local order/text/drafts
 * stay intact, no half version is written, and only an explicit second rebase commits.
 */
@Timeout(15)
class D8ChapterFaultTest {
    private record Wiring(InMemoryContractFixture fixture, org.panelweft.api.Session session,
                          StructureFlowDouble structures, StructuredDraftDouble drafts,
                          ManualUiScheduler ui, Ref novelV1, List<ChapterEntry> entries) { }

    private Wiring wiring() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var structures = new StructureFlowDouble(fixture.queries());
        var drafts = new StructuredDraftDouble();
        var ui = new ManualUiScheduler();
        Ref novel = structures.seedNovel("长夜将明", "原文",
                new StructureFlowDouble.ChapterSeed("第一章 初雪", "上章正文"),
                new StructureFlowDouble.ChapterSeed("第二章 旧站", "下章正文"));
        return new Wiring(fixture, session, structures, drafts, ui, novel, structures.entriesOf(novel));
    }

    private NovelEditorController open(Wiring w) {
        var controller = NovelEditorController.open(w.session(), w.novelV1(), w.structures(), w.structures(),
                w.fixture().commands(), w.drafts(), w.fixture().projects(), w.ui(), () -> true, null);
        controller.loading().toCompletableFuture().join();
        return controller;
    }

    private static <T> Result<T> join(CompletionStage<Result<T>> stage) {
        return stage.toCompletableFuture().join();
    }

    @Test
    void chapterPointerMovesAgainDuringRebasePromptsAgainAndKeepsInputAndDraft() {
        var w = wiring();
        var controller = open(w);
        ChapterDraft down = controller.state().chapters().get(1);
        Ref chDown1 = down.baseM();
        assertEquals(Status.OK, controller.editBody(down.local(), "本地修改").status());
        Ref c2 = w.structures().reviseChapter(chDown1, "第二章 旧站", "第二版正文");

        var check = join(controller.save());
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.VERSION_CONFLICT, check.problem().code());
        assertEquals(c2, check.problem().differences().getFirst().current());

        // The chapter pointer moves again before the user confirms the rebase.
        Ref c3 = w.structures().reviseChapter(c2, "第二章 旧站", "第三版正文");
        var stale = join(controller.rebaseAndSave());
        assertEquals(Status.CHECK, stale.status(), "指针再变必须重新提示而不是静默覆盖");
        assertEquals(Code.VERSION_CONFLICT, stale.problem().code());
        Change change = stale.problem().differences().getFirst();
        assertEquals(c2, change.seen());
        assertEquals(c3, change.current());
        assertEquals(1, w.structures().novelVersionCount(w.novelV1()), "旧基准未写入");
        assertEquals(3, w.structures().chapterVersionCount(chDown1), "没有半份章版本");
        assertEquals("本地修改", controller.state().chapter(down.local()).body(), "本地正文保留");
        assertTrue(controller.dirty());
        assertEquals(SaveStatus.CHECK, controller.saveStatus());
        w.ui().fireAll();
        var stored = w.drafts().stored(controller.draftId());
        assertNotNull(stored, "冲突后的本地整书草稿保留");
        assertInstanceOf(NovelEdit.class, stored.edit());
        assertTrue(((NovelEdit) stored.edit()).chapters().stream()
                .anyMatch(c -> "本地修改".equals(c.body())), "草稿保存本地输入");

        // Explicit second rebase adopts C3 and commits one whole-book version.
        var fixed = join(controller.rebaseAndSave());
        assertEquals(Status.OK, fixed.status(), String.valueOf(fixed.problem()));
        assertEquals(2, w.structures().novelVersionCount(w.novelV1()));
        assertEquals(4, w.structures().chapterVersionCount(chDown1));
        assertEquals(c3, w.structures().edits.getLast().chapters().get(1).base());
        assertEquals("本地修改", w.structures().body(w.structures()
                .entriesOf(w.structures().currentNovel(w.novelV1())).get(1).chapter()));
        assertFalse(controller.dirty());
        controller.close();
    }

    @Test
    void interruptedCommitKeepsOrderBodyDraftAndWritesNoPartialVersion() {
        var w = wiring();
        var controller = open(w);
        ChapterDraft up = controller.state().chapters().get(0);
        assertEquals(Status.OK, controller.editBody(up.local(), "上章新正文").status());
        var added = controller.addChapter();
        assertEquals(Status.OK, added.status());
        DraftId newLocal = added.value().local();
        assertEquals(Status.OK, controller.renameChapter(newLocal, "末章").status());
        assertEquals(Status.OK, controller.editBody(newLocal, "末章正文").status());
        assertEquals(Status.OK, controller.moveChapterUp(2).status());
        w.ui().fireAll();
        assertNotNull(w.drafts().stored(controller.draftId()));

        w.structures().nextSaveNovel(EditorResults.failed(Code.PERSISTENCE_ERROR, "事务中断"));
        var failed = join(controller.save());
        assertEquals(Status.FAILED, failed.status());
        assertEquals(Code.PERSISTENCE_ERROR, failed.problem().code());
        assertEquals(1, w.structures().novelVersionCount(w.novelV1()), "中断不产生半份书版");
        assertEquals(1, w.structures().chapterVersionCount(w.entries().get(0).chapter()), "中断不产生半份章版");
        assertEquals(List.of(up.local(), newLocal, controller.state().chapters().get(2).local()),
                controller.state().chapters().stream().map(ChapterDraft::local).toList(), "章序保留");
        assertEquals("上章新正文", controller.state().chapter(up.local()).body());
        assertEquals("末章正文", controller.state().chapter(newLocal).body());
        assertTrue(controller.dirty());
        w.ui().fireAll();
        var stored = w.drafts().stored(controller.draftId());
        assertNotNull(stored, "失败后草稿仍保留完整调整");
        NovelEdit draft = (NovelEdit) stored.edit();
        assertEquals(3, draft.chapters().size());
        assertEquals("末章正文", draft.chapters().get(1).body());

        var retried = join(controller.save());
        assertEquals(Status.OK, retried.status(), String.valueOf(retried.problem()));
        assertEquals(2, w.structures().novelVersionCount(w.novelV1()));
        controller.close();
    }
}

package org.panelweft.editor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.Binding;
import org.panelweft.api.ChapterEdit;
import org.panelweft.api.Code;
import org.panelweft.api.NovelEdit;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Span;
import org.panelweft.api.Status;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.model.TextReadLimits;
import org.panelweft.editor.service.TxtImportController;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.StructureFlowDouble;
import org.panelweft.editor.support.StructuredDraftDouble;
import org.panelweft.testing.InMemoryContractFixture;

import static org.junit.jupiter.api.Assertions.*;

class TxtImportControllerTest {
    @TempDir Path tempDir;

    private record Wiring(TxtImportController controller, StructureFlowDouble structures,
                          StructuredDraftDouble drafts, ManualUiScheduler ui, InMemoryContractFixture fixture) { }

    private Wiring wiring(TextReadLimits limits) {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var structures = new StructureFlowDouble();
        var drafts = new StructuredDraftDouble();
        var ui = new ManualUiScheduler();
        var controller = new TxtImportController(session, fixture.commands(), structures, drafts,
                fixture.projects(), fixture.tasks(), ui, () -> true, null, limits);
        return new Wiring(controller, structures, drafts, ui, fixture);
    }

    @Test
    void singleChapterImportBuildsValidateNovelEditAndBindsResult() throws Exception {
        var w = wiring(TextReadLimits.DEFAULT);
        Path file = tempDir.resolve("长夜将明.txt");
        String source = "第一段\r\n第二段\n第三段";
        Files.writeString(file, source, StandardCharsets.UTF_8);

        assertFalse(w.controller().canConfirm());
        var missing = w.controller().confirmImport().toCompletableFuture().join();
        assertEquals(Status.FAILED, missing.status());
        assertTrue(w.structures().writes.isEmpty(), "未读取不能提交");

        w.controller().chooseFile(file);
        assertEquals("长夜将明", w.controller().name());
        Result<String> read = w.controller().readSource().toCompletableFuture().join();
        assertEquals(Status.OK, read.status());
        assertTrue(w.controller().previewing());
        assertEquals(source, w.controller().source());
        assertEquals("第一章", w.controller().chapterTitle());
        assertTrue(w.controller().canConfirm());

        w.controller().onNameChanged("  长夜将明  ");
        w.controller().onChapterTitleChanged("初雪");
        w.controller().onSourceNoteChanged("   ");
        w.controller().onChangeNoteChanged(" 外部导入 ");
        var confirmed = w.controller().confirmImport().toCompletableFuture().join();
        assertEquals(Status.OK, confirmed.status(), String.valueOf(confirmed.problem()));
        assertEquals(1, w.structures().writes.size());
        assertEquals(1, w.structures().edits.size());

        NovelEdit edit = w.structures().edits.getFirst();
        assertNull(edit.base());
        assertEquals("长夜将明", edit.name());
        assertEquals(source, edit.source());
        assertNull(edit.sourceNote());
        assertEquals("外部导入", edit.changeNote());
        assertTrue(edit.removed().isEmpty());
        assertEquals(1, edit.chapters().size());
        ChapterEdit chapter = edit.chapters().getFirst();
        assertEquals("初雪", chapter.title());
        assertEquals(source, chapter.body());
        assertEquals(new Span(0, source.length()), chapter.original());
        assertNull(chapter.base());
        assertEquals(w.controller().chapterDraftId(), chapter.local());

        Receipt receipt = confirmed.value();
        assertEquals(2, receipt.versions().size());
        Binding root = receipt.versions().getFirst();
        assertEquals(w.controller().draftId(), root.local());
        assertEquals(root.saved(), w.controller().savedRef());
        assertEquals(1, root.versionNumber());
        Binding chapterBinding = receipt.versions().get(1);
        assertEquals(w.controller().chapterDraftId(), chapterBinding.local());
        assertEquals(chapterBinding.saved(), w.controller().savedChapterRef());
        assertTrue(w.controller().imported());
        assertEquals(SaveStatus.SAVED, w.controller().saveStatus());
        assertFalse(w.controller().canConfirm());
        assertEquals(w.controller().sequence(), w.structures().writes.getFirst().submitted().sequence());

        var detail = w.fixture().queries().detail(new org.panelweft.api.Query(w.controller().session(),
                java.util.UUID.randomUUID()), w.controller().savedRef()).toCompletableFuture().join();
        // The structure double owns the saved novel; the public fixture only knows its seed table.
        assertNotNull(detail);
        assertEquals(w.fixture().inspect(w.controller().session().project()).versions(), 2,
                "导入不经过文本夹具写表");
    }

    @Test
    void blankNameOrChapterTitleBlocksBeforeAnyWrite() throws Exception {
        var w = wiring(TextReadLimits.DEFAULT);
        Path file = tempDir.resolve("book.txt");
        Files.writeString(file, "正文", StandardCharsets.UTF_8);
        w.controller().chooseFile(file);
        w.controller().readSource().toCompletableFuture().join();
        w.controller().onNameChanged("  ");
        var noName = w.controller().confirmImport().toCompletableFuture().join();
        assertEquals(Status.FAILED, noName.status());
        assertEquals(Code.INVALID_ARGUMENT, noName.problem().code());
        assertEquals("name", noName.problem().location());
        assertTrue(w.structures().writes.isEmpty());

        w.controller().onNameChanged("书名");
        w.controller().onChapterTitleChanged("");
        var noTitle = w.controller().confirmImport().toCompletableFuture().join();
        assertEquals(Status.FAILED, noTitle.status());
        assertEquals("chapterTitle", noTitle.problem().location());
        assertTrue(w.structures().writes.isEmpty());
    }

    @Test
    void invalidOrOversizedTxtLeavesNoPreviewAndNoSave() throws Exception {
        var w = wiring(new TextReadLimits(10, 100));
        Path bad = tempDir.resolve("bad.txt");
        Files.write(bad, new byte[]{0x41, (byte) 0xFF, 0x42});
        w.controller().chooseFile(bad);
        Result<String> invalid = w.controller().readSource().toCompletableFuture().join();
        assertEquals(Status.FAILED, invalid.status());
        assertNotNull(w.controller().readProblem());
        assertFalse(w.controller().previewing());
        assertNull(w.controller().source());
        assertFalse(w.controller().canConfirm());

        Path big = tempDir.resolve("big.txt");
        Files.writeString(big, "0123456789ABCDEF", StandardCharsets.UTF_8);
        w.controller().chooseFile(big);
        Result<String> oversize = w.controller().readSource().toCompletableFuture().join();
        assertEquals(Status.FAILED, oversize.status());
        assertEquals(Code.INVALID_ARGUMENT, oversize.problem().code());
        assertFalse(w.controller().previewing());
        assertTrue(w.structures().writes.isEmpty());
    }

    @Test
    void cancelAfterPreviewDiscardsDraftAndCreatesNoAsset() throws Exception {
        var w = wiring(TextReadLimits.DEFAULT);
        Path file = tempDir.resolve("cancel.txt");
        Files.writeString(file, "一\n二", StandardCharsets.UTF_8);
        w.controller().chooseFile(file);
        w.controller().readSource().toCompletableFuture().join();
        w.controller().onNameChanged("准备取消");
        // An autosave triggered by the scheduler writes a draft; cancel must discard it.
        w.ui().fireAll();
        assertTrue(w.drafts().hasDraft(w.controller().draftId()));

        w.controller().cancel();
        w.ui().fireAll();
        assertFalse(w.controller().previewing());
        assertFalse(w.controller().canConfirm());
        assertFalse(w.drafts().hasDraft(w.controller().draftId()));
        assertTrue(w.structures().writes.isEmpty());
        assertEquals(Status.FAILED, w.controller().confirmImport().toCompletableFuture().join().status());
    }

    @Test
    void duplicateNovelNameCheckCanBeConfirmedWithNewOperationAndEvidence() throws Exception {
        var w = wiring(TextReadLimits.DEFAULT);
        w.structures().seedNovel("重名书", "旧文", new StructureFlowDouble.ChapterSeed("第一章", "旧文"));
        Path file = tempDir.resolve("重名书.txt");
        Files.writeString(file, "新文", StandardCharsets.UTF_8);
        w.controller().chooseFile(file);
        w.controller().readSource().toCompletableFuture().join();

        var check = w.controller().confirmImport().toCompletableFuture().join();
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.DUPLICATE_NAME, check.problem().code());
        assertNotNull(w.controller().pendingCheck());
        assertEquals(1, w.structures().writes.size(), "CHECK 不写入");

        w.controller().onChangeNoteChanged("改了备注");
        assertNull(w.controller().pendingCheck(), "编辑使旧确认失效");
        var stale = w.controller().confirmDuplicate().toCompletableFuture().join();
        assertEquals(Status.FAILED, stale.status());
        assertEquals(Code.STATE_CONFLICT, stale.problem().code());

        var fresh = w.controller().confirmImport().toCompletableFuture().join();
        assertEquals(Status.CHECK, fresh.status());
        var ok = w.controller().confirmDuplicate().toCompletableFuture().join();
        assertEquals(Status.OK, ok.status(), String.valueOf(ok.problem()));
        assertEquals(3, w.structures().writes.size(), "重试与确认各使用新操作号");
        assertNotEquals(w.structures().writes.get(1).id(), w.structures().writes.get(2).id());
        assertNotNull(w.structures().writes.get(2).confirmed());
        assertTrue(w.controller().imported());
        assertEquals(1, w.structures().novelVersionCount(w.controller().savedRef()));
    }

    @Test
    void failedImportKeepsPreviewAndAllowsNewOperationRetry() throws Exception {
        var w = wiring(TextReadLimits.DEFAULT);
        Path file = tempDir.resolve("失败重试.txt");
        Files.writeString(file, "正文", StandardCharsets.UTF_8);
        w.controller().chooseFile(file);
        w.controller().readSource().toCompletableFuture().join();
        w.structures().nextSaveNovel(w.structures().queueFailure(Code.PERSISTENCE_ERROR));
        var failed = w.controller().confirmImport().toCompletableFuture().join();
        assertEquals(Status.FAILED, failed.status());
        assertTrue(w.controller().previewing());
        assertEquals("正文", w.controller().source());
        assertFalse(w.controller().imported());
        assertTrue(w.controller().canConfirm());

        var retried = w.controller().confirmImport().toCompletableFuture().join();
        assertEquals(Status.OK, retried.status());
        assertEquals(2, w.structures().writes.size());
        assertNotEquals(w.structures().writes.get(0).id(), w.structures().writes.get(1).id());
    }
}

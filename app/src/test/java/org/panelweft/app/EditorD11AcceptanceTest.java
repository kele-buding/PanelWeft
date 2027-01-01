package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.editor.model.ImportItemInput;
import org.panelweft.editor.model.TextReadLimits;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.ImageImportController;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.editor.service.TxtImportController;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

/**
 * D11 A-S4-07 local Windows pre-check with real Core: Chinese/space project, file and asset
 * paths; imported TXT title and CRLF/LF newlines stay exact after a real restart; the exact
 * image version referenced by a scene stays unchanged after reopening. The same-version
 * lead package and macOS device are tracked separately as blocked items in the D10/D11 record.
 */
@Timeout(90)
class EditorD11AcceptanceTest {
    @TempDir Path home;
    private ProjectRuntime runtime;

    @AfterEach
    void tearDown() {
        if (runtime != null) runtime.close();
    }

    private Query query(Session session) { return new Query(session, randomUUID()); }

    private static <T> T ok(java.util.concurrent.CompletionStage<Result<T>> stage) {
        var result = stage.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
        assertEquals(Status.OK, result.status(), () ->
                result.problem() == null ? "null" : result.problem().code() + ":" + result.problem().message());
        return result.value();
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail("等待真实 Core 结果超时");
            try {
                Thread.sleep(5);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail("等待被中断");
            }
        }
    }

    private final class TestUi implements UiScheduler {
        private final List<Task> tasks = new ArrayList<>();
        private record Task(Runnable action, ScheduledHandle handle) { }
        private final class Handle implements ScheduledHandle {
            private boolean cancelled;
            @Override public void cancel() { cancelled = true; }
        }
        @Override public void run(Runnable action) { action.run(); }
        @Override public ScheduledHandle schedule(Runnable action, long delayMillis) {
            Handle handle = new Handle();
            tasks.add(new Task(() -> { if (!handle.cancelled) action.run(); }, handle));
            return handle;
        }
        void fireAll() {
            var due = List.copyOf(tasks);
            tasks.clear();
            for (Task task : due) task.action().run();
        }
    }

    private Path png(String name, int rgb) throws Exception {
        Path file = home.resolve(name);
        BufferedImage image = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, rgb);
        ImageIO.write(image, "png", file.toFile());
        return file;
    }

    @Test
    void realCoreChineseSpacePathImportReopenKeepsTitleNewlinesAndExactImageVersion() throws Exception {
        runtime = new ProjectRuntime(home.resolve("状态 目录 空格"), List.of());
        Path projectDir = home.resolve("项目 资料 中文 空格 路径");
        DemoProject.seed(runtime, projectDir);
        Session session = ok(runtime.current()).orElseThrow().session();
        var ui = new TestUi();
        var tasks = new LocalTaskManager(() -> Optional.of(session), Runnable::run, view -> { });
        try {
            // 1. Import a TXT whose path and file name contain Chinese and spaces, with CRLF and LF.
            String source = "第一段：潮声从灯塔下传来。\r\n第二段：林遥把信折成纸船。\n第三段：退潮后路一直通向小岛。\r\n";
            Path txt = home.resolve("样本 原文 回车 换行.txt");
            Files.writeString(txt, source, StandardCharsets.UTF_8);
            var importer = new TxtImportController(session, runtime.commands(), runtime.structures(),
                    runtime.drafts(), runtime.projects(), tasks, ui, () -> true, null, TextReadLimits.DEFAULT);
            importer.chooseFile(txt);
            var read = importer.readSource().toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
            assertEquals(Status.OK, read.status(), () -> String.valueOf(read.problem()));
            assertEquals(source, read.value(), "严格 UTF-8 读取保留 CRLF/LF 与中文");
            importer.onNameChanged("双端 样本 原文");
            importer.onChapterTitleChanged("第一章 潮声");
            var imported = importer.confirmImport().toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
            assertEquals(Status.OK, imported.status(), () -> String.valueOf(imported.problem()));
            Ref novelRef = importer.savedRef();
            Ref chapterRef = importer.savedChapterRef();
            assertNotNull(novelRef);
            assertNotNull(chapterRef);
            assertEquals(source,
                    ((TextContent) ok(runtime.queries().detail(query(session), chapterRef)).content()).text(),
                    "导入保存保留换行");
            importer.close();

            // 2. Import an image with Chinese/space file name and reference its exact version from a scene.
            Path imageFile = png("图片 样本 甲.png", 0x3366CC);
            var imageController = new ImageImportController(session, runtime.resources(), runtime.commands(),
                    tasks, runtime.projects(), ui, () -> true, null);
            assertEquals(Status.OK, imageController.startBatch(Kind.IMAGE,
                    List.of(ImportItemInput.of(imageFile, "图片 样本 甲"))).status());
            await(() -> !imageController.running());
            assertEquals(1, imageController.batch().successCount());
            Ref imageRef = imageController.batch().items().getFirst().savedRef();
            assertNotNull(imageRef);
            imageController.close();

            var sceneController = SettingsEditorController.newDraft(session, Kind.SCENE, new org.panelweft.api.DraftId(randomUUID()),
                    runtime.queries(), runtime.drafts(), runtime.commands(), runtime.projects(), ui,
                    () -> true, null);
            sceneController.loading().toCompletableFuture().join();
            sceneController.onNameChanged("双端 场景");
            sceneController.onDescriptionChanged("引用图片确切版本");
            assertTrue(sceneController.addReference(imageRef, "图片 样本 甲", 1));
            ui.fireAll();
            var sceneSaved = ok(sceneController.save());
            Ref sceneRef = sceneSaved.versions().getFirst().saved();
            sceneController.close();
            assertEquals(1, ok(runtime.queries().summary(query(session), novelRef.asset())).versionCount());
            assertEquals(1, ok(runtime.queries().summary(query(session), imageRef.asset())).versionCount());

            // 3. Real restart: reopen the same project directory and verify exact saved data.
            runtime.close();
            runtime = new ProjectRuntime(home.resolve("状态 目录 空格"), List.of());
            Session reopened = ok(runtime.open(null, session.project(), projectDir)).session();
            var novelSummary = ok(runtime.queries().search(new Window(query(reopened), 0, 50, null),
                    new Filter(Kind.NOVEL, "双端 样本 原文", Purpose.MANAGE, false))).items().getFirst();
            assertEquals("双端 样本 原文", novelSummary.name(), "重开后标题一致");
            var novelDetail = ok(runtime.queries().detail(query(reopened), novelSummary.current()));
            assertEquals(source, ((NovelContent) novelDetail.content()).source(), "重开后换行逐字一致");
            var chapter = ((NovelContent) novelDetail.content()).chapters().getFirst();
            assertEquals("第一章 潮声", chapter.title());
            assertEquals(source, ((TextContent) ok(runtime.queries().detail(query(reopened),
                    chapter.chapter())).content()).text(), "重开后章节正文换行一致");

            var sceneDetail = ok(runtime.queries().detail(query(reopened), sceneRef));
            assertTrue(sceneDetail.effective().stream().anyMatch(link ->
                            link.input().equals(imageRef) && link.use() == Use.REFERENCE_IMAGE),
                    "重开后场景仍引用原图片确切版本");
            assertEquals(imageRef, ok(runtime.queries().summary(query(reopened), imageRef.asset())).current(),
                    "图片用版未自动升级");
            assertEquals("图片 样本 甲", ok(runtime.queries().detail(query(reopened), imageRef)).name());
            // The existing sample content in the Chinese/space project also reopens intact.
            assertEquals("潮汐邮局", ok(runtime.current()).orElseThrow().project().name());
        } finally {
            tasks.close();
        }
    }
}

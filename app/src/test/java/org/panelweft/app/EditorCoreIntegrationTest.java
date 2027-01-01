package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.editor.model.ImportItemInput;
import org.panelweft.editor.model.ImportItemState;
import org.panelweft.editor.model.ImportPhase;
import org.panelweft.editor.model.PlanMode;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.model.ShotRow;
import org.panelweft.editor.model.SourceSelection;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.HandEditController;
import org.panelweft.editor.service.ImageImportController;
import org.panelweft.editor.service.NovelEditorController;
import org.panelweft.editor.service.PlanStepHandoff;
import org.panelweft.editor.service.ScriptEditorController;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.editor.service.ShotEditorController;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A-S4-04 / A-S4-01 / A-S3-08 / A-S4-09 real-Core integration: real SQLite project,
 * real draft/rebind/pending/receipt/plan/version services driven through module A
 * controllers with no service doubles (only a deterministic UI queue and a single
 * lost-reply wrapper around the real command service).
 */
@Timeout(60)
class EditorCoreIntegrationTest {
    @TempDir Path home;
    private Path projectDir;
    private ProjectRuntime runtime;
    private DemoProject demo;
    private Session session;

    @BeforeEach
    void setUp() {
        runtime = new ProjectRuntime(home.resolve("state"), List.of());
        projectDir = home.resolve("项目 潮汐邮局");
        demo = DemoProject.seed(runtime, projectDir);
        session = demo.session();
    }

    @AfterEach
    void tearDown() {
        if (runtime != null) runtime.close();
    }

    private Query query() { return new Query(session, randomUUID()); }

    private static <T> T ok(CompletionStage<Result<T>> stage) {
        var result = stage.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
        assertEquals(Status.OK, result.status(), () ->
                result.problem() == null ? "null" : result.problem().code() + ":" + result.problem().message());
        return result.value();
    }

    private Ref current(Kind kind, String name) {
        var batch = ok(runtime.queries().search(new Window(query(), 0, 50, null),
                new Filter(kind, name, Purpose.MANAGE, false)));
        return batch.items().stream().filter(s -> s.kind() == kind && s.name().equals(name))
                .findFirst().orElseThrow().current();
    }

    private void restart() {
        runtime.close();
        runtime = new ProjectRuntime(home.resolve("state"), List.of());
        var opened = ok(runtime.open(null, session.project(), projectDir));
        session = opened.session();
        runtime.scan().toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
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

    private void awaitDraft(DraftId id, long sequence) {
        await(() -> {
            var read = runtime.drafts().read(query(), id).toCompletableFuture().join();
            return read.status() == Status.OK && read.value().isPresent()
                    && read.value().get().head().sequence() >= sequence;
        });
    }

    private Draft draft(DraftId id) {
        var read = ok(runtime.drafts().read(query(), id));
        return read.orElseThrow();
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

    /** Delegates everything to the real command service but turns a committed stepped save into UNKNOWN. */
    private static final class LostReplyCommands implements AssetCommandService {
        private final AssetCommandService delegate;
        boolean loseNextSteppedSave;
        OpKey committedKey;
        LostReplyCommands(AssetCommandService delegate) { this.delegate = delegate; }
        @Override public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) {
            if (!loseNextSteppedSave) return delegate.save(write, edit);
            loseNextSteppedSave = false;
            var real = delegate.save(write, edit).toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
            if (real.status() == Status.OK) committedKey = real.value().key();
            return CompletableFuture.completedFuture(new Result<>(Status.UNKNOWN, null,
                    EditorResults.problem(Code.PENDING, "保存结果待核对", null)));
        }
        @Override public CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) {
            return delegate.importImage(write, image);
        }
        @Override public CompletionStage<Result<Receipt>> savePage(Write write, PageEdit page) {
            return delegate.savePage(write, page);
        }
        @Override public CompletionStage<Result<Receipt>> replaceSlots(Write write, Swap change) {
            return delegate.replaceSlots(write, change);
        }
        @Override public CompletionStage<Result<Lookup>> receipt(Query query, OpKey original) {
            return delegate.receipt(query, original);
        }
    }

    @Test
    void realCoreNovelRebaseLocksOldScriptSourceAndNewChapterStartsAtVersionOne() {
        Ref novel = current(Kind.NOVEL, "潮汐邮局");
        Ref script = current(Kind.SCRIPT, "退潮前后");
        Detail scriptBefore = ok(runtime.queries().detail(query(), script));
        Link sourceLink = scriptBefore.effective().stream().filter(l -> l.use() == Use.SOURCE)
                .findFirst().orElseThrow();
        Ref oldChapter = sourceLink.input();
        String oldChapterText = ((TextContent) ok(runtime.queries().detail(query(), oldChapter)).content()).text();

        var ui = new TestUi();
        var controller = NovelEditorController.open(session, novel, runtime.queries(), runtime.structures(),
                runtime.commands(), runtime.drafts(), runtime.projects(), ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        assertTrue(controller.loaded());
        int index = -1;
        for (int i = 0; i < controller.state().chapters().size(); i++) {
            if (controller.state().chapters().get(i).assetId().equals(oldChapter.asset())) index = i;
        }
        assertTrue(index >= 0);
        String revisedText = oldChapterText + "\n修订补写";
        assertEquals(Status.OK, controller.editBody(index, revisedText).status());
        ui.fireAll();
        awaitDraft(controller.draftId(), controller.sequence());
        var saved = ok(controller.save());
        assertTrue(saved.changed());
        Ref novel2 = ok(runtime.queries().summary(query(), novel.asset())).current();
        assertNotEquals(novel, novel2);

        // Old script keeps the exact old chapter Ref; old chapter text stays readable.
        Detail scriptAfter = ok(runtime.queries().detail(query(), script));
        Link sourceAfter = scriptAfter.effective().stream().filter(l -> l.use() == Use.SOURCE)
                .findFirst().orElseThrow();
        assertEquals(sourceLink, sourceAfter);
        assertEquals(oldChapterText,
                ((TextContent) ok(runtime.queries().detail(query(), oldChapter)).content()).text());
        var chapters2 = ((NovelContent) ok(runtime.queries().detail(query(), novel2)).content()).chapters();
        Ref revisedChapter = chapters2.get(index).chapter();
        assertNotEquals(oldChapter, revisedChapter);
        assertTrue(((TextContent) ok(runtime.queries().detail(query(), revisedChapter)).content()).text()
                .contains("修订补写"));

        // A new chapter is a brand-new enabled asset whose first version is V1.
        var added = controller.addChapter();
        assertEquals(Status.OK, added.status());
        DraftId newLocal = added.value().local();
        assertEquals(Status.OK, controller.renameChapter(newLocal, "终章").status());
        assertEquals(Status.OK, controller.editBody(newLocal, "终章正文").status());
        ui.fireAll();
        awaitDraft(controller.draftId(), controller.sequence());
        ok(controller.save());
        Ref novel3 = ok(runtime.queries().summary(query(), novel.asset())).current();
        var chapters3 = ((NovelContent) ok(runtime.queries().detail(query(), novel3)).content()).chapters();
        assertEquals(4, chapters3.size());
        Ref newChapter = chapters3.getLast().chapter();
        var newSummary = ok(runtime.queries().summary(query(), newChapter.asset()));
        assertEquals(1, newSummary.currentVersionNumber());
        assertEquals(1, newSummary.versionCount());
        assertTrue(newSummary.active());
        assertEquals("终章正文",
                ((TextContent) ok(runtime.queries().detail(query(), newChapter)).content()).text());
        assertTrue(ok(runtime.queries().summary(query(), novel.asset())).versionCount() >= 3);

        // Opening the old script still locates its exact historical book version and chapter.
        var scriptEditor = ScriptEditorController.open(session, script, runtime.queries(), runtime.structures(),
                runtime.commands(), runtime.drafts(), runtime.projects(), ui, () -> true, null);
        scriptEditor.loading().toCompletableFuture().join();
        assertTrue(scriptEditor.loaded());
        await(() -> scriptEditor.state().sourceVerified()
                && !scriptEditor.state().source().novelName().isEmpty());
        assertEquals(SourceSelection.Mode.CHAPTER, scriptEditor.state().source().mode());
        assertEquals(sourceLink.sourceNovel(), scriptEditor.state().source().novelRef());
        assertEquals(sourceLink.input(), scriptEditor.state().source().chapterRef());
        assertEquals(sourceLink.chapterIndex(), scriptEditor.state().source().chapterIndex());
        assertEquals("潮汐邮局", scriptEditor.state().source().novelName());
        assertEquals("退潮前后", scriptEditor.state().name());
        var historicalChapters = ((NovelContent) ok(runtime.queries().detail(query(),
                sourceLink.sourceNovel())).content()).chapters();
        assertEquals(historicalChapters.get(sourceLink.chapterIndex()).title(),
                scriptEditor.state().source().chapterTitle(), "历史脚本出处仍定位到原书版章节");
        scriptEditor.close();
        controller.close();
    }

    @Test
    void realCoreChapterConflictPointerMovesAgainAndExplicitRebaseKeepsLocalInput() {
        Ref novel = current(Kind.NOVEL, "潮汐邮局");
        var ui = new TestUi();
        var first = NovelEditorController.open(session, novel, runtime.queries(), runtime.structures(),
                runtime.commands(), runtime.drafts(), runtime.projects(), ui, () -> true, null);
        first.loading().toCompletableFuture().join();
        int idx = 0;
        DraftId local = first.state().chapters().get(idx).local();
        assertEquals(Status.OK, first.editBody(local, "本地修改").status());
        ui.fireAll();
        awaitDraft(first.draftId(), first.sequence());

        var second = NovelEditorController.open(session, novel, runtime.queries(), runtime.structures(),
                runtime.commands(), runtime.drafts(), runtime.projects(), ui, () -> true, null);
        second.loading().toCompletableFuture().join();
        assertEquals(Status.OK, second.editBody(0, "别处修改").status());
        ui.fireAll();
        awaitDraft(second.draftId(), second.sequence());
        ok(second.save());
        second.close();

        var check = first.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.VERSION_CONFLICT, check.problem().code());
        assertEquals("本地修改", first.state().chapter(local).body());

        // Move the chapter/current pointer again before the user confirms the rebase.
        var third = NovelEditorController.open(session,
                ok(runtime.queries().summary(query(), novel.asset())).current(),
                runtime.queries(), runtime.structures(), runtime.commands(), runtime.drafts(),
                runtime.projects(), ui, () -> true, null);
        third.loading().toCompletableFuture().join();
        assertEquals(Status.OK, third.editBody(0, "第三处修改").status());
        ui.fireAll();
        awaitDraft(third.draftId(), third.sequence());
        ok(third.save());
        third.close();

        int versionsBefore = (int) ok(runtime.queries().summary(query(), novel.asset())).versionCount();
        var stale = first.rebaseAndSave().toCompletableFuture().join();
        assertNotEquals(Status.OK, stale.status(), "指针再变不得静默覆盖");
        assertEquals("本地修改", first.state().chapter(local).body(), "本地输入保留");
        assertEquals(versionsBefore,
                (int) ok(runtime.queries().summary(query(), novel.asset())).versionCount(), "失败零写入");

        // Re-check against the newest pointer, then explicitly rebase and commit.
        first.cancelCheck();
        var fresh = first.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, fresh.status());
        assertEquals(Code.VERSION_CONFLICT, fresh.problem().code());
        var rebased = first.rebaseAndSave().toCompletableFuture().join();
        assertEquals(Status.OK, rebased.status(), () -> String.valueOf(rebased.problem()));
        Ref savedNovel = ok(runtime.queries().summary(query(), novel.asset())).current();
        var savedChapters = ((NovelContent) ok(runtime.queries().detail(query(), savedNovel)).content()).chapters();
        assertEquals("本地修改", ((TextContent) ok(runtime.queries().detail(query(),
                savedChapters.get(idx).chapter())).content()).text());
        assertFalse(first.dirty());
        first.close();
    }

    @Test
    void realCoreSaveThenInputNineRebindsDraftAndRestartRecoversItDirty() {
        Ref scene = current(Kind.SCENE, "灯塔湾");
        var ui = new TestUi();
        var lost = new LostReplyCommands(runtime.commands());
        var controller = SettingsEditorController.open(session, scene.asset(), scene, runtime.queries(),
                runtime.drafts(), lost, runtime.projects(), ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        assertNull(controller.loadProblem());
        assertNotNull(controller.base());
        assertEquals(Kind.SCENE, controller.kind());
        controller.onDescriptionChanged("输入8");
        ui.fireAll();
        awaitDraft(controller.draftId(), 1);

        lost.loseNextSteppedSave = true;
        var unknown = controller.save().toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, unknown.status());
        assertTrue(controller.hasPendingUnknown());
        assertNotNull(lost.committedKey);
        // Input 9 while the receipt is outstanding; real Core already holds the committed version.
        controller.onDescriptionChanged("输入9");
        ui.fireAll();
        awaitDraft(controller.draftId(), 2);

        var verified = controller.verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.OK, verified.status(), () -> String.valueOf(verified.problem()));
        assertFalse(controller.hasPendingUnknown());
        assertTrue(controller.dirty(), "输入 9 在保存成功后仍为未保存");
        assertEquals("输入9", controller.state().description());
        Ref savedRef = ok(runtime.queries().summary(query(), scene.asset())).current();
        assertNotEquals(scene, savedRef);
        assertEquals(savedRef, controller.base());
        assertEquals(2, ok(runtime.queries().summary(query(), scene.asset())).versionCount());

        DraftId draftId = controller.draftId();
        long seq = controller.sequence();
        var storedAfterRebind = draft(draftId);
        assertEquals("输入9", ((AssetEdit) storedAfterRebind.edit()).name().isEmpty() ? "" : controller.state().description());
        AssetEdit staged = assertInstanceOf(AssetEdit.class, storedAfterRebind.edit());
        assertEquals(savedRef, staged.base(), "真实 Core 改绑后的草稿基准为新版");
        assertEquals("输入9", ((TextContent) staged.content()).text());
        assertEquals(staged.baseLinkRevision(), controller.state().baseLinkRevision());
        controller.close();

        restart();
        var restored = SettingsEditorController.openDraft(session, draftId, runtime.queries(),
                runtime.drafts(), runtime.commands(), runtime.projects(), ui, () -> true, null);
        restored.loading().toCompletableFuture().join();
        assertNull(restored.loadProblem());
        assertNotNull(restored.base());
        assertTrue(restored.dirty(), "重开后只恢复成功暂存的较新稿并标脏");
        assertEquals("输入9", restored.state().description());
        assertEquals(savedRef, restored.base());
        assertEquals(2, ok(runtime.queries().summary(query(), scene.asset())).versionCount(),
                "恢复草稿不增正式版");
        restored.onDescriptionChanged("重启后再改");
        ui.fireAll();
        awaitDraft(draftId, restored.sequence());
        var finalSave = restored.save().toCompletableFuture().join();
        assertEquals(Status.OK, finalSave.status(), () -> String.valueOf(finalSave.problem()));
        assertEquals(3, ok(runtime.queries().summary(query(), scene.asset())).versionCount());
        assertFalse(restored.dirty());
        restored.close();
    }

    @Test
    void realCorePlanStepLostReplyRecoversOriginalKeyWithoutAdvancingTwice() {
        Ref role = ok(runtime.queries().summary(query(), demo.role().asset())).current();
        UUID stepId = randomUUID();
        var spec = new StepSpec(stepId, role, Work.MANUAL, List.of(), List.of());
        var draft = ok(runtime.plans().preview(query(), List.of(spec)));
        var created = ok(runtime.plans().create(new Write(session, new OperationId(UUID.randomUUID()),
                null, null, null), draft));
        var planId = created.objects().getFirst();
        ok(runtime.projects().acknowledge(Optional.of(session), created.key(), Status.OK));
        var ui = new TestUi();
        var lost = new LostReplyCommands(runtime.commands());
        var controller = SettingsEditorController.open(session, role.asset(), role, runtime.queries(),
                runtime.drafts(), lost, runtime.projects(), ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        var handoff = new PlanStepHandoff(session, runtime.plans(), runtime.projects(), lost, ui,
                () -> true, null);
        handoff.load(new Location(View.EDIT, session, role.asset(), role, null, null, null, null,
                null, null, planId, stepId)).toCompletableFuture().join();
        assertEquals(PlanMode.LOCATED, handoff.mode());
        controller.saves().attachPlanStep(handoff);
        controller.onDescriptionChanged("计划手改一");
        assertEquals(Status.OK, handoff.start().toCompletableFuture().join().status());
        assertEquals(PlanMode.ACTIVE, handoff.mode());
        Step running = step(planId, stepId);
        assertEquals(StepState.RUNNING, running.state());
        await(() -> ok(runtime.projects().pending(Optional.of(session))).isEmpty());

        ui.fireAll();
        awaitDraft(controller.draftId(), controller.sequence());
        lost.loseNextSteppedSave = true;
        var unknown = controller.save().toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, unknown.status());
        assertTrue(controller.hasPendingUnknown());
        assertNotNull(lost.committedKey);
        Step done = step(planId, stepId);
        assertEquals(StepState.DONE, done.state(), "真实 Core 在提交事务内推进 DONE");
        long planRevision = plan(planId).revision();
        int roleVersions = (int) ok(runtime.queries().summary(query(), role.asset())).versionCount();
        DraftId draftId = controller.draftId();
        controller.close();

        restart();
        var pending = ok(runtime.projects().pending(Optional.of(session)));
        var operation = pending.stream().filter(p -> lost.committedKey.equals(p.key())).findFirst().orElseThrow();
        assertEquals(draftId, operation.submitted().draft());
        assertEquals(role.asset(), operation.asset());
        // Step already DONE; recovery reads only the original receipt and never repeats feedback/save.
        var recovered = SettingsEditorController.forRecovery(session, draftId, runtime.queries(),
                runtime.drafts(), runtime.commands(), runtime.projects(), ui, () -> true, null);
        var recoveredResult = recovered.recover(operation).toCompletableFuture().join();
        assertEquals(Status.OK, recoveredResult.status(), () -> String.valueOf(recoveredResult.problem()));
        assertFalse(recovered.hasPendingUnknown());
        assertFalse(recovered.dirty());
        await(() -> ok(runtime.projects().pending(Optional.of(session))).isEmpty());
        assertTrue(ok(runtime.projects().pending(Optional.of(session))).isEmpty(), "原键确认交付一次");
        Step after = step(planId, stepId);
        assertEquals(StepState.DONE, after.state(), "恢复不重复推进步骤");
        assertEquals(planRevision, plan(planId).revision(), "恢复不新增计划修订");
        assertEquals(roleVersions, (int) ok(runtime.queries().summary(query(), role.asset())).versionCount());
        recovered.close();
    }

    private Step step(UUID planId, UUID stepId) {
        var plan = ok(runtime.plans().get(query(), planId));
        return plan.ordered().stream().filter(s -> s.spec().id().equals(stepId)).findFirst().orElseThrow();
    }

    private Plan plan(UUID planId) {
        return ok(runtime.plans().get(query(), planId));
    }

    @Test
    void realCoreDualShotDraftsAndHandEditDraftSurviveRestart() throws Exception {
        Ref shot = current(Kind.SHOT, "远眺");
        var ui = new TestUi();
        var editor = ShotEditorController.open(session, shot, runtime.queries(), runtime.structures(),
                runtime.commands(), runtime.drafts(), runtime.projects(), ui, () -> true, null);
        editor.loading().toCompletableFuture().join();
        assertTrue(editor.loaded());
        ShotRow existing = editor.state().rows().stream().filter(r -> r.name().equals("远眺"))
                .findFirst().orElseThrow();
        editor.selectRow(existing.local());
        editor.loadShotDetail(existing.local()).toCompletableFuture().join();
        assertEquals(Status.OK, editor.onDescriptionChanged(existing.local(), "强退前分镜内容").status());
        assertEquals(Status.OK, editor.addShot().status());
        DraftId fresh = editor.state().selectedLocal();
        assertEquals(Status.OK, editor.onNameChanged(fresh, "强退新增分镜").status());
        ui.fireAll();
        DraftId orderDraft = editor.orderDraftId();
        DraftId contentDraft = existing.contentDraftId();
        awaitDraft(orderDraft, 1);
        awaitDraft(contentDraft, 1);
        editor.close();

        // Hand-edit draft on real FRAME with its real prepared resource.
        Ref frame = demo.frame();
        var hand = new HandEditController(session, runtime.resources(), runtime.commands(), runtime.queries(),
                runtime.drafts(), runtime.projects(), ui, () -> true, null);
        assertEquals(Status.OK, hand.selectTarget(frame.asset(), frame).toCompletableFuture().join().status());
        Path file = home.resolve("手修 图.png");
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xFFAA22);
        ImageIO.write(image, "png", file.toFile());
        assertEquals(Status.OK, hand.chooseFile(file).toCompletableFuture().join().status());
        hand.onChangeNoteChanged("强退前手修");
        ui.fireAll();
        DraftId handDraft = hand.draftId();
        awaitDraft(handDraft, 1);
        long handSeq = hand.sequence();
        hand.close();

        restart();
        var orderRestored = ShotEditorController.openDraft(session, orderDraft, runtime.queries(),
                runtime.structures(), runtime.commands(), runtime.drafts(), runtime.projects(), ui,
                () -> true, null);
        orderRestored.loading().toCompletableFuture().join();
        assertTrue(orderRestored.loaded(), String.valueOf(orderRestored.loadProblem()));
        assertTrue(orderRestored.dirty());
        ShotRow restoredExisting = orderRestored.state().rows().stream()
                .filter(r -> "远眺".equals(r.name())).findFirst().orElseThrow();
        assertEquals("强退前分镜内容", restoredExisting.description(), "内容草稿随编排草稿恢复");
        assertTrue(orderRestored.state().rows().stream().anyMatch(r -> "强退新增分镜".equals(r.name())),
                "新增分镜的编排草稿恢复");
        var orderSaved = orderRestored.save().toCompletableFuture().join();
        assertEquals(Status.OK, orderSaved.status(), () -> String.valueOf(orderSaved.problem()));
        assertEquals(4, ok(runtime.structures().order(query(), OrderKind.SHOTS)).members().size());

        var contentRestored = ShotEditorController.openDraft(session, contentDraft, runtime.queries(),
                runtime.structures(), runtime.commands(), runtime.drafts(), runtime.projects(), ui,
                () -> true, null);
        contentRestored.loading().toCompletableFuture().join();
        assertTrue(contentRestored.loaded(), String.valueOf(contentRestored.loadProblem()));
        assertTrue(contentRestored.dirty());
        assertTrue(contentRestored.state().rows().stream()
                .anyMatch(r -> "强退前分镜内容".equals(r.description())));
        contentRestored.close();

        var handRestored = HandEditController.openDraft(session, handDraft, runtime.resources(),
                runtime.commands(), runtime.queries(), runtime.drafts(), runtime.projects(), ui,
                () -> true, null);
        handRestored.loading().toCompletableFuture().join();
        assertNull(handRestored.loadProblem());
        assertTrue(handRestored.state().baseLoaded());
        assertTrue(handRestored.dirty());
        assertEquals(frame, handRestored.base());
        assertEquals("强退前手修", handRestored.state().changeNote());
        assertEquals(handSeq, handRestored.sequence());
        var handSaved = handRestored.save().toCompletableFuture().join();
        assertEquals(Status.OK, handSaved.status(), () -> String.valueOf(handSaved.problem()));
        Ref frameV2 = ok(runtime.queries().summary(query(), frame.asset())).current();
        assertNotEquals(frame, frameV2);
        assertEquals("强退前手修", ok(runtime.queries().detail(query(), frameV2)).info().changeNote());
        assertTrue(ok(runtime.queries().detail(query(), frame)).info().versionNumber() == 1);
        handRestored.close();
    }

    @Test
    void realCoreSerialBatchImportAndReopenKeepsSuccessfulAssets() throws Exception {
        var ui = new TestUi();
        var tasks = new LocalTaskManager(() -> Optional.of(session), Runnable::run, view -> { });
        try {
            var controller = new ImageImportController(session, runtime.resources(), runtime.commands(),
                    tasks, runtime.projects(), ui, () -> true, null);
            Path good1 = png("好一.png", 0x111111);
            Path bad = home.resolve("坏图.png");
            Files.writeString(bad, "not an image");
            Path good2 = png("好二.png", 0x222222);
            assertEquals(Status.OK, controller.startBatch(Kind.IMAGE, List.of(
                    ImportItemInput.of(good1, "好一"), ImportItemInput.of(bad, "坏图"),
                    ImportItemInput.of(good2, "好二"))).status());
            await(() -> !controller.running());
            var batch = controller.batch();
            assertEquals(2, batch.successCount());
            assertEquals(1, batch.failureCount());
            assertTrue(batch.summaryBalanced());
            ImportItemState first = batch.items().get(0);
            ImportItemState third = batch.items().get(2);
            Ref saved1 = first.savedRef();
            Ref saved2 = third.savedRef();
            assertNotNull(saved1);
            assertNotNull(saved2);
            assertNotEquals(saved1.asset(), saved2.asset());
            assertEquals(ImportPhase.FAILED, batch.items().get(1).phase());
            controller.close();

            restart();
            var detail1 = ok(runtime.queries().detail(query(), saved1));
            var detail2 = ok(runtime.queries().detail(query(), saved2));
            assertEquals("好一", detail1.name());
            assertEquals("好二", detail2.name());
            assertTrue(ok(runtime.projects().pending(Optional.of(session))).isEmpty());
        } finally {
            tasks.close();
        }
    }

    @Test
    void realCorePageFrameTraceReachesOldChapterAndFormalShotHandoffStaysExact() {
        Ref page = demo.page();
        Ref oldFrame = demo.frame();
        var layout = (PageLayout) ok(runtime.queries().detail(query(), page)).content();
        assertTrue(layout.slots().stream().anyMatch(s -> s.frame().equals(oldFrame)),
                "成页仍引用甲画格");
        // Walk the real dependency chain: page -> frame SOURCE -> shot -> script -> chapter.
        Detail frameBefore = ok(runtime.queries().detail(query(), oldFrame));
        Ref sourceShot = frameBefore.effective().stream().filter(l -> l.use() == Use.SOURCE)
                .findFirst().orElseThrow().input();
        Detail shotBefore = ok(runtime.queries().detail(query(), sourceShot));
        Ref script = shotBefore.effective().stream().filter(l -> l.use() == Use.SCRIPT)
                .findFirst().orElseThrow().input();
        Detail scriptBefore = ok(runtime.queries().detail(query(), script));
        Ref oldChapter = scriptBefore.effective().stream().filter(l -> l.use() == Use.SOURCE)
                .findFirst().orElseThrow().input();
        String oldChapterText = ((TextContent) ok(runtime.queries().detail(query(), oldChapter)).content()).text();

        // A changes the chapter and the referenced shot through module A controllers.
        var ui = new TestUi();
        Ref novel = current(Kind.NOVEL, "潮汐邮局");
        var novelEditor = NovelEditorController.open(session, novel, runtime.queries(), runtime.structures(),
                runtime.commands(), runtime.drafts(), runtime.projects(), ui, () -> true, null);
        novelEditor.loading().toCompletableFuture().join();
        int chapterIndex = -1;
        for (int i = 0; i < novelEditor.state().chapters().size(); i++) {
            if (novelEditor.state().chapters().get(i).assetId().equals(oldChapter.asset())) chapterIndex = i;
        }
        assertTrue(chapterIndex >= 0);
        assertEquals(Status.OK, novelEditor.editBody(chapterIndex, oldChapterText + "\n新版补写").status());
        ui.fireAll();
        awaitDraft(novelEditor.draftId(), novelEditor.sequence());
        ok(novelEditor.save());
        novelEditor.close();

        var shotEditor = ShotEditorController.open(session, current(Kind.SHOT, "远眺"),
                runtime.queries(), runtime.structures(), runtime.commands(), runtime.drafts(),
                runtime.projects(), ui, () -> true, null);
        shotEditor.loading().toCompletableFuture().join();
        ShotRow row = shotEditor.state().rows().stream().filter(r -> "远眺".equals(r.name()))
                .findFirst().orElseThrow();
        shotEditor.selectRow(row.local());
        shotEditor.loadShotDetail(row.local()).toCompletableFuture().join();
        assertEquals(Status.OK, shotEditor.onDialogueChanged(row.local(), "交接分镜正文").status());
        ui.fireAll();
        awaitDraft(row.contentDraftId(), 1);
        var shotSaved = ok(shotEditor.save());
        Ref newShot = shotSaved.versions().getFirst().saved();
        shotEditor.close();
        Detail handed = ok(runtime.queries().detail(query(), newShot));
        assertEquals("交接分镜正文",
                ((TextContent) handed.content()).dialogue(), "正式分镜 Ref 可被下游按确切版本读取");
        assertTrue(handed.effective().stream().anyMatch(l -> l.use() == Use.SCRIPT && l.input().equals(script)));

        // Old page/frame stay readable and still point to the old chapter source version.
        Detail frameAfter = ok(runtime.queries().detail(query(), oldFrame));
        assertEquals(frameBefore.info().ref(), frameAfter.info().ref());
        assertEquals(frameBefore.effective(), frameAfter.effective(), "换章/改分镜不改旧画格引用");
        Ref tracedChapter = ok(runtime.queries().detail(query(),
                ok(runtime.queries().detail(query(),
                        ok(runtime.queries().detail(query(), oldFrame)).effective().stream()
                                .filter(l -> l.use() == Use.SOURCE).findFirst().orElseThrow().input()))
                        .effective().stream().filter(l -> l.use() == Use.SCRIPT).findFirst().orElseThrow().input()))
                .effective().stream().filter(l -> l.use() == Use.SOURCE).findFirst().orElseThrow().input();
        assertEquals(oldChapter, tracedChapter, "沿页反查仍命中原章版");
        assertEquals(oldChapterText,
                ((TextContent) ok(runtime.queries().detail(query(), tracedChapter)).content()).text());
        assertEquals(page, ok(runtime.queries().summary(query(), page.asset())).current());
        System.out.println("MEASURE handoff pageToOldChapter=" + oldChapter.asset().value()
                + " formalShot=" + newShot.asset().value());
    }

    private Path png(String name, int rgb) throws Exception {
        Path file = home.resolve(name);
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, rgb);
        ImageIO.write(image, "png", file.toFile());
        return file;
    }
}

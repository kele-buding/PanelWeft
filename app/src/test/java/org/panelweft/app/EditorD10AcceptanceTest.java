package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.editor.model.ImportItemInput;
import org.panelweft.editor.model.ImportItemState;
import org.panelweft.editor.model.ImportPhase;
import org.panelweft.editor.model.PlanMode;
import org.panelweft.editor.runtime.EditorEventRouter;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.ImageImportController;
import org.panelweft.editor.service.PlanStepHandoff;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

/**
 * D10 A-S4-11 / A-S4-06 real-Core acceptance: interrupted batch recovery keeps committed
 * rows and the original pending key without implicit resubmission; same-name projects stay
 * isolated across a switch and drop old-session events; an unsettled edit blocks leaving;
 * explicit plan exit turns the next save into an independent save without advancing the step.
 */
@Timeout(90)
class EditorD10AcceptanceTest {
    @TempDir Path home;
    private ProjectRuntime runtime;

    @AfterEach
    void tearDown() {
        if (runtime != null) runtime.close();
    }

    private Query query(Session session) { return new Query(session, randomUUID()); }

    private static <T> T ok(CompletionStage<Result<T>> stage) {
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

    private Ref current(Session session, Kind kind, String name) {
        var batch = ok(runtime.queries().search(new Window(query(session), 0, 50, null),
                new Filter(kind, name, Purpose.MANAGE, false)));
        return batch.items().stream().filter(s -> s.kind() == kind && s.name().equals(name))
                .findFirst().orElseThrow().current();
    }

    private String text(Session session, Ref exact) {
        return ((TextContent) ok(runtime.queries().detail(query(session), exact)).content()).text();
    }

    private void awaitDraft(Session session, DraftId id, long sequence) {
        await(() -> {
            var read = runtime.drafts().read(query(session), id).toCompletableFuture().join();
            return read.status() == Status.OK && read.value().isPresent()
                    && read.value().get().head().sequence() >= sequence;
        });
    }

    private Path png(String name, int rgb) throws Exception {
        Path file = home.resolve(name);
        BufferedImage image = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, rgb);
        ImageIO.write(image, "png", file.toFile());
        return file;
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

    /** Delegates to the real command service but drops the reply for the configured call. */
    private static final class LostReplyCommands implements AssetCommandService {
        private final AssetCommandService delegate;
        final AtomicInteger importCalls = new AtomicInteger();
        volatile int loseImportAtCall = -1;
        volatile OpKey lostImportKey;
        volatile boolean loseNextSteppedSave;
        volatile OpKey committedKey;
        final List<Write> saveWrites = new ArrayList<>();

        LostReplyCommands(AssetCommandService delegate) { this.delegate = delegate; }

        @Override public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) {
            saveWrites.add(write);
            if (!loseNextSteppedSave) return delegate.save(write, edit);
            loseNextSteppedSave = false;
            var real = delegate.save(write, edit).toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
            if (real.status() == Status.OK) committedKey = real.value().key();
            return CompletableFuture.completedFuture(new Result<>(Status.UNKNOWN, null,
                    EditorResults.problem(Code.PENDING, "保存结果待核对", null)));
        }

        @Override public CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) {
            int call = importCalls.incrementAndGet();
            if (call != loseImportAtCall) return delegate.importImage(write, image);
            var real = delegate.importImage(write, image).toCompletableFuture()
                    .orTimeout(20, TimeUnit.SECONDS).join();
            if (real.status() == Status.OK) lostImportKey = real.value().key();
            return CompletableFuture.completedFuture(new Result<>(Status.UNKNOWN, null,
                    EditorResults.problem(Code.PENDING, "导入结果待核对", null)));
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
    void realCoreInterruptedBatchKeepsCommittedRowsAndOriginalPendingKeyWithoutResubmit() throws Exception {
        runtime = new ProjectRuntime(home.resolve("state"), List.of());
        Path projectDir = home.resolve("项目 批导 中断");
        DemoProject.seed(runtime, projectDir);
        Session session = ok(runtime.current()).orElseThrow().session();
        var ui = new TestUi();
        var commands = new LostReplyCommands(runtime.commands());
        commands.loseImportAtCall = 2;
        var tasks = new LocalTaskManager(() -> Optional.of(session), Runnable::run, view -> { });
        try {
            var controller = new ImageImportController(session, runtime.resources(), commands, tasks,
                    runtime.projects(), ui, () -> true, null);
            Path one = png("图 一 甲.png", 0x11AA33);
            Path two = png("图 二 乙.png", 0xAA3311);
            Path three = png("图 三 丙.png", 0x1122AA);
            assertEquals(Status.OK, controller.startBatch(Kind.IMAGE, List.of(
                    ImportItemInput.of(one, "图 一 甲"), ImportItemInput.of(two, "图 二 乙"),
                    ImportItemInput.of(three, "图 三 丙"))).status());
            await(() -> !controller.running());
            var batch = controller.batch();
            assertEquals(ImportPhase.SUCCESS, batch.items().get(0).phase());
            assertEquals(ImportPhase.UNKNOWN, batch.items().get(1).phase(), "第 2 项丢应答保留待核对");
            assertEquals(ImportPhase.SUCCESS, batch.items().get(2).phase(), "后续独立项仍完成");
            assertEquals(3, commands.importCalls.get());
            assertNotNull(batch.items().get(0).savedRef());
            assertNotNull(batch.items().get(2).savedRef());
            OpKey pendingKey = commands.lostImportKey;
            assertNotNull(pendingKey);
            UUID batchId = batch.batchId();
            ResourceId lostResource = batch.items().get(1).prepared().image().id();
            assertTrue(batch.summaryBalanced());
            assertEquals(1, batch.pendingCount());
            controller.close();

            // The second import committed before the reply was lost; all three rows are in the real store.
            runtime.close();
            runtime = new ProjectRuntime(home.resolve("state"), List.of());
            Session reopened = ok(runtime.open(null, session.project(), projectDir)).session();
            var pending = ok(runtime.projects().pending(Optional.of(reopened)));
            assertEquals(1, pending.size(), "重开只保留原未决操作，不隐式补交");
            PendingOperation operation = pending.getFirst();
            assertEquals(pendingKey, operation.key());
            assertNull(operation.submitted(), "导入无编辑草稿标记");
            assertEquals(batchId, operation.batch(), "按批次定位未决键");
            assertEquals(lostResource, operation.resource(), "按资源定位未决键");
            var images = ok(runtime.queries().search(new Window(query(reopened), 0, 50, null),
                    new Filter(Kind.IMAGE, null, Purpose.MANAGE, false))).items();
            assertTrue(images.stream().anyMatch(s -> s.name().equals("图 一 甲")));
            assertTrue(images.stream().anyMatch(s -> s.name().equals("图 二 乙")),
                    "丢应答项已落库，可由原键核对");
            assertTrue(images.stream().anyMatch(s -> s.name().equals("图 三 丙")));
            // Verification uses only the original key and then delivers its durable terminal state once.
            var lookup = ok(runtime.commands().receipt(query(reopened), pendingKey));
            assertEquals(pendingKey, lookup.key());
            assertEquals(Status.OK, lookup.outcome().status());
            ok(runtime.projects().acknowledge(Optional.of(reopened), pendingKey, Status.OK));
            assertTrue(ok(runtime.projects().pending(Optional.of(reopened))).isEmpty());
            assertEquals(3, commands.importCalls.get(), "恢复期间不重发导入");
        } finally {
            tasks.close();
        }
    }

    @Test
    void realCoreSameNameProjectSwitchKeepsDataIsolatedAndDropsOldSessionEvents() {
        runtime = new ProjectRuntime(home.resolve("state"), List.of());
        Path dirA = home.resolve("甲 项目 潮汐邮局");
        Path dirB = home.resolve("乙 项目 潮汐邮局");
        var demoA = DemoProject.seed(runtime, dirA);
        ok(runtime.close(demoA.session()));
        var demoB = DemoProject.seed(runtime, dirB);
        ok(runtime.close(demoB.session()));

        Session sessionA = ok(runtime.open(null, demoA.session().project(), dirA)).session();
        Ref roleA = current(sessionA, Kind.CHARACTER, "林遥");
        var ui = new TestUi();
        var editorA = SettingsEditorController.open(sessionA, roleA.asset(), roleA, runtime.queries(),
                runtime.drafts(), runtime.commands(), runtime.projects(), ui, () -> true, null);
        editorA.loading().toCompletableFuture().join();
        editorA.onDescriptionChanged("甲项目专属林遥");
        ui.fireAll();
        awaitDraft(sessionA, editorA.draftId(), editorA.sequence());
        var savedA = ok(editorA.save());
        Ref roleASaved = savedA.versions().getFirst().saved();
        assertEquals("甲项目专属林遥", text(sessionA, roleASaved));
        editorA.close();

        // Switch to the other project with the same project name and same asset names.
        Session sessionB = ok(runtime.open(sessionA, demoB.session().project(), dirB)).session();
        Ref roleB = current(sessionB, Kind.CHARACTER, "林遥");
        assertNotEquals(roleASaved, roleB);
        assertEquals("海岛邮差，左臂换成菱形袖章。", text(sessionB, roleB),
                "同名项目切换后只显示乙项目数据");
        var router = new EditorEventRouter(runtime.events(), ui);
        var received = new ArrayList<Event>();
        router.bind(sessionB, Set.of(Topic.VERSION_CREATED), received::add);
        // An event carrying the old session must never reach the new project's tab.
        runtime.events().publish(new Event(randomUUID(), sessionA, Topic.VERSION_CREATED, Instant.now(),
                null, roleASaved, null, null, null));
        assertTrue(received.isEmpty(), "旧会话事件不串项目");
        var currentB = new Event(randomUUID(), sessionB, Topic.VERSION_CREATED, Instant.now(),
                null, roleB, null, null, null);
        runtime.events().publish(currentB);
        runtime.events().publish(currentB);
        await(() -> !received.isEmpty());
        assertEquals(1, received.size(), "同事件 id 只交付一次");
        router.close();

        var editorB = SettingsEditorController.open(sessionB, roleB.asset(), roleB, runtime.queries(),
                runtime.drafts(), runtime.commands(), runtime.projects(), ui, () -> true, null);
        editorB.loading().toCompletableFuture().join();
        assertEquals("海岛邮差，左臂换成菱形袖章。", editorB.state().description(),
                "同名资产不串内容");
        editorB.onDescriptionChanged("乙项目专属林遥");
        ui.fireAll();
        awaitDraft(sessionB, editorB.draftId(), editorB.sequence());
        var savedB = ok(editorB.save());
        Ref roleBSaved = savedB.versions().getFirst().saved();
        editorB.close();

        // Switch back: each same-named project keeps its own edit.
        Session backA = ok(runtime.open(sessionB, demoA.session().project(), dirA)).session();
        assertEquals("甲项目专属林遥", text(backA, roleASaved));
        // The B file is independent; opening B again shows B's own edit.
        Session againB = ok(runtime.open(backA, demoB.session().project(), dirB)).session();
        assertEquals("乙项目专属林遥", text(againB, roleBSaved));
    }

    @Test
    void realCorePendingSaveBlocksLeaveAndExplicitPlanExitSavesIndependently() {
        runtime = new ProjectRuntime(home.resolve("state"), List.of());
        Path projectDir = home.resolve("项目 切换 步骤");
        var demo = DemoProject.seed(runtime, projectDir);
        Session session = demo.session();
        var ui = new TestUi();

        Ref role = current(session, Kind.CHARACTER, "林遥");
        var lost = new LostReplyCommands(runtime.commands());
        var controller = SettingsEditorController.open(session, role.asset(), role, runtime.queries(),
                runtime.drafts(), lost, runtime.projects(), ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        controller.onDescriptionChanged("未安全收尾的修改");
        ui.fireAll();
        awaitDraft(session, controller.draftId(), controller.sequence());
        lost.loseNextSteppedSave = true;
        var unknown = controller.save().toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, unknown.status());
        assertTrue(controller.hasPendingUnknown());
        assertTrue(controller.leaveBlocked(), "编辑写入未安全收尾不退出");
        assertTrue(controller.dirty());
        var refusedDiscard = controller.discardConfirmed().toCompletableFuture().join();
        assertEquals(Status.FAILED, refusedDiscard.status());
        assertEquals(Code.STATE_CONFLICT, refusedDiscard.problem().code());
        var verified = controller.verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.OK, verified.status(), () -> String.valueOf(verified.problem()));
        assertFalse(controller.hasPendingUnknown());
        await(() -> !controller.leaveBlocked());
        assertFalse(controller.leaveBlocked(), "终态交付后允许离开");
        controller.close();

        // Create a real plan with one manual step targeting the role's current version.
        Ref roleCurrent = current(session, Kind.CHARACTER, "林遥");
        UUID stepId = randomUUID();
        var spec = new StepSpec(stepId, roleCurrent, Work.MANUAL, List.of(), List.of());
        var draft = ok(runtime.plans().preview(query(session), List.of(spec)));
        var created = ok(runtime.plans().create(new Write(session, new OperationId(randomUUID()),
                null, null, null), draft));
        UUID planId = created.objects().getFirst();
        ok(runtime.projects().acknowledge(Optional.of(session), created.key(), Status.OK));

        var editor = SettingsEditorController.open(session, roleCurrent.asset(), roleCurrent, runtime.queries(),
                runtime.drafts(), lost, runtime.projects(), ui, () -> true, null);
        editor.loading().toCompletableFuture().join();
        var handoff = new PlanStepHandoff(session, runtime.plans(), runtime.projects(), runtime.commands(),
                ui, () -> true, null);
        handoff.load(new Location(View.EDIT, session, roleCurrent.asset(), roleCurrent, null, null, null, null,
                null, null, planId, stepId)).toCompletableFuture().join();
        assertEquals(PlanMode.LOCATED, handoff.mode());
        editor.saves().attachPlanStep(handoff);
        editor.onDescriptionChanged("计划内修改");
        assertEquals(Status.OK, handoff.start().toCompletableFuture().join().status());
        assertEquals(PlanMode.ACTIVE, handoff.mode());
        Step running = step(session, planId, stepId);
        assertEquals(StepState.RUNNING, running.state());
        long revisionBeforeExit = plan(session, planId).revision();

        // Explicit exit: the next save is independent (Write.step=null) and never advances the step.
        assertEquals(Status.OK, handoff.exitPlanContext(false).status());
        assertEquals(PlanMode.EXITED, handoff.mode());
        editor.onDescriptionChanged("退出计划后独立保存");
        ui.fireAll();
        awaitDraft(session, editor.draftId(), editor.sequence());
        var saved = ok(editor.save());
        assertFalse(editor.dirty());
        await(() -> !editor.leaveBlocked());
        assertFalse(editor.leaveBlocked());
        assertEquals(revisionBeforeExit, plan(session, planId).revision(), "独立保存不推进计划修订");
        Step after = step(session, planId, stepId);
        assertNotEquals(StepState.DONE, after.state(), "独立保存不把步骤推进为 DONE");
        assertNotEquals(StepState.AWAITING_ACCEPTANCE, after.state(), "独立保存不产出待验收结果");
        assertNull(after.result(), "独立保存不绑定到步骤结果");
        assertNull(lost.saveWrites.getLast().step(), "显式退出后独立保存 Write.step 为空");
        Ref newRole = saved.versions().getFirst().saved();
        assertEquals("退出计划后独立保存", text(session, newRole));
        // A late reload for the exited context is rejected and cannot rebind the step.
        var late = handoff.reloadPlan().toCompletableFuture().join();
        assertEquals(Status.FAILED, late.status());
        assertEquals(PlanMode.EXITED, handoff.mode());
        editor.close();
    }

    private Plan plan(Session session, UUID planId) {
        return ok(runtime.plans().get(query(session), planId));
    }

    private Step step(Session session, UUID planId, UUID stepId) {
        return plan(session, planId).ordered().stream().filter(s -> s.spec().id().equals(stepId))
                .findFirst().orElseThrow();
    }
}

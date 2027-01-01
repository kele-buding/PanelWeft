package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import org.panelweft.api.*;
import org.panelweft.editor.model.PlanMode;
import org.panelweft.editor.model.ShotRow;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.HandEditController;
import org.panelweft.editor.service.NovelEditorController;
import org.panelweft.editor.service.PlanStepHandoff;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.editor.service.ShotEditorController;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;

/**
 * A-S4-04 real-process crash probe. "write" stages novel/shot/hand-edit drafts and an
 * unacknowledged stepped save, writes the state file and halts the JVM without closing
 * the project. "verify" starts a new JVM, reopens the real SQLite project and checks
 * only successfully staged drafts, pending receipt recovery and plan/todo invariants.
 */
public final class EditorD9RecoveryProbe {
    private final Path out;
    private final Path stateDir;
    private final Path projectDir;
    private ProjectRuntime runtime;
    private Session session;
    private DemoProject demo;
    private final TestUi ui = new TestUi();

    private static void assertTrue(boolean condition) {
        if (!condition) throw new AssertionError("expected true");
    }
    private static void assertTrue(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static void assertFalse(boolean condition) {
        if (condition) throw new AssertionError("expected false");
    }
    private static void assertNotNull(Object value) {
        if (value == null) throw new AssertionError("expected non-null");
    }
    private static void assertNull(Object value) {
        if (value != null) throw new AssertionError("expected null: " + value);
    }
    private static void assertEquals(long expected, long actual) {
        if (expected != actual) throw new AssertionError("expected " + expected + " but was " + actual);
    }
    private static void assertEquals(Object expected, Object actual) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("expected " + expected + " but was " + actual);
        }
    }
    private static void assertEquals(Object expected, Object actual, String message) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(message + ": expected " + expected + " but was " + actual);
        }
    }
    private static void assertEquals(Object expected, Object actual,
                                     java.util.function.Supplier<String> message) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(message.get() + ": expected " + expected + " but was " + actual);
        }
    }

    private EditorD9RecoveryProbe(Path out) throws Exception {
        this.out = Files.createDirectories(out.toAbsolutePath().normalize());
        this.stateDir = out.resolve("state");
        this.projectDir = out.resolve("项目 潮汐邮局");
    }

    private Query query() { return new Query(session, randomUUID()); }

    private static <T> T ok(CompletionStage<Result<T>> stage) {
        var result = stage.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
        if (result.status() != Status.OK) {
            throw new AssertionError("expected OK, got " + result.status() + " "
                    + (result.problem() == null ? "" : result.problem().code() + ":" + result.problem().message()));
        }
        return result.value();
    }

    private Ref current(Kind kind, String name) {
        var batch = ok(runtime.queries().search(new Window(query(), 0, 50, null),
                new Filter(kind, name, Purpose.MANAGE, false)));
        return batch.items().stream().filter(s -> s.kind() == kind && s.name().equals(name))
                .findFirst().orElseThrow().current();
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("timeout waiting for real Core");
            try {
                Thread.sleep(5);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted");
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

    private static final class TestUi implements UiScheduler {
        private final List<Task> tasks = new ArrayList<>();
        private record Task(Runnable action, ScheduledHandle handle) { }
        private static final class Handle implements ScheduledHandle {
            boolean cancelled;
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

    private Path png(Path file, int rgb) throws Exception {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, rgb);
        ImageIO.write(image, "png", file.toFile());
        return file;
    }

    private void phase1() throws Exception {
        runtime = new ProjectRuntime(stateDir, List.of());
        demo = DemoProject.seed(runtime, projectDir);
        session = demo.session();
        var props = new Properties();
        props.setProperty("projectId", session.project().value().toString());
        props.setProperty("projectDir", projectDir.toString());

        // 1. Novel draft: one successfully staged snapshot, then an un-flushed edit that must not survive.
        Ref novel = current(Kind.NOVEL, "潮汐邮局");
        var novelEditor = NovelEditorController.open(session, novel, runtime.queries(), runtime.structures(),
                runtime.commands(), runtime.drafts(), runtime.projects(), ui, () -> true, null);
        novelEditor.loading().toCompletableFuture().join();
        assertTrue(novelEditor.loaded());
        DraftId chapterLocal = novelEditor.state().chapters().get(0).local();
        assertEquals(Status.OK, novelEditor.editBody(chapterLocal, "强退前整书草稿").status());
        ui.fireAll();
        awaitDraft(novelEditor.draftId(), novelEditor.sequence());
        assertEquals(Status.OK, novelEditor.editBody(chapterLocal, "未暂存的重启前输入").status());
        // No timer flush for the second edit: only the successful seq snapshot must exist after crash.
        props.setProperty("novelDraftId", novelEditor.draftId().value().toString());
        props.setProperty("novelStagedSeq", Long.toString(novelEditor.drafts().lastAckedSequence()));
        props.setProperty("novelNovelCount", Long.toString(ok(runtime.queries().summary(query(), novel.asset())).versionCount()));
        novelEditor.close();

        // 2. Shot dual drafts: content edit on an existing shot + order draft with a new shot.
        Ref shot = current(Kind.SHOT, "远眺");
        var shotEditor = ShotEditorController.open(session, shot, runtime.queries(), runtime.structures(),
                runtime.commands(), runtime.drafts(), runtime.projects(), ui, () -> true, null);
        shotEditor.loading().toCompletableFuture().join();
        ShotRow existing = shotEditor.state().rows().stream().filter(r -> "远眺".equals(r.name()))
                .findFirst().orElseThrow();
        shotEditor.selectRow(existing.local());
        shotEditor.loadShotDetail(existing.local()).toCompletableFuture().join();
        assertEquals(Status.OK, shotEditor.onDescriptionChanged(existing.local(), "强退前分镜内容").status());
        assertEquals(Status.OK, shotEditor.addShot().status());
        DraftId fresh = shotEditor.state().selectedLocal();
        assertEquals(Status.OK, shotEditor.onNameChanged(fresh, "强退新增分镜").status());
        ui.fireAll();
        DraftId orderDraftId = shotEditor.orderDraftId();
        DraftId contentDraftId = existing.contentDraftId();
        awaitDraft(orderDraftId, 1);
        awaitDraft(contentDraftId, 1);
        props.setProperty("orderDraftId", orderDraftId.value().toString());
        props.setProperty("contentDraftId", contentDraftId.value().toString());
        props.setProperty("shotAssetId", shot.asset().value().toString());
        props.setProperty("shotCount", Integer.toString(ok(runtime.structures().order(query(), OrderKind.SHOTS)).members().size()));
        props.setProperty("shotVersionCount", Long.toString(ok(runtime.queries().summary(query(), shot.asset())).versionCount()));
        shotEditor.close();

        // 3. Hand-edit FRAME draft on a real prepared resource.
        Ref frame = demo.frame();
        var hand = new HandEditController(session, runtime.resources(), runtime.commands(), runtime.queries(),
                runtime.drafts(), runtime.projects(), ui, () -> true, null);
        assertEquals(Status.OK, hand.selectTarget(frame.asset(), frame).toCompletableFuture().join().status());
        Path handFile = png(out.resolve("手修 强退前.png"), 0xFFAA22);
        assertEquals(Status.OK, hand.chooseFile(handFile).toCompletableFuture().join().status());
        hand.onChangeNoteChanged("强退前手修");
        ui.fireAll();
        DraftId handDraftId = hand.draftId();
        awaitDraft(handDraftId, 1);
        props.setProperty("handDraftId", handDraftId.value().toString());
        props.setProperty("handSeq", Long.toString(hand.sequence()));
        props.setProperty("frameAssetId", frame.asset().value().toString());
        props.setProperty("frameVersionCount", Long.toString(ok(runtime.queries().summary(query(), frame.asset())).versionCount()));
        hand.close();

        // 4. Plan step: finish STARTED, then commit a stepped save whose reply is lost before acknowledge.
        Ref role = ok(runtime.queries().summary(query(), demo.role().asset())).current();
        UUID stepId = randomUUID();
        var spec = new StepSpec(stepId, role, Work.MANUAL, List.of(), List.of());
        var planDraft = ok(runtime.plans().preview(query(), List.of(spec)));
        var createdPlan = ok(runtime.plans().create(new Write(session, new OperationId(UUID.randomUUID()),
                null, null, null), planDraft));
        UUID planId = createdPlan.objects().getFirst();
        ok(runtime.projects().acknowledge(Optional.of(session), createdPlan.key(), Status.OK));
        var lost = new LostReplyCommands(runtime.commands());
        var settings = SettingsEditorController.open(session, role.asset(), role, runtime.queries(),
                runtime.drafts(), lost, runtime.projects(), ui, () -> true, null);
        settings.loading().toCompletableFuture().join();
        var handoff = new PlanStepHandoff(session, runtime.plans(), runtime.projects(), lost, ui,
                () -> true, null);
        handoff.load(new Location(View.EDIT, session, role.asset(), role, null, null, null, null,
                null, null, planId, stepId)).toCompletableFuture().join();
        assertEquals(PlanMode.LOCATED, handoff.mode());
        settings.saves().attachPlanStep(handoff);
        settings.onDescriptionChanged("计划手改 强退前");
        assertEquals(Status.OK, handoff.start().toCompletableFuture().join().status());
        assertEquals(PlanMode.ACTIVE, handoff.mode());
        await(() -> ok(runtime.projects().pending(Optional.of(session))).isEmpty());
        ui.fireAll();
        awaitDraft(settings.draftId(), settings.sequence());
        lost.loseNextSteppedSave = true;
        var unknown = settings.save().toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, unknown.status());
        assertTrue(settings.hasPendingUnknown());
        assertNotNull(lost.committedKey);
        props.setProperty("planId", planId.toString());
        props.setProperty("stepId", stepId.toString());
        props.setProperty("committedOperationId", lost.committedKey.id().value().toString());
        props.setProperty("roleAssetId", role.asset().value().toString());
        props.setProperty("planRevision", Long.toString(ok(runtime.plans().get(query(), planId)).revision()));
        props.setProperty("roleVersionCount",
                Long.toString(ok(runtime.queries().summary(query(), role.asset())).versionCount()));
        // Confirm the real Core committed the save and step, yet leave the receipt unacknowledged for crash.
        var pendingBeforeCrash = ok(runtime.projects().pending(Optional.of(session)));
        assertTrue(pendingBeforeCrash.stream().anyMatch(p -> lost.committedKey.equals(p.key())
                && p.status() == Status.OK));
        var running = ok(runtime.plans().get(query(), planId)).ordered().stream()
                .filter(s -> s.spec().id().equals(stepId)).findFirst().orElseThrow();
        assertEquals(StepState.DONE, running.state());
        try (var file = new FileOutputStream(out.resolve("state.properties").toFile())) {
            props.store(file, "EditorD9RecoveryProbe phase1 state");
        }
        System.out.println("PHASE1 PASS staged novel/shot/hand drafts and unacknowledged stepped save");
        // Abrupt process termination: no controller close, no runtime.close(), no ack.
        Runtime.getRuntime().halt(0);
    }

    private void phase2() throws Exception {
        var props = new Properties();
        try (var file = new FileInputStream(out.resolve("state.properties").toFile())) {
            props.load(file);
        }
        runtime = new ProjectRuntime(stateDir, List.of());
        var opened = ok(runtime.open(null,
                new ProjectId(UUID.fromString(props.getProperty("projectId"))),
                Path.of(props.getProperty("projectDir"))));
        session = opened.session();
        runtime.scan().toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();

        // 1. Novel draft: only the successfully staged snapshot is restored, unstaged edit is gone.
        DraftId novelDraftId = new DraftId(UUID.fromString(props.getProperty("novelDraftId")));
        var novelEditor = NovelEditorController.openDraft(session, novelDraftId, runtime.queries(),
                runtime.structures(), runtime.commands(), runtime.drafts(), runtime.projects(), ui,
                () -> true, null);
        novelEditor.loading().toCompletableFuture().join();
        assertTrue(novelEditor.loaded(), String.valueOf(novelEditor.loadProblem()));
        assertTrue(novelEditor.dirty());
        assertEquals(Long.parseLong(props.getProperty("novelStagedSeq")), novelEditor.sequence());
        assertEquals("强退前整书草稿", novelEditor.state().chapters().getFirst().body(),
                "只恢复成功暂存稿");
        Ref novel = current(Kind.NOVEL, "潮汐邮局");
        assertEquals(Long.parseLong(props.getProperty("novelNovelCount")),
                ok(runtime.queries().summary(query(), novel.asset())).versionCount());
        novelEditor.close();

        // 2. Shot dual drafts: order draft (new member) and content draft both restored, no formal version.
        DraftId orderDraftId = new DraftId(UUID.fromString(props.getProperty("orderDraftId")));
        DraftId contentDraftId = new DraftId(UUID.fromString(props.getProperty("contentDraftId")));
        var orderRestored = ShotEditorController.openDraft(session, orderDraftId, runtime.queries(),
                runtime.structures(), runtime.commands(), runtime.drafts(), runtime.projects(), ui,
                () -> true, null);
        orderRestored.loading().toCompletableFuture().join();
        assertTrue(orderRestored.loaded(), String.valueOf(orderRestored.loadProblem()));
        assertTrue(orderRestored.dirty());
        assertTrue(orderRestored.state().rows().stream().anyMatch(r -> "强退新增分镜".equals(r.name())));
        assertTrue(orderRestored.state().rows().stream().anyMatch(r -> "强退前分镜内容".equals(r.description())));
        assertEquals(Integer.parseInt(props.getProperty("shotCount")),
                ok(runtime.structures().order(query(), OrderKind.SHOTS)).members().size(),
                "恢复草稿不写正式编排");
        orderRestored.close();
        var contentRestored = ShotEditorController.openDraft(session, contentDraftId, runtime.queries(),
                runtime.structures(), runtime.commands(), runtime.drafts(), runtime.projects(), ui,
                () -> true, null);
        contentRestored.loading().toCompletableFuture().join();
        assertTrue(contentRestored.loaded(), String.valueOf(contentRestored.loadProblem()));
        assertTrue(contentRestored.dirty());
        assertTrue(contentRestored.state().rows().stream()
                .anyMatch(r -> "强退前分镜内容".equals(r.description())));
        AssetId shotAsset = new AssetId(UUID.fromString(props.getProperty("shotAssetId")));
        assertEquals(Long.parseLong(props.getProperty("shotVersionCount")),
                ok(runtime.queries().summary(query(), shotAsset)).versionCount());
        contentRestored.close();

        // 3. Hand-edit draft: restored protected by draft, then saves a new FRAME version.
        DraftId handDraftId = new DraftId(UUID.fromString(props.getProperty("handDraftId")));
        var hand = HandEditController.openDraft(session, handDraftId, runtime.resources(),
                runtime.commands(), runtime.queries(), runtime.drafts(), runtime.projects(), ui,
                () -> true, null);
        hand.loading().toCompletableFuture().join();
        assertNull(hand.loadProblem());
        assertTrue(hand.state().baseLoaded());
        assertTrue(hand.dirty());
        assertEquals("强退前手修", hand.state().changeNote());
        assertEquals(Long.parseLong(props.getProperty("handSeq")), hand.sequence());
        var handSaved = hand.save().toCompletableFuture().join();
        assertEquals(Status.OK, handSaved.status(), () -> String.valueOf(handSaved.problem()));
        AssetId frameAsset = new AssetId(UUID.fromString(props.getProperty("frameAssetId")));
        assertEquals(Long.parseLong(props.getProperty("frameVersionCount")) + 1,
                ok(runtime.queries().summary(query(), frameAsset)).versionCount());
        hand.close();
        System.out.println("PHASE2 PART 已恢复整书/双类分镜/手修草稿，手修保存增版一次");

        // 4. Pending stepped save: original key is read once, step stays DONE, revision/version unchanged.
        var committedKey = new OpKey(session.project(), Action.SAVE_ASSET,
                new OperationId(UUID.fromString(props.getProperty("committedOperationId"))));
        var pending = ok(runtime.projects().pending(Optional.of(session)));
        var operation = pending.stream().filter(p -> committedKey.equals(p.key())).findFirst().orElseThrow();
        assertEquals(Status.OK, operation.status());
        var recovered = SettingsEditorController.forRecovery(session, operation.submitted().draft(),
                runtime.queries(), runtime.drafts(), runtime.commands(), runtime.projects(), ui,
                () -> true, null);
        var recoveredResult = recovered.recover(operation).toCompletableFuture().join();
        assertEquals(Status.OK, recoveredResult.status(), () -> String.valueOf(recoveredResult.problem()));
        assertFalse(recovered.hasPendingUnknown());
        await(() -> ok(runtime.projects().pending(Optional.of(session))).isEmpty());
        UUID planId = UUID.fromString(props.getProperty("planId"));
        UUID stepId = UUID.fromString(props.getProperty("stepId"));
        var plan = ok(runtime.plans().get(query(), planId));
        assertEquals(Long.parseLong(props.getProperty("planRevision")), plan.revision(), "恢复不新增计划修订");
        assertEquals(StepState.DONE, plan.ordered().stream().filter(s -> s.spec().id().equals(stepId))
                .findFirst().orElseThrow().state(), "恢复不重复推进步骤");
        AssetId roleAsset = new AssetId(UUID.fromString(props.getProperty("roleAssetId")));
        assertEquals(Long.parseLong(props.getProperty("roleVersionCount")),
                ok(runtime.queries().summary(query(), roleAsset)).versionCount(), "恢复不新增版本");
        assertEquals("计划手改 强退前",
                ((TextContent) ok(runtime.queries().detail(query(),
                        ok(runtime.queries().summary(query(), roleAsset)).current())).content()).text());
        recovered.close();
        System.out.println("PHASE2 PASS 强退后独立进程重开：只恢复成功暂存，原键核对一次，计划不重复推进");
        runtime.close();
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) throw new IllegalArgumentException("usage: EditorD9RecoveryProbe <write|verify> <outDir>");
        var probe = new EditorD9RecoveryProbe(Path.of(args[1]));
        if ("write".equals(args[0])) probe.phase1();
        else if ("verify".equals(args[0])) probe.phase2();
        else throw new IllegalArgumentException("unknown phase " + args[0]);
    }
}

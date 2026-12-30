package org.panelweft.editor.ui;

import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.model.ImportItemInput;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.runtime.PreviewLoader;
import org.panelweft.editor.service.*;
import org.panelweft.editor.support.*;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.editor.support.QueuedUiScheduler.awaitBackground;

class LibraryReviewTest {
    @TempDir Path temp;
    private final InMemoryContractFixture fixture = new InMemoryContractFixture();
    private final Session session = fixture.reset();
    private final ProjectFlowDouble projects = new ProjectFlowDouble();
    private final RecordingWorkbench host = new RecordingWorkbench();
    private final ImageSaveFlowDouble frames = new ImageSaveFlowDouble(fixture.queries(), fixture.commands());
    private final Ref frame = frames.seedFrame("甲", new ResourceId(UUID.randomUUID()), 2);
    private final DelayedSaveDouble saves = new DelayedSaveDouble(frames);
    private final RecordingResources resources = new RecordingResources(fixture.resources());
    private final StructuredDraftDouble stored = new StructuredDraftDouble();
    private final ToggleFailDrafts drafts = new ToggleFailDrafts(stored);
    private final StructureFlowDouble books = new StructureFlowDouble();
    private final QueuedUiScheduler ui = new QueuedUiScheduler();
    private final List<Thread> listeners = new ArrayList<>();

    /** Replace only the named boundary with a deterministic gate, delegating the rest. */
    private static <T> T intercept(Class<T> api, T delegate, String name, Function<Object[], Object> replacement) {
        return api.cast(Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api}, (proxy, method, args) ->
                method.getName().equals(name) ? replacement.apply(args) : method.invoke(delegate, args)));
    }

    private LibraryTab tab(ResourceService images, AssetCommandService commands) {
        var services = new EditorServices(projects, frames, commands, books, drafts, images,
                fixture.dependencies(), fixture.plans(), fixture.tasks(), fixture.events());
        return new LibraryTab(services, host, ui, new Location(View.LIBRARY, session, null, null, null,
                null, null, null, null, null, null, null));
    }

    private Path image() throws Exception {
        var path = temp.resolve("手修.png");
        ImageIO.write(new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB), "png", path.toFile());
        return path;
    }

    private <T> Result<T> delivered(CompletionStage<Result<T>> stage) {
        ui.drain();
        assertTrue(stage.toCompletableFuture().isDone());
        return stage.toCompletableFuture().join();
    }

    private <T> T ok(CompletionStage<Result<T>> stage) {
        var result = delivered(stage);
        assertEquals(Status.OK, result.status(), String.valueOf(result.problem()));
        return result.value();
    }

    private void prepare(HandEditController hand) throws Exception {
        ok(hand.selectTarget(frame.asset(), frame));
        ok(hand.chooseFile(image()));
        hand.onNameChanged("输入");
    }

    @Test
    void backCancelAndDeactivatePreserveHandEditAndExplicitDiscardReleasesOnce() throws Exception {
        var tab = tab(resources, saves);
        var hand = tab.beginHandEdit();
        prepare(hand);
        ui.fireTimers();
        assertNotNull(((AssetEdit) stored.putEdits.getFirst()).preparation());
        assertNull(((AssetEdit) stored.stored(hand.draftId()).edit()).preparation());
        assertEquals(Leave.DISCARD, ok(tab.requestLeave()));
        host.confirmAnswers.add(false);
        tab.returnToLibrary();
        ui.drain();
        tab.deactivate();
        tab.close();
        assertTrue(tab.dirty());
        assertFalse(hand.closed());
        assertTrue(resources.released().isEmpty());
        assertEquals("输入", hand.state().name());
        assertEquals(0, drafts.discardCalls);
        tab.returnToLibrary();
        ui.drain();
        assertTrue(hand.closed());
        assertFalse(tab.dirty());
        assertEquals(1, resources.released().size());
        assertFalse(stored.hasDraft(hand.draftId()));
    }

    @Test
    void newerInputInvalidatesBothConfirmationAndInFlightDiscard() throws Exception {
        var tab = tab(resources, saves);
        var hand = tab.beginHandEdit();
        prepare(hand);
        tab.returnToLibrary();
        hand.onNameChanged("新输入");
        ui.drain();
        assertEquals(0, drafts.discardCalls);
        assertEquals(Leave.DISCARD, ok(tab.requestLeave()));
        var discard = tab.discardConfirmed();
        hand.onNameChanged("再次输入");
        assertEquals(Status.FAILED, delivered(discard).status());
        assertEquals("再次输入", hand.state().name());
        assertTrue(hand.dirtyDraft());
        assertTrue(resources.released().isEmpty());
        assertFalse(hand.closed());
    }

    @Test
    void failedCleanupKeepsPageAndPreparationUntilRetry() throws Exception {
        var release = new CompletableFuture<Result<Unit>>();
        ResourceService failing = intercept(ResourceService.class, resources, "release", args ->
                release.isDone() ? resources.release(session, (PreparationId) args[1]) : release);
        var tab = tab(failing, saves);
        var hand = tab.beginHandEdit();
        prepare(hand);
        drafts.failNextDiscard = true;
        tab.returnToLibrary();
        ui.drain();
        assertTrue(hand.dirtyDraft());
        assertFalse(hand.closed());
        assertTrue(resources.released().isEmpty());
        tab.returnToLibrary();
        ui.drain();
        assertTrue(hand.cleaning());
        assertEquals(Leave.CANCEL, ok(tab.requestLeave()));
        awaitBackground(() -> release.complete(EditorResults.failed(Code.PERSISTENCE_ERROR)));
        ui.drain();
        assertTrue(tab.dirty());
        assertFalse(hand.state().preparationReleased());
        assertFalse(hand.closed());
        assertFalse(host.notifications.isEmpty());
        tab.returnToLibrary();
        ui.drain();
        assertTrue(hand.closed());
        assertEquals(1, resources.released().size());
    }

    @Test
    void savingBlocksBackAndCloseUntilTerminalApplicationAndAck() throws Exception {
        var tab = tab(resources, saves);
        var hand = tab.beginHandEdit();
        prepare(hand);
        saves.holdNextSave();
        var result = hand.save();
        tab.returnToLibrary();
        tab.close();
        assertEquals(Leave.CANCEL, ok(tab.requestLeave()));
        assertFalse(hand.closed());
        assertTrue(resources.released().isEmpty());
        awaitBackground(saves::releaseNext);
        assertTrue(hand.saving());
        ok(result);
        assertEquals(Leave.CLEAN, ok(tab.requestLeave()));
        tab.returnToLibrary();
        ui.drain();
        assertTrue(hand.closed());
        assertEquals(1, projects.acknowledgements.size());
    }

    @Test
    void handPreparationAndUnknownCannotLoseTheirOwner() throws Exception {
        var tab = tab(resources, saves);
        var hand = tab.beginHandEdit();
        ok(hand.selectTarget(frame.asset(), frame));
        resources.holdPrepareAtCall(1);
        Path file = image();
        var prepared = hand.chooseFile(file);
        tab.returnToLibrary();
        assertEquals(Leave.CANCEL, ok(tab.requestLeave()));
        assertFalse(hand.closed());
        resources.releaseHeldPrepare(session, file);
        ok(prepared);
        frames.loseNextReply();
        assertEquals(Status.UNKNOWN, delivered(hand.save()).status());
        tab.returnToLibrary();
        tab.close();
        assertEquals(Leave.CANCEL, ok(tab.requestLeave()));
        assertTrue(resources.released().isEmpty());
        assertFalse(hand.closed());
        ok(hand.verifyUnknown());
        assertFalse(tab.dirty());
        assertEquals(1, saves.writes.size());
    }

    @Test
    void imagePreparationAndUnknownSurviveBackCloseAndTabSwitch() throws Exception {
        var tab = tab(resources, fixture.commands());
        var images = tab.beginImageImport();
        resources.holdPrepareAtCall(1);
        fixture.next("AssetCommandService.importImage", Injection.LOST_REPLY);
        Path file = image();
        assertEquals(Status.OK, images.startBatch(Kind.IMAGE, List.of(ImportItemInput.of(file, "素材"))).status());
        assertEquals(Leave.CANCEL, ok(tab.requestLeave()));
        tab.returnToLibrary();
        ui.drain();
        assertFalse(images.closed());
        resources.releaseHeldPrepare(session, file);
        ui.drain();
        assertTrue(images.hasPendingUnknown());
        var item = images.batch().items().getFirst();
        var operation = new PendingOperation(item.currentKey(), null, null, images.batch().batchId(),
                item.prepared().image().id(), null, null, null, Status.UNKNOWN, java.time.Instant.now());
        assertTrue(tab.ownsPending(operation));
        var unrelated = new PendingOperation(item.currentKey(), null, null, UUID.randomUUID(),
                item.prepared().image().id(), null, null, null, Status.UNKNOWN, java.time.Instant.now());
        assertFalse(tab.ownsPending(unrelated));
        tab.deactivate();
        tab.returnToLibrary();
        tab.close();
        assertEquals(Leave.CANCEL, ok(tab.requestLeave()));
        assertFalse(images.closed());
        assertTrue(resources.released().isEmpty());
        ok(images.verifyItem(item));
        assertFalse(tab.ownsPending(operation));
        assertEquals(Leave.CLEAN, ok(tab.requestLeave()));
        tab.returnToLibrary();
        ui.drain();
        assertTrue(images.closed());
    }

    @Test
    void txtPreviewAndDiscardFailuresRemainVisibleUntilConfirmedAgain() throws Exception {
        var tab = tab(resources, saves);
        var txt = tab.beginNovelImport();
        txt.chooseFile(Files.writeString(temp.resolve("预览.txt"), "原文"));
        ok(txt.readSource());
        txt.onChapterTitleChanged("");
        ui.fireTimers();
        assertTrue(tab.dirty());
        drafts.failNextDiscard = true;
        assertEquals(Leave.DISCARD, ok(tab.requestLeave()));
        assertEquals(Status.FAILED, delivered(tab.discardConfirmed()).status());
        assertTrue(tab.dirty());
        assertEquals("原文", txt.source());
        assertEquals("", txt.chapterTitle());
        assertTrue(stored.hasDraft(txt.draftId()));
        tab.returnToLibrary();
        ui.drain();
        assertTrue(txt.closed());
        assertFalse(stored.hasDraft(txt.draftId()));
    }

    private HandEditController hand(AssetCommandService commands, AssetQueryService queries) {
        return new HandEditController(session, resources, commands, queries, drafts, projects, ui,
                () -> true, () -> listeners.add(Thread.currentThread()));
    }

    @Test
    void handDetailAndSummaryInEitherOrderWaitForUiAndRebindNewInput() throws Exception {
        for (boolean summaryFirst : List.of(true, false)) {
            Ref initial = frames.seedFrame("顺序" + summaryFirst, new ResourceId(UUID.randomUUID()), 2);
            var detail = new CompletableFuture<Result<Detail>>();
            var summary = new CompletableFuture<Result<Summary>>();
            var queries = intercept(AssetQueryService.class, frames, "summary", args -> summary);
            var hand = hand(saves, intercept(AssetQueryService.class, queries, "detail", args ->
                    initial.equals(args[1]) ? frames.detail((Query) args[0], initial) : detail));
            ok(hand.selectTarget(initial.asset(), initial));
            ok(hand.chooseFile(image()));
            var save = hand.save();
            ui.drain();
            hand.onNameChanged("继续输入");
            var target = frames.currentOf(initial.asset());
            Runnable finishDetail = () -> detail.complete(EditorResults.ok(frames.detailOf(target)));
            Runnable finishSummary = () -> summary.complete(frames.summary(new Query(session, UUID.randomUUID()),
                    initial.asset()).toCompletableFuture().join());
            awaitBackground(summaryFirst ? finishSummary : finishDetail);
            ui.drain();
            awaitBackground(summaryFirst ? finishDetail : finishSummary);
            assertFalse(save.toCompletableFuture().isDone());
            assertEquals(initial, hand.base());
            assertNull(hand.savedRef());
            ok(save);
            assertEquals(target, hand.savedRef());
            assertEquals("继续输入", hand.state().name());
            assertTrue(hand.dirtyDraft());
            AssetEdit latest = (AssetEdit) stored.stored(hand.draftId()).edit();
            assertEquals(target, latest.base());
            assertEquals("继续输入", latest.name());
            assertTrue(listeners.stream().allMatch(thread -> thread == Thread.currentThread()));
            hand.close();
        }
    }

    @Test
    void wrongHandAssetCannotAckAndOriginalReceiptRecoversOnce() throws Exception {
        var commands = intercept(AssetCommandService.class, frames, "save", args ->
                frames.save((Write) args[0], (AssetEdit) args[1]).thenApply(result -> {
                    Receipt r = result.value();
                    Binding saved = r.versions().getFirst();
                    return EditorResults.ok(withBindings(r, List.of(new Binding(saved.local(),
                            new Ref(new AssetId(UUID.randomUUID()), saved.saved().version()), saved.versionNumber()))));
                }));
        var hand = hand(commands, frames);
        prepare(hand);
        assertEquals(Status.UNKNOWN, delivered(hand.save()).status());
        assertTrue(hand.dirtyDraft());
        assertNull(hand.savedRef());
        assertTrue(projects.acknowledgements.isEmpty());
        assertTrue(resources.released().isEmpty());
        var key = hand.saves().pendingUnknown(hand.draftId()).key();
        assertEquals(key, ok(hand.verifyUnknown()).key());
        assertEquals(1, projects.acknowledgements.size());
        assertEquals(1, frames.saveWrites.size());
        assertFalse(hand.dirty());
    }

    @Test
    void handVerificationWaitsForOriginalDetailApplication() throws Exception {
        var queries = new DelayedDetailQueries(frames);
        var hand = hand(saves, queries);
        prepare(hand);
        frames.loseNextReply();
        assertEquals(Status.UNKNOWN, delivered(hand.save()).status());
        queries.holdNextDetail();
        var verify = hand.verifyUnknown();
        ui.drain();
        assertFalse(verify.toCompletableFuture().isDone());
        assertTrue(hand.hasPendingUnknown());
        assertTrue(projects.acknowledgements.isEmpty());
        awaitBackground(queries::releaseNext);
        assertFalse(verify.toCompletableFuture().isDone());
        ok(verify);
        assertEquals(1, projects.acknowledgements.size());
        assertEquals(1, saves.writes.size());
    }

    @Test
    void restoredHandEditRequiresSameImageToProtectNewInputAfterCommit() throws Exception {
        var first = hand(saves, frames);
        prepare(first);
        ui.fireTimers();
        first.close();
        ui.drain();
        var restored = HandEditController.openDraft(session, first.draftId(), resources, saves, frames,
                drafts, projects, ui, () -> true, null);
        ui.drain();
        saves.holdNextSave();
        var saved = restored.save();
        ui.drain();
        restored.onNameChanged("保留新正文");
        saves.releaseNext();
        assertEquals(Status.UNKNOWN, delivered(saved).status());
        assertTrue(restored.needsOriginalFile());
        assertTrue(restored.dirtyDraft());
        assertTrue(projects.acknowledgements.isEmpty());
        var key = restored.saves().pendingUnknown(restored.draftId()).key();
        var original = restored.state().contentResource();
        var other = temp.resolve("别的.png");
        ImageIO.write(new BufferedImage(6, 4, BufferedImage.TYPE_INT_RGB), "png", other.toFile());
        assertEquals(Status.FAILED, delivered(restored.chooseFile(other)).status());
        assertEquals(original, restored.state().contentResource());
        assertTrue(restored.needsOriginalFile());
        ok(restored.chooseFile(image()));
        assertEquals(key, ok(restored.verifyUnknown()).key());
        assertEquals(1, saves.writes.size());
        assertEquals(1, projects.acknowledgements.size());
        assertEquals("保留新正文", ((AssetEdit) stored.stored(restored.draftId()).edit()).name());
        assertEquals(restored.savedRef(), stored.stored(restored.draftId()).head().base());
        assertTrue(restored.dirtyDraft());
    }

    @Test
    void mismatchedReceiptAndLookupNeverApplyOrAcknowledgeAnotherOperation() throws Exception {
        var wrong = new OpKey(session.project(), Action.SAVE_ASSET, new OperationId(UUID.randomUUID()));
        var foreign = new CompletableFuture<Receipt>();
        var writes = intercept(AssetCommandService.class, frames, "save", args ->
                frames.save((Write) args[0], (AssetEdit) args[1]).thenApply(result -> {
                    var actual = result.value();
                    var other = new Receipt(wrong, actual.recorded(), actual.versions(), null, List.of(),
                            0, true, UUID.randomUUID());
                    foreign.complete(other);
                    return EditorResults.ok(other);
                }));
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        var commands = intercept(AssetCommandService.class, writes, "receipt", args ->
                reads.getAndIncrement() == 0 ? foreign.thenApply(r -> EditorResults.ok(
                        new Lookup(wrong, EditorResults.ok(r)))) : frames.receipt((Query) args[0], (OpKey) args[1]));
        var hand = hand(commands, frames);
        prepare(hand);
        assertEquals(Status.UNKNOWN, delivered(hand.save()).status());
        assertEquals(Code.OPERATION_MISMATCH, delivered(hand.verifyUnknown()).problem().code());
        assertTrue(hand.hasPendingUnknown());
        assertTrue(hand.dirty());
        assertTrue(projects.acknowledgements.isEmpty());
        assertTrue(resources.released().isEmpty());
        assertNotEquals(wrong, ok(hand.verifyUnknown()).key());
        assertEquals(1, frames.saveWrites.size());
        assertEquals(1, projects.acknowledgements.size());
    }

    @Test
    void handDetailFailureDoesNotRetireInputOrAckAndRetryOnlyReads() throws Exception {
        var queries = new ToggleFailQueries(frames);
        var hand = hand(saves, queries);
        prepare(hand);
        queries.failNextDetail = true;
        assertEquals(Status.UNKNOWN, delivered(hand.save()).status());
        assertEquals(frame, hand.base());
        assertTrue(hand.dirtyDraft());
        assertTrue(resources.released().isEmpty());
        assertTrue(projects.acknowledgements.isEmpty());
        ok(hand.verifyUnknown());
        assertEquals(1, saves.writes.size());
        assertEquals(1, projects.acknowledgements.size());
        assertEquals(2, hand.state().versionNumber());
    }

    @Test
    void handNoChangeWithNoNewBindingKeepsSubmittedBase() throws Exception {
        Path file = image();
        var resource = ok(resources.prepare(session, file)).image().id();
        Ref original = frames.seedFrame("一致", resource, 0);
        var commands = intercept(AssetCommandService.class, frames, "save", args ->
                frames.save((Write) args[0], (AssetEdit) args[1]).thenApply(result -> {
                    assertFalse(result.value().changed());
                    return EditorResults.ok(withBindings(result.value(), List.of()));
                }));
        var hand = hand(commands, frames);
        ok(hand.selectTarget(original.asset(), original));
        ok(hand.chooseFile(file));
        ok(hand.save());
        assertTrue(hand.state().unchanged());
        assertEquals(original, hand.savedRef());
        assertEquals(1, hand.state().versionNumber());
        assertFalse(hand.dirty());
        assertEquals(1, projects.acknowledgements.size());
    }

    @Test
    void acknowledgementFailureKeepsPageUntilRetryWithoutSecondSave() throws Exception {
        var tab = tab(resources, saves);
        var hand = tab.beginHandEdit();
        prepare(hand);
        projects.ackResults.add(EditorResults.failed(Code.PERSISTENCE_ERROR));
        ok(hand.save());
        assertTrue(hand.saves().hasPendingAck());
        assertEquals(Leave.CANCEL, ok(tab.requestLeave()));
        tab.returnToLibrary();
        ui.drain();
        assertFalse(hand.closed());
        ok(hand.saves().retryAcknowledge());
        assertEquals(Leave.CLEAN, ok(tab.requestLeave()));
        assertEquals(1, saves.writes.size());
        assertEquals(2, projects.acknowledgements.size());
        assertEquals(projects.acknowledgements.getFirst(), projects.acknowledgements.getLast());
    }

    @Test
    void closedHandDropsLateDetailAndDoesNotAcknowledge() throws Exception {
        var queries = new DelayedDetailQueries(frames);
        var hand = hand(saves, queries);
        prepare(hand);
        queries.holdNextDetail();
        hand.save();
        ui.drain();
        hand.close();
        int calls = listeners.size();
        awaitBackground(queries::releaseNext);
        ui.drain();
        assertNull(hand.savedRef());
        assertTrue(projects.acknowledgements.isEmpty());
        assertEquals(calls, listeners.size());
    }

    private TxtImportController txt(TaskManager tasks, StructureService structures, AssetCommandService commands) {
        var controller = new TxtImportController(session, commands, structures, drafts, projects, tasks,
                ui, () -> true, () -> listeners.add(Thread.currentThread()), null);
        controller.chooseFile(temp.resolve("原文.txt"));
        return controller;
    }

    private TxtImportController pendingRead(CompletableFuture<Result<String>> read) {
        Job<String> job = new Job<>() {
            final UUID id = UUID.randomUUID();
            @Override public UUID id() { return id; }
            @Override public CompletionStage<Result<String>> completion() { return read; }
        };
        return txt(intercept(TaskManager.class, fixture.tasks(), "submit", args -> job), books, saves);
    }

    @Test
    void backgroundTxtReadDeliversPreviewBeforeCompletingSharedStage() {
        var read = new CompletableFuture<Result<String>>();
        var txt = pendingRead(read);
        var stage = txt.readSource();
        assertSame(stage, txt.readSource());
        var delivery = stage.thenApply(result -> List.of(Thread.currentThread(), txt.source(), txt.sequence()));
        awaitBackground(() -> read.complete(EditorResults.ok("正文")));
        assertFalse(stage.toCompletableFuture().isDone());
        assertFalse(txt.previewing());
        assertTrue(txt.reading());
        ui.drain();
        assertEquals(List.of(Thread.currentThread(), "正文", 1L), delivery.toCompletableFuture().join());
        assertTrue(listeners.stream().allMatch(thread -> thread == Thread.currentThread()));
    }

    @Test
    void cancelledFailedAndClosedReadsDoNotPublishLatePreviews() {
        var read = new CompletableFuture<Result<String>>();
        var txt = pendingRead(read);
        var stage = txt.readSource();
        awaitBackground(() -> read.complete(EditorResults.ok("过期")));
        txt.cancel();
        assertEquals(Code.CANCELLED, delivered(stage).problem().code());
        assertFalse(txt.previewing());
        var failed = new CompletableFuture<Result<String>>();
        var retry = pendingRead(failed);
        var failure = retry.readSource();
        awaitBackground(() -> failed.completeExceptionally(new IllegalArgumentException()));
        assertFalse(failure.toCompletableFuture().isDone());
        assertEquals(Status.FAILED, delivered(failure).status());
        assertNotNull(retry.readProblem());
        var late = new CompletableFuture<Result<String>>();
        var closed = pendingRead(late);
        closed.readSource();
        closed.close();
        int calls = listeners.size();
        awaitBackground(() -> late.complete(EditorResults.ok("不交付")));
        ui.drain();
        assertEquals(calls, listeners.size());
        assertFalse(closed.previewing());
    }

    private static Receipt withBindings(Receipt original, List<Binding> versions) {
        return new Receipt(original.key(), original.recorded(), versions, original.structureRevision(),
                original.objects(), original.affected(), original.changed(), original.diagnostic());
    }

    @Test
    void txtMissingRootWithChapterFirstKeepsNewerInputThroughOriginalKeyRecovery() throws Exception {
        Files.writeString(temp.resolve("原文.txt"), "正文");
        var valid = new CompletableFuture<Receipt>();
        var structures = intercept(StructureService.class, books, "saveNovel", args ->
                books.saveNovel((Write) args[0], (NovelEdit) args[1]).thenApply(result -> {
                    Receipt r = result.value();
                    valid.complete(withBindings(r, r.versions().reversed()));
                    return EditorResults.ok(withBindings(r, List.of(r.versions().getLast())));
                }));
        var commands = intercept(AssetCommandService.class, saves, "receipt", args ->
                valid.thenApply(r -> EditorResults.ok(new Lookup((OpKey) args[1], EditorResults.ok(r)))));
        var txt = txt(fixture.tasks(), structures, commands);
        ok(txt.readSource());
        assertEquals(Status.UNKNOWN, delivered(txt.confirmImport()).status());
        assertFalse(txt.imported());
        assertNull(txt.savedRef());
        assertTrue(projects.acknowledgements.isEmpty());
        txt.onNameChanged("更新");
        assertEquals(Status.FAILED, delivered(txt.cancel()).status());
        ok(txt.verifyUnknown());
        assertEquals(1, books.writes.size());
        assertEquals(1, projects.acknowledgements.size());
        assertEquals(SaveStatus.DIRTY, txt.saveStatus());
        NovelEdit draft = (NovelEdit) stored.stored(txt.draftId()).edit();
        assertEquals("更新", draft.name());
        assertEquals(txt.savedRef(), draft.base());
        assertEquals(txt.savedChapterRef(), draft.chapters().getFirst().base());
        assertNull(draft.source());
    }

    @Test
    void stalePickerSummaryCannotReplaceNewerChoice() {
        Ref older = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "旧选择", "甲");
        Ref newer = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "新选择", "乙");
        var held = new CompletableFuture<Result<Summary>>();
        var queries = intercept(AssetQueryService.class, fixture.queries(), "summary", args ->
                older.asset().equals(args[1]) ? held : fixture.queries().summary((Query) args[0], newer.asset()));
        var previews = new PreviewLoader(session, resources, ui, () -> true, null);
        var picker = new ReferencePickerController(session, queries, books, previews, ui, () -> true, null);
        picker.start(Set.of(Kind.CHARACTER), Use.CHARACTER);
        var old = picker.selectAsset(older.asset());
        ok(picker.selectAsset(newer.asset()));
        held.complete(fixture.queries().summary(new Query(session, UUID.randomUUID()), older.asset()).toCompletableFuture().join());
        assertEquals(Status.FAILED, delivered(old).status());
        assertEquals(newer.asset(), picker.selectedAsset());
    }
}

package org.panelweft.editor;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.editor.model.ImportItemInput;
import org.panelweft.editor.model.ImportItemState;
import org.panelweft.editor.model.ImportPhase;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.ImageImportController;
import org.panelweft.editor.support.CapturingCommands;
import org.panelweft.editor.support.QueuedUiScheduler;
import org.panelweft.editor.support.RecordingResources;
import org.panelweft.editor.support.ToggleFailProjects;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;

import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.editor.support.QueuedUiScheduler.awaitBackground;

class ImageImportReviewTest {
    @TempDir Path temp;
    private final InMemoryContractFixture fixture = new InMemoryContractFixture();
    private final Session session = fixture.reset();
    private final CapturingCommands commands = new CapturingCommands(fixture.commands());
    private final ToggleFailProjects projects = new ToggleFailProjects(fixture.projects());
    private final RecordingResources resources = new RecordingResources(fixture.resources());
    private final QueuedUiScheduler ui = new QueuedUiScheduler();
    private final List<Thread> notifications = new ArrayList<>();
    private final List<OpKey> reads = new ArrayList<>();
    private boolean alive = true;
    private final ImageImportController controller = new ImageImportController(session, new Resources(),
            new Commands(), fixture.tasks(), projects, ui, () -> alive, () -> notifications.add(Thread.currentThread()));
    private UnaryOperator<CompletionStage<Result<Receipt>>> afterWrite = UnaryOperator.identity();
    private CompletableFuture<Result<Lookup>> heldRead;
    private CompletableFuture<Result<Unit>> heldRelease;
    private boolean rejectBeforeRegistration;

    private Path png(String filename) throws Exception {
        Path path = temp.resolve(filename);
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", path.toFile());
        return path;
    }

    private ImportItemState start(String... names) throws Exception {
        Path file = png("asset.png");
        var inputs = Arrays.stream(names).map(name -> ImportItemInput.of(file, name)).toList();
        assertEquals(Status.OK, controller.startBatch(Kind.IMAGE, inputs).status());
        ui.drain();
        return controller.batch().items().getFirst();
    }

    private <T> Result<T> delivered(CompletionStage<Result<T>> stage) {
        ui.drain();
        assertTrue(stage.toCompletableFuture().isDone());
        return stage.toCompletableFuture().join();
    }

    private void assertProtected(ImportItemState item) {
        var owner = controller.batch();
        var key = item.currentKey();
        assertEquals(ImportPhase.UNKNOWN, item.phase());
        assertEquals(new OpKey(session.project(), Action.IMPORT_IMAGE, commands.importWrites.getFirst().id()), key);
        assertEquals(commands.images.getFirst().preparation(), item.prepared().preparation());
        assertEquals(owner.batchId(), commands.images.getFirst().batch());
        assertTrue(controller.dirty());
        assertFalse(item.preparationReleased());
        assertEquals(Code.STATE_CONFLICT, controller.abandonItem(item).problem().code());
        assertEquals(Code.STATE_CONFLICT, delivered(controller.retryItem(item)).problem().code());
        assertEquals(Code.STATE_CONFLICT, delivered(controller.submitOne(item, owner, null)).problem().code());
        assertEquals(Code.STATE_CONFLICT, controller.updateItem(item, "改名", null, null).problem().code());
        assertEquals(key, item.currentKey());
        assertTrue(resources.released().isEmpty());
    }

    @Test
    void exceptionalReplyKeepsFiveRowBatchUntilOriginalReceiptIsAppliedOnce() throws Exception {
        afterWrite = reply -> commands.importWrites.size() == 1
                ? CompletableFuture.failedFuture(new IllegalStateException("lost after commit")) : reply;
        var item = start("a", "b", "c", "d", "e");
        var owner = controller.batch();
        var key = item.currentKey();
        assertFalse(owner.running());
        assertTrue(owner.summaryBalanced());
        assertEquals(4, owner.successCount());
        assertEquals(1, owner.pendingCount());
        assertEquals(4, projects.ackCalls);
        assertProtected(item);
        var next = List.of(ImportItemInput.of(png("new.png"), "新一批"));
        assertEquals(Code.STATE_CONFLICT, controller.startBatch(Kind.FRAME, next).problem().code());
        assertTrue(controller.leaveBlockReason().contains("1 项结果待核对"));
        assertSame(owner, controller.batch());
        assertSame(item, controller.batch().items().getFirst());
        assertEquals(7, fixture.inspect(session.project()).versions());
        fixture.next("AssetCommandService.receipt", Injection.READ_FAILURE);
        assertEquals(Status.FAILED, delivered(controller.verifyItem(item)).status());
        assertProtected(item);
        var verifying = controller.verifyItem(item);
        assertSame(verifying, controller.verifyItem(item));
        assertEquals(Status.OK, delivered(verifying).status());
        assertEquals(List.of(key, key), reads);
        assertEquals(ImportPhase.SUCCESS, item.phase());
        assertEquals(key, item.receipt().key());
        assertEquals(5, owner.successCount());
        assertFalse(controller.dirty());
        assertEquals(Code.STATE_CONFLICT, delivered(controller.verifyItem(item)).problem().code());
        assertEquals(Code.STATE_CONFLICT, delivered(controller.submitOne(item, owner, null)).problem().code());
        assertEquals(5, projects.ackCalls);
        assertEquals(5, commands.importWrites.size());
        assertEquals(7, fixture.inspect(session.project()).versions());
        assertEquals(Status.OK, controller.startBatch(Kind.FRAME, next).status());
        ui.drain();
        assertNotSame(owner, controller.batch());
        assertEquals(8, fixture.inspect(session.project()).versions());
    }

    @Test
    void nullResultDoesNotAcknowledgeReleaseOrAllowResubmission() throws Exception {
        afterWrite = ignored -> CompletableFuture.completedFuture(null);
        assertUnknownUntilLookup();
    }

    @Test
    void absentStageDoesNotAcknowledgeReleaseOrAllowResubmission() throws Exception {
        afterWrite = ignored -> null;
        assertUnknownUntilLookup();
    }

    @Test
    void synchronousThrowAfterDispatchRetainsOperation() throws Exception {
        afterWrite = ignored -> { throw new IllegalStateException("lost after dispatch"); };
        assertUnknownUntilLookup();
    }

    @Test
    void cancelledWaitRetainsOperation() throws Exception {
        afterWrite = ignored -> {
            var reply = new CompletableFuture<Result<Receipt>>();
            reply.cancel(false);
            return reply;
        };
        assertUnknownUntilLookup();
    }

    private void assertUnknownUntilLookup() throws Exception {
        var item = start("lost");
        assertProtected(item);
        assertEquals(0, projects.ackCalls);
        fixture.next("AssetCommandService.receipt", Injection.NO_RECORD);
        assertEquals(Status.UNKNOWN, delivered(controller.verifyItem(item)).value().outcome().status());
        assertProtected(item);
        assertEquals(0, projects.ackCalls);
        assertEquals(Status.OK, delivered(controller.verifyItem(item)).value().outcome().status());
        assertEquals(ImportPhase.SUCCESS, item.phase());
        assertEquals(1, projects.ackCalls);
        assertEquals(1, commands.importWrites.size());
        assertEquals(3, fixture.inspect(session.project()).versions());
    }

    @Test
    void definiteRollbackReleasesOnlyItsPreparationAndRetryWaitsForDelivery() throws Exception {
        fixture.next("AssetCommandService.importImage", Injection.ROLLBACK);
        projects.failNextAcks = 1;
        var item = start("rollback");
        var original = item.currentKey();
        var prep = item.prepared().preparation();
        assertEquals(ImportPhase.FAILED, item.phase());
        assertEquals(List.of(prep), resources.released());
        assertEquals(Status.FAILED, item.pendingDelivery().status());
        assertFalse(controller.canRetry(item));
        assertEquals(Status.OK, delivered(controller.retryAcknowledge(item)).status());
        assertEquals(1, commands.importWrites.size());
        assertTrue(controller.canRetry(item));
        assertEquals(Status.OK, delivered(controller.retryItem(item)).status());
        assertNotEquals(original, item.currentKey());
        assertNotEquals(prep, item.prepared().preparation());
        assertEquals(2, commands.importWrites.size());
        assertEquals(3, fixture.inspect(session.project()).versions());
    }

    @Test
    void preRegistrationFailureIsNotAcknowledged() throws Exception {
        rejectBeforeRegistration = true;
        var item = start("rejected");
        assertEquals(ImportPhase.FAILED, item.phase());
        assertEquals(List.of(item.currentKey()), reads);
        assertEquals(0, projects.ackCalls);
        assertTrue(item.preparationReleased());
        assertFalse(controller.dirty());
    }

    @Test
    void backgroundLookupCompletesOnUiAfterStateAndAckRetryDoesNotApplyTwice() throws Exception {
        fixture.next("AssetCommandService.importImage", Injection.LOST_REPLY);
        var item = start("lost");
        projects.failNextAcks = 1;
        var key = item.currentKey();
        heldRead = new CompletableFuture<>();
        var terminal = commands.receipt(new Query(session, UUID.randomUUID()), key).toCompletableFuture().join();
        var callbackThread = new AtomicReference<Thread>();
        var phase = new AtomicReference<ImportPhase>();
        var verified = controller.verifyItem(item).thenApply(reply -> {
            callbackThread.set(Thread.currentThread());
            phase.set(item.phase());
            return reply;
        });
        ui.drain();
        int before = notifications.size();
        awaitBackground(() -> heldRead.complete(terminal));
        assertEquals(before, notifications.size());
        assertFalse(verified.toCompletableFuture().isDone());
        assertEquals(ImportPhase.UNKNOWN, item.phase());
        assertEquals(Status.OK, delivered(verified).status());
        assertSame(Thread.currentThread(), callbackThread.get());
        assertTrue(notifications.stream().allMatch(thread -> thread == Thread.currentThread()));
        assertEquals(ImportPhase.SUCCESS, phase.get());
        assertTrue(controller.dirty());
        assertEquals(Status.OK, item.pendingDelivery().status());
        assertEquals(Code.STATE_CONFLICT, controller.startBatch(Kind.IMAGE, List.of(item.input())).problem().code());
        var applied = item.receipt();
        assertEquals(Status.OK, delivered(controller.retryAcknowledge(item)).status());
        assertSame(applied, item.receipt());
        assertEquals(key, item.currentKey());
        assertEquals(1, reads.size());
        assertEquals(2, projects.ackCalls);
        assertEquals(1, commands.importWrites.size());
        assertEquals(3, fixture.inspect(session.project()).versions());
        assertTrue(delivered(projects.pending(Optional.of(session))).value().isEmpty());
        assertFalse(controller.dirty());
    }

    @Test
    void recoveredCheckBlocksBatchReplacementUntilExplicitConfirmation() throws Exception {
        afterWrite = reply -> commands.importWrites.size() == 2 ? CompletableFuture.completedFuture(null) : reply;
        start("duplicate", "duplicate");
        var owner = controller.batch();
        var item = owner.items().getLast();
        var key = item.currentKey();
        projects.failNextAcks = 1;
        assertEquals(Status.CHECK, delivered(controller.verifyItem(item)).value().outcome().status());
        assertFalse(owner.running());
        assertEquals(ImportPhase.NEEDS_CONFIRM, item.phase());
        assertEquals(Code.STATE_CONFLICT, delivered(controller.confirmDuplicate(item)).problem().code());
        assertEquals(Code.STATE_CONFLICT, controller.updateItem(item, "new", null, null).problem().code());
        assertEquals(Status.OK, delivered(controller.retryAcknowledge(item)).status());
        assertEquals(Code.STATE_CONFLICT, controller.startBatch(Kind.IMAGE, List.of(item.input())).problem().code());
        assertSame(owner, controller.batch());
        assertEquals(key, item.currentKey());
        assertEquals(Status.OK, delivered(controller.confirmDuplicate(item)).status());
        assertEquals(key.id(), commands.importWrites.getLast().confirmed().prior());
        assertEquals(2, owner.successCount());
        assertFalse(controller.dirty());
    }

    @Test
    void releaseFailureRetainsPausedRowUntilCleanupReallySucceeds() throws Exception {
        var input = ImportItemInput.of(png("mismatch.jpg"), "wrong extension");
        controller.startBatch(Kind.IMAGE, List.of(input));
        ui.drain();
        var item = controller.batch().items().getFirst();
        assertEquals(ImportPhase.WAITING_FORMAT, item.phase());
        heldRelease = new CompletableFuture<>();
        var release = controller.abandonItemAsync(item);
        ui.drain();
        assertFalse(release.toCompletableFuture().isDone());
        assertFalse(item.abandoned());
        assertTrue(controller.dirty());
        assertEquals(Code.STATE_CONFLICT, controller.confirmFormat(item).problem().code());
        awaitBackground(() -> heldRelease.complete(EditorResults.failed(Code.RESOURCE_BUSY)));
        assertTrue(item.releasing());
        assertEquals(Status.FAILED, delivered(release).status());
        assertFalse(item.preparationReleased());
        assertFalse(item.abandoned());
        assertTrue(controller.leaveBlockReason().contains("释放失败"));
        assertEquals(Code.STATE_CONFLICT, controller.startBatch(Kind.IMAGE, List.of(input)).problem().code());
        assertEquals(Code.STATE_CONFLICT, controller.confirmFormat(item).problem().code());
        heldRelease = null;
        assertEquals(Status.OK, delivered(controller.abandonItemAsync(item)).status());
        assertTrue(item.abandoned());
        assertTrue(item.preparationReleased());
        assertFalse(controller.dirty());
        assertEquals(0, commands.importWrites.size());
    }

    @Test
    void lookupWhileNextRowIsPreparingCannotAdvanceSerialBatch() throws Exception {
        fixture.next("AssetCommandService.importImage", Injection.LOST_REPLY);
        resources.holdPrepareAtCall(2);
        var first = start("first", "held", "third");
        assertEquals(Status.OK, delivered(controller.verifyItem(first)).status());
        assertEquals(2, resources.prepareCalls());
        assertTrue(controller.dirty());
        assertEquals(ImportPhase.WAITING, controller.batch().items().getLast().phase());
        resources.releaseHeldPrepare(session, first.input().sourceFile());
        ui.drain();
        assertEquals(3, controller.batch().successCount());
        assertFalse(controller.dirty());
    }

    @Test
    void missingBindingAndMismatchedLookupNeverAcknowledgeAnotherOperation() throws Exception {
        afterWrite = stage -> stage.thenApply(result -> {
            var receipt = result.value();
            return EditorResults.ok(new Receipt(receipt.key(), receipt.recorded(), List.of(), null,
                    List.of(), 0, true, receipt.diagnostic()));
        });
        var item = start("bad binding");
        assertProtected(item);
        var otherKey = new OpKey(session.project(), Action.IMPORT_IMAGE, new OperationId(UUID.randomUUID()));
        heldRead = CompletableFuture.completedFuture(EditorResults.ok(
                new Lookup(otherKey, EditorResults.failed(Code.PERSISTENCE_ERROR))));
        assertEquals(Code.OPERATION_MISMATCH, delivered(controller.verifyItem(item)).problem().code());
        assertProtected(item);
        assertEquals(0, projects.ackCalls);
        heldRead = null;
        assertEquals(Status.OK, delivered(controller.verifyItem(item)).value().outcome().status());
        assertEquals(item.currentKey(), item.receipt().key());
        assertEquals(1, projects.ackCalls);
        assertEquals(1, commands.importWrites.size());
    }

    @Test
    void closingDuringSubmissionDoesNotReleaseOrAcknowledgeLateReply() throws Exception {
        var heldWrite = new CompletableFuture<Result<Receipt>>();
        afterWrite = ignored -> heldWrite;
        var item = start("submitting");
        var outcome = commands.receipt(new Query(session, UUID.randomUUID()), item.currentKey())
                .toCompletableFuture().join().value().outcome();
        assertEquals(ImportPhase.SUBMITTING, item.phase());
        assertTrue(controller.dirty());
        assertEquals(Code.STATE_CONFLICT, controller.abandonItem(item).problem().code());
        int before = notifications.size();
        controller.close();
        awaitBackground(() -> heldWrite.complete(outcome));
        ui.drain();
        assertEquals(before, notifications.size());
        assertTrue(resources.released().isEmpty());
        assertEquals(0, projects.ackCalls);
        assertNull(item.receipt());
        assertEquals(item.currentKey(), delivered(projects.pending(Optional.of(session))).value().getFirst().key());
    }

    @Test
    void closedControllerIgnoresLateLookupAndNeverReleasesProtectedRow() throws Exception {
        fixture.next("AssetCommandService.importImage", Injection.LOST_REPLY);
        var item = start("closed");
        heldRead = new CompletableFuture<>();
        var result = commands.receipt(new Query(session, UUID.randomUUID()), item.currentKey())
                .toCompletableFuture().join();
        var verified = controller.verifyItem(item);
        ui.drain();
        awaitBackground(() -> heldRead.complete(result));
        controller.close();
        int before = notifications.size();
        assertEquals(Code.SESSION_INVALID, delivered(verified).problem().code());
        assertEquals(before, notifications.size());
        assertEquals(ImportPhase.UNKNOWN, item.phase());
        assertTrue(resources.released().isEmpty());
        assertEquals(0, projects.ackCalls);
    }

    @Test
    void invalidatedSessionReleasesOnlyItsUnsubmittedLatePreparation() throws Exception {
        resources.holdPrepareAtCall(1);
        var item = start("prepare");
        assertEquals(ImportPhase.PREPARING, item.phase());
        assertTrue(controller.dirty());
        int before = notifications.size();
        alive = false;
        resources.releaseHeldPrepare(session, item.input().sourceFile());
        ui.drain();
        assertEquals(before, notifications.size());
        assertEquals(1, resources.released().size());
        assertTrue(commands.importWrites.isEmpty());
    }

    private final class Commands implements AssetCommandService {
        @Override public CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) {
            if (rejectBeforeRegistration) return EditorResults.completedFailure(Code.RESOURCE_BUSY);
            return afterWrite.apply(commands.importImage(write, image));
        }
        @Override public CompletionStage<Result<Lookup>> receipt(Query query, OpKey key) {
            reads.add(key);
            return heldRead == null ? commands.receipt(query, key) : heldRead;
        }
        @Override public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) {
            throw new AssertionError();
        }
        @Override public CompletionStage<Result<Receipt>> savePage(Write write, PageEdit page) {
            throw new AssertionError();
        }
        @Override public CompletionStage<Result<Receipt>> replaceSlots(Write write, Swap change) {
            throw new AssertionError();
        }
    }

    private final class Resources implements ResourceService {
        @Override public CompletionStage<Result<PreparedImage>> prepare(Session active, Path file) {
            return resources.prepare(active, file);
        }
        @Override public CompletionStage<Result<Unit>> release(Session active, PreparationId id) {
            return heldRelease == null ? resources.release(active, id) : heldRelease;
        }
        @Override public CompletionStage<Result<ImageInfo>> inspect(Query query, ResourceId id) {
            throw new AssertionError();
        }
        @Override public CompletionStage<Result<ImageHandle>> acquire(Query query, ReadImage request) {
            throw new AssertionError();
        }
        @Override public CompletionStage<Result<Unit>> releaseExport(Session active, UUID lease) {
            throw new AssertionError();
        }
    }
}

package org.panelweft.editor.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.Code;
import org.panelweft.api.Evidence;
import org.panelweft.api.ImportImage;
import org.panelweft.api.Job;
import org.panelweft.api.JobControl;
import org.panelweft.api.Kind;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.PreparedImage;
import org.panelweft.api.Progress;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TaskManager;
import org.panelweft.api.Unit;
import org.panelweft.api.Write;
import org.panelweft.editor.model.ImportBatchState;
import org.panelweft.editor.model.ImportItemInput;
import org.panelweft.editor.model.ImportItemState;
import org.panelweft.editor.model.ImportPhase;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.ui.ReceiptDelivery;

/**
 * F04-A4 image import controller. One batch fixes its kind and UUID; rows run serially in
 * selection order, each with its own preparation, OperationId and receipt. A row is
 * submitted with {@code Write.submitted = null}; no editing draft is involved.
 * Waiting for a format or duplicate decision pauses the batch without holding a
 * transaction or blocking the UI thread.
 */
public final class ImageImportController implements AutoCloseable {
    private final Session session;
    private final ResourceService resources;
    private final AssetCommandService commands;
    private final TaskManager tasks;
    private final ProjectService projects;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;

    private ImportBatchState batch;
    private UUID jobId;
    private JobControl jobControl;
    private CompletableFuture<Result<Unit>> batchDone;
    private final Map<OpKey, CompletableFuture<Result<Lookup>>> verifications = new HashMap<>();
    private boolean closed;

    public ImageImportController(Session session, ResourceService resources, AssetCommandService commands,
                                 TaskManager tasks, ProjectService projects, UiScheduler ui,
                                 BooleanSupplier alive, Runnable listener) {
        this.session = Objects.requireNonNull(session, "session");
        this.resources = Objects.requireNonNull(resources, "resources");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.projects = Objects.requireNonNull(projects, "projects");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
    }

    public Session session() { return session; }
    public ImportBatchState batch() { return batch; }
    public boolean closed() { return closed; }
    public boolean running() { return batch != null && batch.running(); }
    public boolean hasPendingUnknown() {
        return batch != null && batch.pendingCount() > 0;
    }

    public String leaveBlockReason() {
        return batch == null ? null : batch.leaveBlockReason();
    }

    public boolean dirty() {
        return leaveBlockReason() != null;
    }

    private void changed() {
        if (live()) listener.run();
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
    }

    private boolean owns(ImportBatchState owner, ImportItemState item) {
        return live() && owner != null && owner == batch && item != null && owner.items().contains(item);
    }

    public boolean verifying(ImportItemState item) {
        return item != null && verifications.containsKey(item.currentKey());
    }

    private void report() {
        if (jobControl == null || batch == null) return;
        try {
            jobControl.report(new Progress("导入图片 " + batch.processedCount() + "/" + batch.total(),
                    batch.processedCount(), (long) batch.total()));
        } catch (RuntimeException ignored) {
            // Progress reporting must not break the import.
        }
    }

    /** A stopped job may still own unresolved operations or preparations. */
    public Result<Unit> startBatch(Kind kind, List<ImportItemInput> inputs) {
        if (!live()) return EditorResults.failed(Code.SESSION_INVALID, "导入标签已关闭");
        String blocked = leaveBlockReason();
        if (blocked != null) return EditorResults.failed(Code.STATE_CONFLICT, blocked);
        if (kind != Kind.IMAGE && kind != Kind.FRAME) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "导入类型只能是素材或画格", "kind");
        }
        if (inputs == null || inputs.isEmpty()) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "至少选择一个文件", "files");
        }
        var rows = new ArrayList<ImportItemState>();
        for (ImportItemInput input : inputs) {
            if (input == null || input.sourceFile() == null) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "文件参数无效", "files");
            }
            rows.add(new ImportItemState(input));
        }
        var owner = new ImportBatchState(kind, rows);
        var done = new CompletableFuture<Result<Unit>>();
        batch = owner;
        owner.running(true);
        batchDone = done;
        jobControl = null;
        jobId = null;
        changed();
        try {
            Job<Unit> job = tasks.submit(session, "导入图片（" + owner.total() + " 项）", true, control -> {
                ui.run(() -> {
                    if (!live() || batch != owner || done.isDone()) return;
                    jobControl = control;
                    startNext();
                });
                return done;
            });
            if (batch == owner) jobId = job.id();
            EditorResults.guard(job.completion()).whenComplete((result, error) -> ui.run(() -> {
                if (!live() || batch != owner || done.isDone()) return;
                if (result == null || result.status() != Status.OK) {
                    owner.cancelRequested(true);
                    markRemainingNotStarted();
                    maybeFinish();
                }
            }));
        } catch (RuntimeException failure) {
            if (batch == owner) {
                owner.cancelRequested(true);
                markRemainingNotStarted();
                done.complete(EditorResults.failed(Code.INTERNAL, "无法启动导入"));
                maybeFinish();
            }
            return EditorResults.failed(Code.INTERNAL, "无法启动导入");
        }
        return EditorResults.ok(Unit.DONE);
    }

    private void startNext() {
        if (!live() || !running() || batch.active()) return;
        if (batch.cancelRequested() || (jobControl != null && jobControl.cancellationRequested())) {
            batch.cancelRequested(true);
            markRemainingNotStarted();
        }
        ImportItemState next = null;
        for (ImportItemState item : batch.items()) {
            if (item.phase() == ImportPhase.WAITING) {
                next = item;
                break;
            }
        }
        if (next == null) {
            maybeFinish();
            return;
        }
        if (next.name().strip().isEmpty()) {
            next.phase(ImportPhase.FAILED);
            next.problem(EditorResults.problem(Code.INVALID_ARGUMENT, "名称不能为空", "name"));
            changed();
            startNext();
            return;
        }
        prepare(next, batch);
    }

    private CompletionStage<Result<Receipt>> prepare(ImportItemState item, ImportBatchState owner) {
        item.phase(ImportPhase.PREPARING);
        item.problem(null);
        changed();
        report();
        return ui.deliver(() -> owns(owner, item) && item.phase() == ImportPhase.PREPARING
                ? EditorResults.guard(resources.prepare(session, item.input().sourceFile()))
                : EditorResults.<PreparedImage>completedFailure(Code.SESSION_INVALID))
                .handle((result, error) -> error == null ? result
                        : EditorResults.<PreparedImage>failed(Code.PERSISTENCE_ERROR))
                .thenCompose(result -> {
                    if (!owns(owner, item) || item.phase() != ImportPhase.PREPARING) {
                        // This late preparation was never submitted. No other hold belongs to us.
                        if (result.status() == Status.OK) releaseQuietly(result.value().preparation());
                        return EditorResults.completedFailure(Code.SESSION_INVALID);
                    }
                    if (result.status() != Status.OK) {
                        item.phase(ImportPhase.FAILED);
                        item.problem(result.problem());
                        afterItemSettled();
                        return EditorResults.completed(new Result<>(result.status(), null, result.problem()));
                    }
                    item.prepared(result.value());
                    item.preparationReleased(false);
                    item.formatConfirmed(false);
                    if (item.prepared().extensionMismatch()) {
                        item.phase(ImportPhase.WAITING_FORMAT);
                        changed();
                        report();
                        return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "请先确认实际格式"));
                    }
                    return submitPrepared(item, owner, null);
                });
    }

    /** Confirms the detected format difference for the current row and continues the serial batch. */
    public Result<Unit> confirmFormat(ImportItemState item) {
        if (!owns(batch, item)) return EditorResults.failed(Code.INVALID_ARGUMENT, "导入项不属于当前批次");
        if (item.phase() != ImportPhase.WAITING_FORMAT || item.prepared() == null || !item.editable()) {
            return EditorResults.failed(Code.STATE_CONFLICT, "当前项不在等待格式确认");
        }
        item.formatConfirmed(true);
        submitPrepared(item, batch, null);
        return EditorResults.ok(Unit.DONE);
    }

    private CompletionStage<Result<Receipt>> submitPrepared(ImportItemState item, ImportBatchState owner,
                                                             Evidence evidence) {
        // Build and validate the full request before entering the formal write boundary.
        var opId = new OperationId(UUID.randomUUID());
        var key = new OpKey(session.project(), Action.IMPORT_IMAGE, opId);
        var write = new Write(session, opId, evidence, null, null);
        var image = new ImportImage(owner.batchId(), owner.kind(), item.prepared().image().id(),
                item.prepared().preparation(), item.name().strip(), blankToNull(item.sourceNote()),
                blankToNull(item.changeNote()), item.prepared().extensionMismatch() && item.formatConfirmed());
        item.currentKey(key);
        item.problem(null);
        item.phase(ImportPhase.SUBMITTING);
        changed();
        return ui.deliver(() -> owns(owner, item) && key.equals(item.currentKey())
                && item.phase() == ImportPhase.SUBMITTING
                ? EditorResults.guardWrite(commands.importImage(write, image))
                : EditorResults.<Receipt>completedFailure(Code.SESSION_INVALID))
                .handle((reply, error) -> {
                    if (!owns(owner, item) || !key.equals(item.currentKey())
                            || item.phase() != ImportPhase.SUBMITTING) return EditorResults.failed(Code.SESSION_INVALID);
                    // A throw from importImage itself cannot prove that dispatch never happened.
                    Result<Receipt> result = error == null ? validated(key, reply)
                            : EditorResults.failed(Code.PENDING, "导入结果待核对");
                    applyResult(item, owner, result, false);
                    return result;
                });
    }

    /** Reconfirmation may use only the displayed evidence and the same prepared row. */
    public CompletionStage<Result<Receipt>> submitOne(ImportItemState item, ImportBatchState owner,
                                                      Evidence evidence) {
        if (!owns(owner, item)) return EditorResults.completedFailure(Code.INVALID_ARGUMENT);
        if (item.phase() != ImportPhase.NEEDS_CONFIRM || !item.editable() || item.prepared() == null
                || item.preparationReleased() || item.problem() == null || evidence == null
                || !evidence.equals(item.problem().evidence()) || !item.currentKey().id().equals(evidence.prior())) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "请先核对原导入结果"));
        }
        return submitPrepared(item, owner, evidence);
    }

    public CompletionStage<Result<Receipt>> confirmDuplicate(ImportItemState item) {
        if (!owns(batch, item)) return EditorResults.completedFailure(Code.INVALID_ARGUMENT);
        return submitOne(item, batch, item.problem() == null ? null : item.problem().evidence());
    }

    /** IMPORT_IMAGE creates one asset, without an editor DraftMark. Never ACK an unrelated result. */
    private static Result<Receipt> validated(OpKey key, Result<Receipt> result) {
        if (result.status() == Status.OK) {
            Receipt receipt = result.value();
            if (!key.equals(receipt.key()) || receipt.versions().size() != 1
                    || receipt.versions().getFirst().local() != null) {
                return EditorResults.failed(Code.PENDING, "导入回执与原操作不符，请核对");
            }
        } else if (result.status() == Status.CHECK) {
            Evidence evidence = result.problem().evidence();
            if (result.problem().code() != Code.DUPLICATE_NAME || evidence == null
                    || !key.id().equals(evidence.prior())) {
                return EditorResults.failed(Code.PENDING, "导入确认依据与原操作不符，请核对");
            }
        }
        return result;
    }

    /** Apply exactly once, regardless of whether the outcome came from the write or its receipt. */
    private void applyResult(ImportItemState item, ImportBatchState owner, Result<Receipt> result,
                             boolean fromLookup) {
        item.problem(result.problem());
        switch (result.status()) {
            case OK -> {
                item.receipt(result.value());
                item.savedRef(result.value().versions().getFirst().saved());
                item.phase(ImportPhase.SUCCESS);
            }
            case CHECK -> item.phase(ImportPhase.NEEDS_CONFIRM);
            case FAILED -> {
                item.phase(ImportPhase.FAILED);
                if (result.problem().code() == Code.SESSION_INVALID) owner.cancelRequested(true);
            }
            case UNKNOWN -> {
                item.phase(ImportPhase.UNKNOWN);
                afterItemSettled();
                return;
            }
        }
        item.pendingDelivery(result);
        acknowledge(item, owner, fromLookup);
        if (result.status() == Status.FAILED) {
            release(item, owner);
        } else if (result.status() == Status.OK) {
            afterItemSettled();
        }
    }

    /** Only verifies the original key. Complete callers after the UI has applied that row's result. */
    public CompletionStage<Result<Lookup>> verifyItem(ImportItemState item) {
        if (!owns(batch, item)) return EditorResults.completedFailure(Code.INVALID_ARGUMENT);
        if (item.phase() != ImportPhase.UNKNOWN || item.currentKey() == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待核对的导入项"));
        }
        var owner = batch;
        var key = item.currentKey();
        var existing = verifications.get(key);
        if (existing != null) return existing;
        var answer = new CompletableFuture<Result<Lookup>>();
        verifications.put(key, answer);
        changed();
        ui.deliver(() -> owns(owner, item) && key.equals(item.currentKey()) && item.phase() == ImportPhase.UNKNOWN
                ? EditorResults.guard(commands.receipt(new Query(session, UUID.randomUUID()), key))
                : EditorResults.<Lookup>completedFailure(Code.SESSION_INVALID))
                .whenComplete((read, error) -> {
                    verifications.remove(key, answer);
                    if (!owns(owner, item) || !key.equals(item.currentKey()) || item.phase() != ImportPhase.UNKNOWN) {
                        answer.complete(EditorResults.failed(Code.SESSION_INVALID));
                        return;
                    }
                    Result<Lookup> result = error == null ? read : EditorResults.failed(Code.PERSISTENCE_ERROR);
                    if (result.status() == Status.OK && !key.equals(result.value().key())) {
                        result = EditorResults.failed(Code.OPERATION_MISMATCH);
                    }
                    if (result.status() == Status.OK) {
                        var outcome = validated(key, result.value().outcome());
                        if (outcome != result.value().outcome()) result = EditorResults.ok(new Lookup(key, outcome));
                        applyResult(item, owner, outcome, true);
                    } else {
                        item.problem(result.problem());
                        changed();
                    }
                    answer.complete(result);
                });
        return answer;
    }

    private void afterItemSettled() {
        if (!live() || batch == null) return;
        changed();
        if (!running()) return;
        report();
        // An earlier UNKNOWN row can settle while a later row is still in flight.
        if (!batch.active()) startNext();
    }

    private void maybeFinish() {
        if (batch == null) return;
        if (batch.active() || batch.count(ImportPhase.WAITING) > 0) return;
        finishBatch();
    }

    private void finishBatch() {
        if (batch == null) return;
        if (batch.running()) {
            batch.running(false);
            changed();
        }
        if (batchDone != null && !batchDone.isDone()) {
            batchDone.complete(EditorResults.ok(Unit.DONE));
        }
    }

    private void markRemainingNotStarted() {
        if (batch == null) return;
        boolean changed = false;
        for (ImportItemState item : batch.items()) {
            if (item.phase() == ImportPhase.WAITING) {
                item.phase(ImportPhase.NOT_STARTED);
                changed = true;
            }
        }
        if (changed) changed();
    }

    /** Cancels only rows that have not started; the active row finishes normally. */
    public void cancelRemaining() {
        if (closed || batch == null || !batch.running()) return;
        batch.cancelRequested(true);
        markRemainingNotStarted();
        changed();
        if (jobId != null) {
            try {
                tasks.cancel(session, jobId);
            } catch (RuntimeException ignored) {
                // Progress and continuation still come from the row callbacks.
            }
        }
        if (!batch.active()) maybeFinish();
    }

    /** Nonblocking compatibility entry. An outstanding release is never reported as successful. */
    public Result<Unit> abandonItem(ImportItemState item) {
        return abandonItemAsync(item).toCompletableFuture()
                .getNow(EditorResults.failed(Code.PENDING, "正在释放准备资源"));
    }

    /** Explicit abandonment or retry of the original release, never a new import. */
    public CompletionStage<Result<Unit>> abandonItemAsync(ImportItemState item) {
        if (!owns(batch, item)) return EditorResults.completedFailure(Code.INVALID_ARGUMENT);
        if (item.releasing() || item.pendingDelivery() != null || (!item.awaitingDecision()
                && !(item.phase() == ImportPhase.FAILED && item.releaseProblem() != null))) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前项不能放弃"));
        }
        return release(item, batch);
    }

    /** Updates the editable fields of a row that has not been submitted or is awaiting a decision. */
    public Result<Unit> updateItem(ImportItemState item, String name, String sourceNote, String changeNote) {
        if (!owns(batch, item)) return EditorResults.failed(Code.INVALID_ARGUMENT, "导入项不属于当前批次");
        if (!item.editable()) return EditorResults.failed(Code.STATE_CONFLICT, "当前项已提交或待核对");
        if (name == null || name.isBlank()) return EditorResults.failed(Code.INVALID_ARGUMENT, "名称不能为空", "name");
        item.name(name);
        item.sourceNote(sourceNote);
        item.changeNote(changeNote);
        if (item.phase() == ImportPhase.NEEDS_CONFIRM) {
            // The previous CHECK is delivered. Changed fields invalidate its evidence.
            submitPrepared(item, batch, null);
        } else {
            changed();
        }
        return EditorResults.ok(Unit.DONE);
    }

    public boolean canRetry(ImportItemState item) {
        return owns(batch, item) && !batch.running() && !batch.active() && item.phase() == ImportPhase.FAILED
                && !item.abandoned() && item.pendingDelivery() == null && !item.pendingCleanup()
                && item.preparationReleased() && !item.name().isBlank();
    }

    /** A definite, delivered failure releases its hold. A new attempt must prepare the file again. */
    public CompletionStage<Result<Receipt>> retryItem(ImportItemState item) {
        if (!canRetry(item)) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前项不能重试"));
        }
        return prepare(item, batch);
    }

    public CompletionStage<Result<Receipt>> confirmDuplicateFor(ImportItemState item) {
        return confirmDuplicate(item);
    }

    private CompletionStage<Result<Unit>> release(ImportItemState item, ImportBatchState owner) {
        PreparedImage prepared = item.prepared();
        if (prepared == null || item.preparationReleased() || item.releasing()
                || (!item.awaitingDecision() && item.phase() != ImportPhase.FAILED)) {
            return EditorResults.completedFailure(Code.STATE_CONFLICT);
        }
        item.releasing(true);
        item.releaseProblem(null);
        changed();
        return ui.deliver(() -> owns(owner, item) && item.prepared() == prepared
                ? EditorResults.guardWrite(resources.release(session, prepared.preparation()))
                : EditorResults.<Unit>completedFailure(Code.SESSION_INVALID))
                .handle((reply, error) -> {
                    if (!owns(owner, item) || item.prepared() != prepared) return EditorResults.failed(Code.SESSION_INVALID);
                    Result<Unit> result = error == null ? reply : EditorResults.failed(Code.PERSISTENCE_ERROR);
                    item.releasing(false);
                    if (result.status() == Status.OK) {
                        item.preparationReleased(true);
                        if (item.awaitingDecision()) {
                            item.abandoned(true);
                            item.phase(ImportPhase.FAILED);
                            item.problem(EditorResults.problem(Code.CANCELLED, "本项已放弃", null));
                        }
                    } else {
                        item.releaseProblem(result.problem());
                    }
                    afterItemSettled();
                    return result;
                });
    }

    private void releaseQuietly(org.panelweft.api.PreparationId preparation) {
        try {
            EditorResults.guard(resources.release(session, preparation));
        } catch (RuntimeException ignored) {
            // Best-effort cleanup of a late preparation. Core reclaims orphaned holds on reopen.
        }
    }

    public CompletionStage<Result<Unit>> retryAcknowledge(ImportItemState item) {
        if (!owns(batch, item) || item.pendingDelivery() == null || item.acknowledging()) {
            return EditorResults.completedFailure(Code.STATE_CONFLICT);
        }
        return acknowledge(item, batch, false);
    }

    private CompletionStage<Result<Unit>> acknowledge(ImportItemState item, ImportBatchState owner,
                                                        boolean fromLookup) {
        OpKey key = item.currentKey();
        var displayed = item.pendingDelivery();
        item.acknowledging(true);
        changed();
        return ui.deliver(() -> {
            if (!owns(owner, item) || !key.equals(item.currentKey())) return CompletableFuture.completedFuture(false);
            // Direct FAILED may have been rejected before registration. Require the complete durable problem.
            if (!fromLookup && displayed.status() == Status.FAILED) {
                return ReceiptDelivery.confirmDisplayed(projects, commands, Optional.of(session), key, displayed);
            }
            return projects.acknowledge(Optional.of(session), key, displayed.status())
                    .thenApply(ack -> ack != null && ack.status() == Status.OK);
        }).handle((ok, error) -> {
            if (!owns(owner, item) || !key.equals(item.currentKey()) || item.pendingDelivery() != displayed) {
                return EditorResults.failed(Code.SESSION_INVALID);
            }
            item.acknowledging(false);
            boolean delivered = error == null && Boolean.TRUE.equals(ok);
            if (delivered) item.pendingDelivery(null);
            changed();
            return delivered ? EditorResults.ok(Unit.DONE) : EditorResults.failed(Code.PENDING, "结果交付确认失败");
        });
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (batch != null) {
            batch.running(false);
            batch.cancelRequested(true);
            markRemainingNotStarted();
            for (ImportItemState item : batch.items()) {
                if (item.awaitingDecision() || item.phase() == ImportPhase.FAILED) {
                    // Idle preparations are safe to release; in-flight/UNKNOWN rows stay protected.
                    if (item.prepared() != null && !item.preparationReleased()) {
                        releaseQuietly(item.prepared().preparation());
                    }
                }
            }
        }
        if (jobId != null) {
            try {
                tasks.cancel(session, jobId);
            } catch (RuntimeException ignored) {
                // Job may already be finished.
            }
        }
        if (batchDone != null && !batchDone.isDone()) {
            batchDone.complete(EditorResults.failed(Code.SESSION_INVALID, "导入标签已关闭"));
        }
        verifications.values().forEach(answer -> answer.complete(EditorResults.failed(Code.SESSION_INVALID)));
        verifications.clear();
    }
}

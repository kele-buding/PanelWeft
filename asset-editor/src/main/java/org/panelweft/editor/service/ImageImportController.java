package org.panelweft.editor.service;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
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
import org.panelweft.api.Binding;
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
import org.panelweft.api.Problem;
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
    private Job<Unit> batchJob;
    private UUID jobId;
    private JobControl jobControl;
    private CompletableFuture<Result<Unit>> batchDone;
    private final Map<UUID, CompletableFuture<Result<Receipt>>> answers = new HashMap<>();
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
        return batch != null && batch.items().stream().anyMatch(item -> item.phase() == ImportPhase.UNKNOWN);
    }
    /** True while an unsubmitted hand-edit-like row is still being prepared or confirmed. */
    public boolean dirty() {
        return batch != null && (batch.running() || batch.active() || batch.count(ImportPhase.WAITING) > 0
                || batch.items().stream().anyMatch(item -> item.phase() == ImportPhase.NEEDS_CONFIRM
                && !item.abandoned()));
    }

    private void changed() {
        if (!closed) listener.run();
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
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

    /** Validates and starts one serial batch. Rejects while another batch is running. */
    public Result<Unit> startBatch(Kind kind, List<ImportItemInput> inputs) {
        if (closed) return EditorResults.failed(Code.SESSION_INVALID, "导入标签已关闭");
        if (kind != Kind.IMAGE && kind != Kind.FRAME) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "导入类型只能是素材或画格", "kind");
        }
        if (inputs == null || inputs.isEmpty()) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "至少选择一个文件", "files");
        }
        if (batch != null && batch.running()) {
            return EditorResults.failed(Code.STATE_CONFLICT, "仍有导入批次在进行");
        }
        var rows = new ArrayList<ImportItemState>();
        for (ImportItemInput input : inputs) {
            if (input == null || input.sourceFile() == null) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "文件参数无效", "files");
            }
            rows.add(new ImportItemState(input));
        }
        batch = new ImportBatchState(kind, rows);
        batch.running(true);
        batchDone = new CompletableFuture<>();
        changed();
        try {
            Job<Unit> job = tasks.submit(session, "导入图片（" + batch.total() + " 项）", true, control -> {
                jobControl = control;
                ui.run(this::startNext);
                return batchDone;
            });
            batchJob = job;
            jobId = job.id();
            EditorResults.guard(job.completion()).whenComplete((result, error) -> ui.run(() -> {
                if (closed || batch == null || batchDone == null) return;
                if (!batchDone.isDone()) {
                    // The task layer ended the job early (cancelled or session invalid).
                    if (result == null || result.status() != Status.OK) {
                        markRemainingNotStarted();
                        finishBatch();
                    }
                }
            }));
        } catch (RuntimeException failure) {
            batch.running(false);
            batchDone.complete(EditorResults.failed(Code.INTERNAL, "无法启动导入"));
            changed();
            return EditorResults.failed(Code.INTERNAL, "无法启动导入");
        }
        return EditorResults.ok(Unit.DONE);
    }

    private void startNext() {
        if (!live() || batch == null) return;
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
        final ImportItemState target = next;
        target.phase(ImportPhase.PREPARING);
        target.problem(null);
        changed();
        report();
        final ImportBatchState owner = batch;
        EditorResults.guard(resources.prepare(session, target.input().sourceFile())).whenComplete((prep, error) ->
                ui.run(() -> {
                    if (!live() || batch != owner || target.phase() != ImportPhase.PREPARING) {
                        if (prep != null && prep.status() == Status.OK && prep.value() != null
                                && (closed || batch != owner)) {
                            // A late preparation belongs to a dead view: release only it.
                            releaseQuietly(prep.value().preparation());
                        }
                        return;
                    }
                    if (prep == null || prep.status() != Status.OK) {
                        target.phase(ImportPhase.FAILED);
                        target.problem(prep == null ? EditorResults.problem(Code.PERSISTENCE_ERROR, "准备图片失败", null)
                                : prep.problem());
                        changed();
                        afterItemSettled();
                        return;
                    }
                    PreparedImage prepared = prep.value();
                    target.prepared(prepared);
                    if (prepared.extensionMismatch() && !target.formatConfirmed()) {
                        target.phase(ImportPhase.WAITING_FORMAT);
                        changed();
                        report();
                        return;
                    }
                    submitPrepared(target, owner, null);
                }));
    }

    /** Confirms the detected format difference for the current row and continues the serial batch. */
    public Result<Unit> confirmFormat(ImportItemState item) {
        if (!live() || batch == null || item == null || !batch.items().contains(item)) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "导入项不属于当前批次");
        }
        if (item.phase() != ImportPhase.WAITING_FORMAT || item.prepared() == null) {
            return EditorResults.failed(Code.STATE_CONFLICT, "当前项不在等待格式确认");
        }
        item.formatConfirmed(true);
        changed();
        submitPrepared(item, batch, null);
        return EditorResults.ok(Unit.DONE);
    }

    private void submitPrepared(ImportItemState item, ImportBatchState owner, Evidence evidence) {
        if (item.prepared() == null) {
            item.phase(ImportPhase.FAILED);
            item.problem(EditorResults.problem(Code.STATE_CONFLICT, "尚未准备图片", null));
            changed();
            afterItemSettled();
            return;
        }
        if (item.prepared().extensionMismatch() && !item.formatConfirmed()) {
            item.phase(ImportPhase.WAITING_FORMAT);
            changed();
            return;
        }
        OperationId opId = new OperationId(UUID.randomUUID());
        OpKey key = new OpKey(session.project(), Action.IMPORT_IMAGE, opId);
        item.currentKey(key);
        item.problem(null);
        item.abandoned(false);
        item.phase(ImportPhase.SUBMITTING);
        changed();
        var write = new Write(session, opId, evidence, null, null);
        var image = new ImportImage(owner.batchId(), owner.kind(), item.prepared().image().id(),
                item.prepared().preparation(), item.name().strip(), blankToNull(item.sourceNote()),
                blankToNull(item.changeNote()), item.prepared().extensionMismatch() && item.formatConfirmed());
        EditorResults.guard(commands.importImage(write, image)).whenComplete((result, error) ->
                ui.run(() -> onImportResult(item, owner, result)));
    }

    /**
     * Public single-row submission entry used by D8 callers and tests. Only a prepared,
     * not-yet-submitting row of the current batch is accepted; an UNKNOWN row never gets a
     * new key. The returned future completes with this confirmation's result.
     */
    public CompletionStage<Result<Receipt>> submitOne(ImportItemState item, ImportBatchState owner,
                                                      Evidence evidence) {
        if (!live() || owner == null || batch != owner || item == null || !owner.items().contains(item)) {
            return EditorResults.completedFailure(Code.INVALID_ARGUMENT);
        }
        if (item.phase() == ImportPhase.SUBMITTING || item.phase() == ImportPhase.UNKNOWN) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT,
                    item.phase() == ImportPhase.UNKNOWN ? "原导入结果待核对，禁止换号重提" : "正在提交"));
        }
        if (item.prepared() == null || item.preparationReleased()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "缺少有效准备"));
        }
        if (evidence != null && (item.phase() != ImportPhase.NEEDS_CONFIRM || item.problem() == null)) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有可确认的同名结果"));
        }
        CompletableFuture<Result<Receipt>> answer = new CompletableFuture<>();
        answers.put(item.rowKey(), answer);
        submitPrepared(item, owner, evidence);
        return answer;
    }

    /** Confirms a DUPLICATE_NAME CHECK with a fresh OperationId and the displayed Evidence. */
    public CompletionStage<Result<Receipt>> confirmDuplicate(ImportItemState item) {
        if (!live() || batch == null || item == null || !batch.items().contains(item)) {
            return EditorResults.completedFailure(Code.INVALID_ARGUMENT);
        }
        if (item.phase() != ImportPhase.NEEDS_CONFIRM || item.problem() == null
                || item.problem().code() != Code.DUPLICATE_NAME || item.problem().evidence() == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待确认的同名结果"));
        }
        return submitOne(item, batch, item.problem().evidence());
    }

    private void onImportResult(ImportItemState item, ImportBatchState owner, Result<Receipt> raw) {
        if (closed || batch != owner || !owner.items().contains(item) || item.phase() != ImportPhase.SUBMITTING) {
            return;
        }
        Result<Receipt> result = raw == null ? EditorResults.failed(Code.INTERNAL, "导入未返回结果") : raw;
        CompletableFuture<Result<Receipt>> answer = answers.remove(item.rowKey());
        switch (result.status()) {
            case OK -> {
                item.phase(ImportPhase.SUCCESS);
                item.problem(null);
                item.receipt(result.value());
                Binding binding = result.value().versions().isEmpty() ? null : result.value().versions().getFirst();
                item.savedRef(binding == null ? null : binding.saved());
                item.abandoned(false);
                acknowledge(item.currentKey(), Status.OK);
                changed();
                if (answer != null) answer.complete(result);
                afterItemSettled();
            }
            case CHECK -> {
                item.phase(ImportPhase.NEEDS_CONFIRM);
                item.problem(result.problem());
                acknowledge(item.currentKey(), Status.CHECK);
                changed();
                if (answer != null) answer.complete(result);
            }
            case FAILED -> {
                item.phase(ImportPhase.FAILED);
                item.problem(result.problem());
                acknowledge(item.currentKey(), Status.FAILED);
                if (result.problem() != null && result.problem().code() == Code.SESSION_INVALID) {
                    owner.cancelRequested(true);
                }
                changed();
                if (answer != null) answer.complete(result);
                releaseThen(item, owner, this::afterItemSettled);
            }
            case UNKNOWN -> {
                item.phase(ImportPhase.UNKNOWN);
                item.problem(result.problem() != null ? result.problem()
                        : EditorResults.problem(Code.PENDING, "导入结果待核对", null));
                // Keep currentKey and the preparation protected; never acknowledge or resubmit.
                changed();
                if (answer != null) answer.complete(result);
                afterItemSettled();
            }
        }
    }

    /** Only verifies the original key of an UNKNOWN row; never submits a new operation. */
    public CompletionStage<Result<Lookup>> verifyItem(ImportItemState item) {
        if (!live() || batch == null || item == null || !batch.items().contains(item)) {
            return EditorResults.completedFailure(Code.INVALID_ARGUMENT);
        }
        if (item.phase() != ImportPhase.UNKNOWN || item.currentKey() == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待核对的导入项"));
        }
        final OpKey key = item.currentKey();
        return EditorResults.guard(commands.receipt(new Query(session, UUID.randomUUID()), key))
                .whenComplete((lookup, error) -> ui.run(() -> {
                    if (!live() || batch == null || item.phase() != ImportPhase.UNKNOWN
                            || !key.equals(item.currentKey())) return;
                    if (lookup == null || lookup.status() != Status.OK) return;
                    Result<Receipt> inner = lookup.value().outcome();
                    if (inner.status() == Status.UNKNOWN) return;
                    applyLookup(item, inner);
                }));
    }

    private void applyLookup(ImportItemState item, Result<Receipt> inner) {
        switch (inner.status()) {
            case OK -> {
                item.phase(ImportPhase.SUCCESS);
                item.problem(null);
                item.receipt(inner.value());
                Binding binding = inner.value().versions().isEmpty() ? null : inner.value().versions().getFirst();
                item.savedRef(binding == null ? null : binding.saved());
                acknowledge(item.currentKey(), Status.OK);
                changed();
                afterItemSettled();
            }
            case CHECK -> {
                item.phase(ImportPhase.NEEDS_CONFIRM);
                item.problem(inner.problem());
                acknowledge(item.currentKey(), Status.CHECK);
                changed();
            }
            case FAILED -> {
                item.phase(ImportPhase.FAILED);
                item.problem(inner.problem());
                acknowledge(item.currentKey(), Status.FAILED);
                changed();
                releaseThen(item, batch, this::afterItemSettled);
            }
            case UNKNOWN -> {
                item.phase(ImportPhase.UNKNOWN);
            }
        }
    }

    private void afterItemSettled() {
        if (!live() || batch == null) return;
        changed();
        report();
        ImportBatchState owner = batch;
        boolean waiting = false;
        for (ImportItemState item : owner.items()) {
            if (item.phase() == ImportPhase.WAITING) { waiting = true; break; }
        }
        if (waiting && !owner.cancelRequested()) {
            startNext();
        } else if (owner.cancelRequested()) {
            markRemainingNotStarted();
            maybeFinish();
        } else {
            maybeFinish();
        }
    }

    private void maybeFinish() {
        if (batch == null) return;
        if (batch.active() || batch.count(ImportPhase.WAITING) > 0) return;
        finishBatch();
    }

    private void finishBatch() {
        if (batch == null) return;
        batch.cancelRequested(true);
        markRemainingNotStarted();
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

    /**
     * Abandons only the current paused row (format difference or duplicate CHECK) and
     * releases its own unconsumed preparation. Submitting/UNKNOWN rows are never abandoned.
     */
    public Result<Unit> abandonItem(ImportItemState item) {
        if (!live() || batch == null || item == null || !batch.items().contains(item)) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "导入项不属于当前批次");
        }
        if (item.phase() == ImportPhase.SUBMITTING || item.phase() == ImportPhase.UNKNOWN) {
            return EditorResults.failed(Code.STATE_CONFLICT, "提交中或待核对项不能放弃");
        }
        if (item.phase() != ImportPhase.WAITING_FORMAT && item.phase() != ImportPhase.NEEDS_CONFIRM) {
            return EditorResults.failed(Code.STATE_CONFLICT, "当前项不在等待确认");
        }
        item.abandoned(true);
        item.phase(ImportPhase.FAILED);
        item.problem(EditorResults.problem(Code.CANCELLED, "本项已放弃", null));
        changed();
        releaseThen(item, batch, this::afterItemSettled);
        return EditorResults.ok(Unit.DONE);
    }

    /** Updates the editable fields of a row that has not been submitted or is awaiting a decision. */
    public Result<Unit> updateItem(ImportItemState item, String name, String sourceNote, String changeNote) {
        if (!live() || batch == null || item == null || !batch.items().contains(item)) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "导入项不属于当前批次");
        }
        if (item.phase() == ImportPhase.SUBMITTING || item.phase() == ImportPhase.UNKNOWN
                || item.phase() == ImportPhase.PREPARING) {
            return EditorResults.failed(Code.STATE_CONFLICT, "当前项已提交或待核对");
        }
        boolean wasConfirm = item.phase() == ImportPhase.NEEDS_CONFIRM;
        item.name(name);
        item.sourceNote(sourceNote);
        item.changeNote(changeNote);
        if (wasConfirm) {
            item.currentKey(null);
            item.problem(null);
            item.abandoned(false);
            changed();
            // Name or notes changed: old evidence is no longer valid; submit a fresh operation.
            submitPrepared(item, batch, null);
        } else {
            changed();
        }
        return EditorResults.ok(Unit.DONE);
    }

    /** Re-submits a definitely failed row that still owns a live preparation, with a new key. */
    public CompletionStage<Result<Receipt>> retryItem(ImportItemState item) {
        if (!live() || batch == null || item == null || !batch.items().contains(item)) {
            return EditorResults.completedFailure(Code.INVALID_ARGUMENT);
        }
        if (item.phase() != ImportPhase.FAILED || item.abandoned()
                || item.prepared() == null || item.preparationReleased()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前项不能重试"));
        }
        if (item.name().strip().isEmpty()) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "名称不能为空", "name"));
        }
        CompletableFuture<Result<Receipt>> answer = new CompletableFuture<>();
        answers.put(item.rowKey(), answer);
        item.currentKey(null);
        item.problem(null);
        submitPrepared(item, batch, null);
        return answer;
    }

    public CompletionStage<Result<Receipt>> confirmDuplicateFor(ImportItemState item) {
        return confirmDuplicate(item);
    }

    private void releaseThen(ImportItemState item, ImportBatchState owner, Runnable after) {
        PreparedImage prepared = item.prepared();
        if (prepared == null || item.preparationReleased()) {
            after.run();
            return;
        }
        EditorResults.guard(resources.release(session, prepared.preparation())).whenComplete((result, error) ->
                ui.run(() -> {
                    if (result != null && result.status() == Status.OK) {
                        item.preparationReleased(true);
                    }
                    changed();
                    after.run();
                }));
    }

    private void releaseQuietly(org.panelweft.api.PreparationId preparation) {
        try {
            EditorResults.guard(resources.release(session, preparation));
        } catch (RuntimeException ignored) {
            // Best-effort cleanup of a late preparation.
        }
    }

    private void acknowledge(OpKey key, Status status) {
        if (key == null) return;
        try {
            EditorResults.guard(projects.acknowledge(Optional.of(session), key, status));
        } catch (RuntimeException ignored) {
            // Delivery confirmation failure does not change the applied terminal result.
        }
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
                if (item.phase() == ImportPhase.NEEDS_CONFIRM || item.phase() == ImportPhase.WAITING_FORMAT) {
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
        answers.clear();
    }
}

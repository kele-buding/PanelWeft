package org.panelweft.editor.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Change;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.Edit;
import org.panelweft.api.Evidence;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Problem;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Write;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.SaveAttempt;
import org.panelweft.editor.model.SavePhase;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.ui.ReceiptDelivery;

/**
 * The single entry for formal saves of one editor. It freezes the clicked snapshot,
 * reuses one operation id per confirmation, routes OK/CHECK/FAILED/UNKNOWN through one
 * terminal path, keeps UNKNOWN blocked on the original key and acknowledges only after
 * the terminal result has been applied locally.
 */
public final class SaveCoordinator implements AutoCloseable {
    /** The editor-specific adapter: encode the frozen snapshot and apply terminal results. */
    public interface Target {
        Session session();
        DraftId draftId();
        Action action();
        long sequence();
        Result<Edit> encode(long sequence);
        CompletionStage<Void> onSaveOk(Receipt receipt, SaveAttempt attempt);
        void onCheck(Problem problem, SaveAttempt attempt);
        void onFailed(Problem problem, SaveAttempt attempt);
        void onUnknown(SaveAttempt attempt);
        boolean canRebase(Code code);
        void installRebase(Ref current, long linkRevision);

        /** Whether a persisted pending operation belongs to this editor (same draft or same asset). */
        default boolean ownsPending(PendingOperation operation) {
            return operation != null && operation.submitted() != null
                    && operation.submitted().draft().equals(draftId());
        }
    }

    private enum Intent { FRESH, CONFIRM, REBASE }

    private record Rebase(Ref current, long linkRevision) { }

    private final Session session;
    private final AssetCommandService commands;
    private final ProjectService projects;
    private final DraftCoordinator drafts;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;

    private SaveAttempt inFlight;
    private final Map<DraftId, SaveAttempt> pendingUnknown = new LinkedHashMap<>();
    private PendingCheck pendingCheck;
    private SaveStatus status = SaveStatus.CLEAN;
    private Problem lastProblem;
    private boolean closed;
    private Problem ackProblem;

    public SaveCoordinator(Session session, AssetCommandService commands, ProjectService projects,
                           DraftCoordinator drafts, UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        this.session = Objects.requireNonNull(session, "session");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.projects = Objects.requireNonNull(projects, "projects");
        this.drafts = Objects.requireNonNull(drafts, "drafts");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
    }

    public Session session() { return session; }
    public SaveStatus status() { return status; }
    public Problem lastProblem() { return lastProblem; }
    public PendingCheck pendingCheck() { return pendingCheck; }
    public SaveAttempt inFlight() { return inFlight; }
    public boolean hasPendingUnknown() { return !pendingUnknown.isEmpty(); }
    public SaveAttempt pendingUnknown(DraftId draftId) { return pendingUnknown.get(draftId); }
    public Problem acknowledgementProblem() { return ackProblem; }
    public boolean closed() { return closed; }

    private void changed() {
        if (!closed) listener.run();
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
    }

    /** Called by the editor after every local edit so stale CHECK confirmations become invalid. */
    public void onEdit(long sequence) {
        if (closed) return;
        if (pendingCheck != null && pendingCheck.attempt().snapshotSeq() != sequence) pendingCheck = null;
        if (status != SaveStatus.AWAITING_VERIFY && status != SaveStatus.SAVING) status = SaveStatus.DIRTY;
        changed();
    }

    public void cancelCheck() {
        if (closed) return;
        pendingCheck = null;
        if (status == SaveStatus.CHECK) status = drafts.dirty() ? SaveStatus.DIRTY : SaveStatus.CLEAN;
        changed();
    }

    /** Called after restoring a draft: the restored content is unsaved relative to the formal version. */
    public void markDirty() {
        if (closed || status == SaveStatus.AWAITING_VERIFY || status == SaveStatus.SAVING) return;
        status = SaveStatus.DIRTY;
        changed();
    }

    public CompletionStage<Result<Receipt>> save(Target target) {
        return submit(Intent.FRESH, target, null, null);
    }

    public CompletionStage<Result<Receipt>> confirmCheck(PendingCheck check, Target target) {
        return submit(Intent.CONFIRM, target, null, check);
    }

    public CompletionStage<Result<Receipt>> saveRebased(PendingCheck check, Target target,
                                                        Ref current, long linkRevision) {
        return submit(Intent.REBASE, target, new Rebase(current, linkRevision), check);
    }

    private CompletionStage<Result<Receipt>> submit(Intent intent, Target target, Rebase rebase, PendingCheck check) {
        if (!live() || target == null || !session.equals(target.session())) {
            return EditorResults.completedFailure(Code.SESSION_INVALID);
        }
        if (!pendingUnknown.isEmpty()) {
            SaveAttempt pending = pendingUnknown.getOrDefault(target.draftId(),
                    pendingUnknown.values().iterator().next());
            Problem problem = pending.problem() != null ? pending.problem()
                    : EditorResults.problem(Code.PENDING, "保存结果待核对，请只核对原操作", null);
            return EditorResults.completed(new Result<>(Status.UNKNOWN, null, problem));
        }
        if (inFlight != null) {
            if (sameConfirmation(inFlight, intent, target, check)) return inFlight.future();
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "已有保存在途"));
        }
        long sequence = target.sequence();
        DraftMark mark = new DraftMark(target.draftId(), sequence);
        Edit snapshot;
        Evidence evidence = null;
        SaveAttempt attempt;
        if (intent == Intent.FRESH) {
            if (pendingCheck != null) {
                if (pendingCheck.attempt().snapshotSeq() == sequence) {
                    return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "请先确认或取消当前核对结果"));
                }
                pendingCheck = null;
            }
            Result<Edit> encoded = target.encode(sequence);
            if (encoded.status() != Status.OK) {
                lastProblem = encoded.problem();
                changed();
                return EditorResults.completed(new Result<Receipt>(encoded.status(), null, encoded.problem()));
            }
            snapshot = encoded.value();
        } else if (intent == Intent.CONFIRM) {
            if (check == null || check != pendingCheck || check.problem().evidence() == null
                    || check.problem().code() != Code.DUPLICATE_NAME) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有可确认的同名结果"));
            }
            SaveAttempt prior = check.attempt();
            Result<Edit> encoded = target.encode(sequence);
            if (encoded.status() != Status.OK) {
                lastProblem = encoded.problem();
                changed();
                return EditorResults.completed(new Result<Receipt>(encoded.status(), null, encoded.problem()));
            }
            snapshot = encoded.value();
            if (prior.snapshotSeq() != sequence || prior.action() != target.action()
                    || !prior.submitted().equals(mark) || !session.equals(prior.write().session())
                    || prior.snapshot() != null && !prior.snapshot().equals(snapshot)) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "稿件已变化，旧确认失效"));
            }
            Evidence token = check.problem().evidence();
            if (!token.prior().equals(prior.opId())) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "确认凭据不匹配"));
            }
            evidence = token;
            pendingCheck = null;
        } else {
            if (check == null || check != pendingCheck || !target.canRebase(check.problem().code())
                    || (check.problem().code() != Code.VERSION_CONFLICT
                    && check.problem().code() != Code.STRUCTURE_CONFLICT)) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有可重定基准的冲突"));
            }
            if (rebase == null || rebase.current() == null) {
                return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少当前版本"));
            }
            Change change = check.problem().differences().isEmpty() ? null : check.problem().differences().getFirst();
            if (change != null && change.current() != null && !change.current().equals(rebase.current())) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前版本已再次变化"));
            }
            pendingCheck = null;
            target.installRebase(rebase.current(), rebase.linkRevision());
            Result<Edit> encoded = target.encode(sequence + 1);
            if (encoded.status() != Status.OK) {
                lastProblem = encoded.problem();
                changed();
                return EditorResults.completed(new Result<Receipt>(encoded.status(), null, encoded.problem()));
            }
            snapshot = encoded.value();
            mark = drafts.markNewEdit(snapshot);
            sequence = mark.sequence();
        }
        OperationId opId = new OperationId(UUID.randomUUID());
        Write write = new Write(session, opId, evidence, mark, null);
        attempt = new SaveAttempt(opId, target.action(), mark, write, snapshot, sequence, check);
        inFlight = attempt;
        status = SaveStatus.SAVING;
        lastProblem = null;
        ackProblem = null;
        drafts.saveStarted();
        changed();
        dispatch(target, attempt);
        return attempt.future();
    }

    private boolean sameConfirmation(SaveAttempt active, Intent intent, Target target, PendingCheck check) {
        if (active.snapshotSeq() != target.sequence() || active.action() != target.action()
                || !active.submitted().draft().equals(target.draftId())) {
            return false;
        }
        if (check != null && active.origin() == check) return true;
        if (intent != Intent.FRESH || check != null || active.write().confirmed() != null) return false;
        Result<Edit> encoded = target.encode(target.sequence());
        return encoded.status() == Status.OK
                && (active.snapshot() == null || encoded.value().equals(active.snapshot()));
    }

    private void dispatch(Target target, SaveAttempt attempt) {
        if (!(attempt.snapshot() instanceof AssetEdit edit) || attempt.action() != Action.SAVE_ASSET) {
            ui.run(() -> onResult(target, attempt, EditorResults.failed(Code.INVALID_ARGUMENT, "不支持的保存类型"), false));
            return;
        }
        CompletionStage<Result<Receipt>> stage = commands.save(attempt.write(), edit);
        EditorResults.guard(stage).whenComplete((result, error) ->
                ui.run(() -> onResult(target, attempt, result, false)));
    }

    private boolean owns(SaveAttempt attempt) {
        return inFlight == attempt || pendingUnknown.get(attempt.submitted().draft()) == attempt;
    }

    private void onResult(Target target, SaveAttempt attempt, Result<Receipt> result, boolean fromLookup) {
        if (!live() || attempt.terminalApplied()) return;
        if (!owns(attempt) && !fromLookup) return;
        switch (result.status()) {
            case OK -> {
                attempt.phase(SavePhase.OK);
                attempt.receipt(result.value());
                CompletionStage<Void> applied;
                try {
                    applied = target.onSaveOk(result.value(), attempt);
                } catch (RuntimeException failure) {
                    applied = CompletableFuture.failedFuture(failure);
                }
                (applied == null ? CompletableFuture.<Void>completedFuture(null) : applied)
                        .handle((ignored, error) -> ignored)
                        .whenComplete((ignored, error) -> ui.run(() -> finishOk(attempt, result, fromLookup)));
            }
            case CHECK -> {
                attempt.phase(SavePhase.CHECK);
                attempt.problem(result.problem());
                target.onCheck(result.problem(), attempt);
                pendingCheck = new PendingCheck(result.problem(), attempt);
                status = SaveStatus.CHECK;
                lastProblem = result.problem();
                finishTerminal(attempt, result, fromLookup);
                attempt.completer().complete(result);
            }
            case FAILED -> {
                attempt.phase(SavePhase.FAILED);
                attempt.problem(result.problem());
                target.onFailed(result.problem(), attempt);
                status = SaveStatus.FAILED;
                lastProblem = result.problem();
                finishTerminal(attempt, result, fromLookup);
                attempt.completer().complete(result);
            }
            case UNKNOWN -> {
                attempt.phase(SavePhase.UNKNOWN);
                attempt.problem(result.problem());
                pendingUnknown.put(attempt.submitted().draft(), attempt);
                status = SaveStatus.AWAITING_VERIFY;
                lastProblem = result.problem();
                if (inFlight == attempt) inFlight = null;
                target.onUnknown(attempt);
                drafts.onSaveUnknown(attempt);
                changed();
                attempt.completer().complete(result);
            }
        }
    }

    private void finishOk(SaveAttempt attempt, Result<Receipt> result, boolean fromLookup) {
        if (!live() || attempt.terminalApplied()) return;
        pendingUnknown.remove(attempt.submitted().draft(), attempt);
        attempt.markTerminal();
        if (inFlight == attempt) inFlight = null;
        lastProblem = null;
        drafts.onSaveTerminal(attempt, result);
        status = drafts.dirty() ? SaveStatus.DIRTY : SaveStatus.SAVED;
        acknowledge(attempt, Status.OK, fromLookup);
        changed();
        attempt.completer().complete(result);
    }

    private void finishTerminal(SaveAttempt attempt, Result<Receipt> result, boolean fromLookup) {
        attempt.markTerminal();
        if (inFlight == attempt) inFlight = null;
        pendingUnknown.remove(attempt.submitted().draft(), attempt);
        drafts.onSaveTerminal(attempt, result);
        acknowledge(attempt, result.status(), fromLookup);
        changed();
    }

    private void acknowledge(SaveAttempt attempt, Status seen, boolean fromLookup) {
        CompletionStage<Boolean> stage;
        try {
            if (seen == Status.FAILED && !fromLookup) {
                stage = ReceiptDelivery.confirmDisplayed(projects, commands, Optional.of(session),
                        attempt.key(), new Result<>(Status.FAILED, null, attempt.problem()));
            } else {
                stage = projects.acknowledge(Optional.of(session), attempt.key(), seen)
                        .thenApply(ack -> ack.status() == Status.OK);
            }
        } catch (RuntimeException failure) {
            stage = CompletableFuture.completedFuture(false);
        }
        stage.whenComplete((ok, error) -> {
            if (error != null || !Boolean.TRUE.equals(ok)) {
                ackProblem = EditorResults.problem(Code.PENDING, "结果交付确认失败，请稍后重试核对", null);
                changed();
            }
        });
    }

    /** Only verifies the original key of a pending UNKNOWN save; never submits again. */
    public CompletionStage<Result<Lookup>> verifyUnknown(Target target) {
        if (!live() || target == null || !session.equals(target.session())) {
            return EditorResults.completedFailure(Code.SESSION_INVALID);
        }
        SaveAttempt attempt = pendingUnknown.get(target.draftId());
        if (attempt == null) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待核对的保存"));
        CompletionStage<Result<Lookup>> stage =
                commands.receipt(new Query(session, UUID.randomUUID()), attempt.key());
        return EditorResults.guard(stage).whenComplete((lookup, error) -> ui.run(() -> {
            if (!live()) return;
            if (lookup.status() != Status.OK) return;
            Result<Receipt> inner = lookup.value().outcome();
            if (inner.status() == Status.UNKNOWN) return;
            onResult(target, attempt, inner, true);
        }));
    }

    /**
     * Rebuilds the pending attempt from a PendingOperation after reopening the project,
     * then only reads the original receipt. A terminal result is applied once and acknowledged.
     */
    public CompletionStage<Result<Lookup>> recover(PendingOperation operation, Target target) {
        if (!live() || target == null || !session.equals(target.session())) {
            return EditorResults.completedFailure(Code.SESSION_INVALID);
        }
        if (operation == null || operation.submitted() == null
                || operation.key().action() != target.action()
                || !target.ownsPending(operation)
                || !session.project().equals(operation.key().project())) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "未决操作与当前编辑不匹配"));
        }
        DraftMark mark = operation.submitted();
        var write = new Write(session, operation.key().id(), null, mark, null);
        var attempt = new SaveAttempt(operation.key().id(), operation.key().action(), mark, write,
                null, mark.sequence(), null);
        attempt.problem(operation.status() == Status.UNKNOWN
                ? EditorResults.problem(Code.PENDING, "保存结果待核对", null) : null);
        pendingUnknown.put(target.draftId(), attempt);
        status = SaveStatus.AWAITING_VERIFY;
        changed();
        CompletionStage<Result<Lookup>> stage =
                commands.receipt(new Query(session, UUID.randomUUID()), attempt.key());
        return EditorResults.guard(stage).whenComplete((lookup, error) -> ui.run(() -> {
            if (!live()) return;
            if (lookup.status() != Status.OK) return;
            Result<Receipt> inner = lookup.value().outcome();
            if (inner.status() == Status.UNKNOWN) return;
            onResult(target, attempt, inner, true);
        }));
    }

    @Override
    public void close() {
        closed = true;
    }
}

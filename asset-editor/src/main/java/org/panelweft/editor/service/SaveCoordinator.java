package org.panelweft.editor.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
import org.panelweft.api.NovelEdit;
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
import org.panelweft.api.ShotOrder;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Unit;
import org.panelweft.api.Write;
import org.panelweft.editor.model.PlanMode;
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
 * the terminal result has been applied locally. State changes and listeners always run on
 * the UI thread; a committed receipt whose local application fails keeps the original key
 * and retries only the receipt read/application, never a new formal write.
 */
public final class SaveCoordinator implements AutoCloseable {
    /** The editor-specific adapter: encode the frozen snapshot and apply terminal results. */
    public interface Target {
        Session session();
        DraftId draftId();
        Action action();
        long sequence();
        Result<Edit> encode(long sequence);
        /**
         * Applies a committed OK receipt on the UI thread. Critical failures must complete the
         * returned stage exceptionally (EditorApplyException); the coordinator then keeps the
         * original key and retries only this application.
         */
        CompletionStage<Void> onSaveOk(Receipt receipt, SaveAttempt attempt);
        void onCheck(Problem problem, SaveAttempt attempt);
        void onFailed(Problem problem, SaveAttempt attempt);
        void onUnknown(SaveAttempt attempt);
        boolean canRebase(Code code);
        void installRebase(Ref current, long linkRevision);

        /** Whether a persisted pending operation belongs to this editor (strict draft identity). */
        default boolean ownsPending(PendingOperation operation) {
            return operation != null && operation.submitted() != null
                    && operation.submitted().draft().equals(draftId());
        }

        /**
         * Whether a definite save failure still protects the same manuscript (same draft,
         * same edit sequence and same content). Used before reporting READY_TO_ACCEPT.
         */
        default Result<Unit> recoveryEligible(SaveAttempt failed) {
            if (failed == null || failed.submitted() == null) {
                return EditorResults.failed(Code.STATE_CONFLICT, "缺少原保存记录");
            }
            if (!draftId().equals(failed.submitted().draft()) || sequence() != failed.snapshotSeq()) {
                return EditorResults.failed(Code.STATE_CONFLICT, "原稿已有新输入，不能恢复受限重存");
            }
            Result<Edit> encoded = encode(sequence());
            if (encoded.status() != Status.OK) {
                return EditorResults.failed(Code.STATE_CONFLICT, "原稿当前不可用，不能恢复受限重存");
            }
            if (failed.snapshot() != null && !sameEdit(encoded.value(), failed.snapshot())) {
                return EditorResults.failed(Code.STATE_CONFLICT, "原稿内容已变化，不能恢复受限重存");
            }
            return EditorResults.ok(Unit.DONE);
        }
    }

    private enum Intent { FRESH, CONFIRM, REBASE }

    private record Rebase(Ref current, long linkRevision) { }

    private record PendingAck(OpKey key, Status status, Result<Receipt> displayed) { }

    private final Session session;
    private final AssetCommandService commands;
    private final StructureService structures;
    private final ProjectService projects;
    private final DraftSink drafts;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;

    private SaveAttempt inFlight;
    private final Map<DraftId, SaveAttempt> pendingUnknown = new LinkedHashMap<>();
    private final Map<OpKey, PendingAck> pendingAcks = new LinkedHashMap<>();
    private final Set<OpKey> acknowledging = new LinkedHashSet<>();
    private final Map<OpKey, CompletableFuture<Result<Unit>>> deliveryWaiters = new LinkedHashMap<>();
    private final Map<OpKey, CompletableFuture<Result<Lookup>>> verifications = new LinkedHashMap<>();
    private final Set<OpKey> completed = new LinkedHashSet<>();
    private PendingCheck pendingCheck;
    private SaveStatus status = SaveStatus.CLEAN;
    private Problem lastProblem;
    private boolean closed;
    private Problem ackProblem;
    private PlanStepHandoff planStep;
    private CompletableFuture<Result<Receipt>> revalidating;

    public SaveCoordinator(Session session, AssetCommandService commands, ProjectService projects,
                           DraftSink drafts, UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        this(session, commands, null, projects, drafts, ui, alive, listener);
    }

    /** Structure-backed saves (SAVE_NOVEL / SAVE_SHOTS) go through the same four-state path. */
    public SaveCoordinator(Session session, AssetCommandService commands, StructureService structures,
                           ProjectService projects, DraftSink drafts, UiScheduler ui,
                           BooleanSupplier alive, Runnable listener) {
        this.session = Objects.requireNonNull(session, "session");
        this.commands = commands;
        this.structures = structures;
        if (commands == null && structures == null) {
            throw new NullPointerException("commands or structures");
        }
        this.projects = Objects.requireNonNull(projects, "projects");
        this.drafts = Objects.requireNonNull(drafts, "drafts");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
    }

    public Session session() { return session; }
    public SaveStatus status() { return status; }
    public boolean saving() { return status == SaveStatus.SAVING; }
    public Problem lastProblem() { return lastProblem; }
    public PendingCheck pendingCheck() { return pendingCheck; }
    public SaveAttempt inFlight() { return inFlight; }
    public boolean hasPendingUnknown() { return !pendingUnknown.isEmpty(); }
    public SaveAttempt pendingUnknown(DraftId draftId) { return pendingUnknown.get(draftId); }
    public Problem acknowledgementProblem() { return ackProblem; }
    public boolean acknowledging() { return !acknowledging.isEmpty(); }
    public boolean hasPendingAck() { return !pendingAcks.isEmpty(); }
    public Set<OpKey> pendingAcknowledgements() { return Set.copyOf(pendingAcks.keySet()); }
    public boolean closed() { return closed; }
    public PlanStepHandoff planStep() { return planStep; }

    /** Panel and workbench saves stay consistent: a non-started or blocked plan step forbids both. */
    public boolean planAllowsSave() {
        return planStep == null || planStep.canSave();
    }

    /** Attaches the manual plan-step context; a null handoff means ordinary editing. */
    public void attachPlanStep(PlanStepHandoff handoff) {
        if (!closed) this.planStep = handoff;
    }

    /** PendingPanel must leave this key with its editor until application and delivery finish. */
    public boolean ownsPending(PendingOperation operation) {
        if (!live() || operation == null || operation.submitted() == null
                || !operation.submitted().draft().equals(drafts.draftId())) return false;
        var key = operation.key();
        var pending = pendingUnknown.get(drafts.draftId());
        return inFlight != null && key.equals(inFlight.key())
                || pending != null && key.equals(pending.key())
                || acknowledging.contains(key) || pendingAcks.containsKey(key);
    }

    /** A workbench close may proceed only after the saved receipt has been acknowledged on the UI queue. */
    public CompletionStage<Result<Unit>> awaitDelivery(OpKey key) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!completed.contains(key)) return EditorResults.completedFailure(Code.OPERATION_MISMATCH);
        if (acknowledging.contains(key)) return deliveryWaiters.computeIfAbsent(key, ignored -> new CompletableFuture<>());
        if (pendingAcks.containsKey(key)) return EditorResults.completedFailure(Code.PENDING);
        return EditorResults.completed(EditorResults.ok(Unit.DONE));
    }

    private void completeDelivery(OpKey key, Result<Unit> result) {
        var waiter = deliveryWaiters.remove(key);
        if (waiter != null) waiter.complete(result);
    }

    private void changed() {
        if (!closed) listener.run();
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
    }

    private static Problem pendingProblem() {
        return EditorResults.problem(Code.PENDING, "保存结果待核对，请只核对原操作", null);
    }

    private void rememberCompleted(OpKey key) {
        completed.add(key);
        while (completed.size() > 256) completed.remove(completed.iterator().next());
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
        SaveAttempt pending = pendingUnknown.get(target.draftId());
        if (pending != null) {
            Problem problem = pending.problem() != null ? pending.problem() : pendingProblem();
            // Only the original key may be verified; never submit a new operation for this draft.
            Result<Receipt> blocked = problem.code() == Code.PENDING
                    ? new Result<>(Status.UNKNOWN, null, problem)
                    : new Result<>(Status.UNKNOWN, null, pendingProblem());
            return EditorResults.completed(blocked);
        }
        if (inFlight != null) {
            if (sameConfirmation(inFlight, intent, target, check)) return inFlight.future();
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "已有保存在途"));
        }
        if (revalidating != null) {
            return revalidating;
        }
        if (planStep != null && planStep.planContext() && planStep.mode() != PlanMode.EXITED) {
            if (planStep.feedbackUnknown()) {
                return EditorResults.completed(new Result<>(Status.UNKNOWN, null,
                        EditorResults.problem(Code.PENDING, "计划反馈结果待核对，请只核对原操作", null)));
            }
            if (!planStep.canSave()) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT,
                        planStep.blockReason() == null ? "计划步骤当前不可保存" : planStep.blockReason()));
            }
            long frozenSeq = target.sequence();
            Result<Edit> preview = target.encode(frozenSeq);
            if (preview.status() != Status.OK) {
                lastProblem = preview.problem();
                changed();
                return EditorResults.completed(new Result<Receipt>(preview.status(), null, preview.problem()));
            }
            Edit previewEdit = check != null && check.attempt().snapshot() != null
                    && intent == Intent.REBASE ? check.attempt().snapshot() : preview.value();
            Ref rebaseTo = rebase == null ? null : rebase.current();
            var gate = new CompletableFuture<Result<Receipt>>();
            revalidating = gate;
            CompletionStage<Result<UUID>> checked;
            try {
                checked = planStep.revalidate(target.draftId(), frozenSeq, previewEdit, rebaseTo);
            } catch (RuntimeException failure) {
                checked = EditorResults.completedFailure(Code.STATE_CONFLICT);
            }
            EditorResults.guard(checked).whenComplete((stepResult, error) -> ui.run(() -> {
                if (revalidating == gate) revalidating = null;
                if (!live()) {
                    gate.complete(EditorResults.failed(Code.SESSION_INVALID));
                    return;
                }
                if (stepResult == null || stepResult.status() != Status.OK) {
                    Result<Receipt> failed = stepResult == null
                            ? EditorResults.failed(Code.STATE_CONFLICT, "计划步骤复验失败")
                            : new Result<>(stepResult.status(), null, stepResult.problem());
                    gate.complete(failed);
                    return;
                }
                if (pendingUnknown.get(target.draftId()) != null || inFlight != null) {
                    gate.complete(EditorResults.failed(Code.STATE_CONFLICT, "稿件状态已变化，请重新保存"));
                    return;
                }
                if (target.sequence() != frozenSeq
                        || intent != Intent.REBASE && !sameCurrentSnapshot(target, frozenSeq, previewEdit)
                        || check != null && check != pendingCheck) {
                    gate.complete(EditorResults.failed(Code.STATE_CONFLICT, "稿件或核对状态已变化，请重新保存"));
                    return;
                }
                CompletionStage<Result<Receipt>> dispatched = proceed(intent, target, rebase, check, stepResult.value());
                dispatched.whenComplete((result, failure) -> {
                    if (failure != null) gate.complete(EditorResults.failed(Code.STATE_CONFLICT, "保存未完成"));
                    else gate.complete(result);
                });
            }));
            return gate;
        }
        return proceed(intent, target, rebase, check, null);
    }

    private static boolean sameCurrentSnapshot(Target target, long sequence, Edit expected) {
        Result<Edit> now = target.encode(sequence);
        return now.status() == Status.OK && Objects.equals(now.value(), expected);
    }

    private CompletionStage<Result<Receipt>> proceed(Intent intent, Target target, Rebase rebase,
                                                     PendingCheck check, UUID stepId) {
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
        Write write = new Write(session, opId, evidence, mark, stepId);
        attempt = new SaveAttempt(opId, target.action(), mark, write, snapshot, sequence, check);
        inFlight = attempt;
        status = SaveStatus.SAVING;
        lastProblem = null;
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
        CompletionStage<Result<Receipt>> stage;
        try {
            if (attempt.action() == Action.SAVE_ASSET && attempt.snapshot() instanceof AssetEdit edit) {
                if (commands == null) {
                    ui.run(() -> onResult(target, attempt,
                            EditorResults.failed(Code.INVALID_ARGUMENT, "不支持的保存类型"), false));
                    return;
                }
                stage = commands.save(attempt.write(), edit);
            } else if (attempt.action() == Action.SAVE_NOVEL && attempt.snapshot() instanceof NovelEdit edit) {
                if (structures == null) {
                    ui.run(() -> onResult(target, attempt,
                            EditorResults.failed(Code.INVALID_ARGUMENT, "不支持整书保存"), false));
                    return;
                }
                stage = structures.saveNovel(attempt.write(), edit);
            } else if (attempt.action() == Action.SAVE_SHOTS && attempt.snapshot() instanceof ShotOrder order) {
                if (structures == null) {
                    ui.run(() -> onResult(target, attempt,
                            EditorResults.failed(Code.INVALID_ARGUMENT, "不支持分镜保存"), false));
                    return;
                }
                stage = structures.saveShots(attempt.write(), order);
            } else {
                ui.run(() -> onResult(target, attempt,
                        EditorResults.failed(Code.INVALID_ARGUMENT, "不支持的保存类型"), false));
                return;
            }
        } catch (RuntimeException failure) {
            // The command may have been dispatched: keep the original key and verify via receipt().
            ui.run(() -> onResult(target, attempt, writeUnknown(), false));
            return;
        }
        EditorResults.guardWrite(stage).whenComplete((result, error) ->
                ui.run(() -> onResult(target, attempt, result, false)));
    }

    private static Result<Receipt> writeUnknown() {
        return new Result<>(Status.UNKNOWN, null,
                EditorResults.problem(Code.PENDING, "写入结果待核对", null));
    }

    private boolean owns(SaveAttempt attempt) {
        return inFlight == attempt || pendingUnknown.get(attempt.submitted().draft()) == attempt;
    }

    private void onResult(Target target, SaveAttempt attempt, Result<Receipt> result, boolean fromLookup) {
        if (!live() || attempt.terminalApplied()) return;
        if (!owns(attempt)) return;
        if (result.status() == Status.OK && !attempt.key().equals(result.value().key())) {
            onResult(target, attempt, writeUnknown(), false);
            return;
        }
        switch (result.status()) {
            case OK -> {
                if (!attempt.beginApply()) return;
                if (fromLookup) drafts.saveStarted();
                attempt.phase(SavePhase.OK);
                attempt.receipt(result.value());
                CompletionStage<Void> applied;
                try {
                    applied = target.onSaveOk(result.value(), attempt);
                } catch (RuntimeException failure) {
                    applied = CompletableFuture.failedFuture(failure);
                }
                if (applied == null) applied = CompletableFuture.failedFuture(new EditorApplyException(null));
                applied.whenComplete((ignored, error) -> ui.run(() -> {
                    if (!live()) {
                        completeLookup(attempt, EditorResults.failed(Code.SESSION_INVALID));
                        return;
                    }
                    if (error != null) {
                        Throwable cause = error instanceof java.util.concurrent.CompletionException ? error.getCause() : error;
                        Problem problem = cause instanceof EditorApplyException apply
                                ? apply.problem()
                                : EditorResults.problem(Code.PENDING,
                                "保存结果应用待核对，请重试核对原操作", null);
                        finishApplyFailed(target, attempt, problem);
                    } else {
                        finishOk(attempt, result, fromLookup);
                    }
                    if (fromLookup) completeLookup(attempt, attempt.lastLookup());
                }));
            }
            case CHECK -> {
                if (pendingCheck != null && pendingCheck.attempt() == attempt) return;
                if (!attempt.beginApply()) return;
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
                if (!attempt.beginApply()) return;
                attempt.phase(SavePhase.FAILED);
                attempt.problem(result.problem());
                target.onFailed(result.problem(), attempt);
                status = SaveStatus.FAILED;
                lastProblem = result.problem();
                finishTerminal(attempt, result, fromLookup);
                if (attempt.write().step() != null && planStep != null) {
                    planStep.beginRecovery(attempt);
                    planStep.recoverAfterSaveFailure(attempt, target::recoveryEligible);
                }
                attempt.completer().complete(result);
            }
            case UNKNOWN -> {
                if (pendingUnknown.get(attempt.submitted().draft()) == attempt) return;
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
        attempt.endApply();
        pendingUnknown.remove(attempt.submitted().draft(), attempt);
        attempt.markTerminal();
        if (inFlight == attempt) inFlight = null;
        lastProblem = null;
        drafts.onSaveTerminal(attempt, result);
        if (drafts.conflict()) {
            status = SaveStatus.DIRTY;
            if (drafts.lastProblem() != null) lastProblem = drafts.lastProblem();
        } else {
            status = drafts.dirty() ? SaveStatus.DIRTY : SaveStatus.SAVED;
        }
        acknowledge(attempt, Status.OK, fromLookup);
        rememberCompleted(attempt.key());
        if (attempt.write().step() != null && planStep != null) {
            planStep.onSaveCommitted(attempt);
        }
        changed();
        attempt.completer().complete(result);
    }

    /**
     * The formal write committed but applying the receipt failed critically (binding/detail/rebind).
     * Keep the original key, frozen input and pending protection; only receipt lookup/application
     * may be retried. No acknowledgement is sent and no new formal save is allowed.
     */
    private void finishApplyFailed(Target target, SaveAttempt attempt, Problem problem) {
        attempt.endApply();
        attempt.phase(SavePhase.UNKNOWN);
        attempt.problem(problem);
        if (inFlight == attempt) inFlight = null;
        pendingUnknown.putIfAbsent(attempt.submitted().draft(), attempt);
        status = SaveStatus.AWAITING_VERIFY;
        lastProblem = problem;
        target.onUnknown(attempt);
        changed();
        Problem pending = EditorResults.problem(Code.PENDING,
                "保存已提交，本地结果应用待核对，请重试核对原操作", null);
        attempt.completer().complete(new Result<>(Status.UNKNOWN, null, pending));
    }

    private void finishTerminal(SaveAttempt attempt, Result<Receipt> result, boolean fromLookup) {
        attempt.endApply();
        attempt.markTerminal();
        if (inFlight == attempt) inFlight = null;
        pendingUnknown.remove(attempt.submitted().draft(), attempt);
        drafts.onSaveTerminal(attempt, result);
        acknowledge(attempt, result.status(), fromLookup);
        rememberCompleted(attempt.key());
        changed();
    }

    private void acknowledge(SaveAttempt attempt, Status seen, boolean fromLookup) {
        OpKey key = attempt.key();
        acknowledging.add(key);
        if (seen == Status.FAILED && !fromLookup) {
            if (commands == null) {
                ackFailed(key, seen, attempt.problem());
                return;
            }
            CompletionStage<Boolean> confirm;
            try {
                confirm = ReceiptDelivery.confirmDisplayed(projects, commands, Optional.of(session), key,
                        new Result<>(Status.FAILED, null, attempt.problem()));
            } catch (RuntimeException failure) {
                confirm = CompletableFuture.completedFuture(false);
            }
            confirm.whenComplete((ok, error) -> ui.run(() -> {
                if (error != null || !Boolean.TRUE.equals(ok)) ackFailed(key, seen, attempt.problem());
                else ackSucceeded(key);
            }));
            return;
        }
        sendAck(key, seen, attempt.problem());
    }

    private void sendAck(OpKey key, Status seen, Problem problem) {
        CompletionStage<Boolean> stage;
        try {
            stage = projects.acknowledge(Optional.of(session), key, seen)
                    .thenApply(ack -> ack != null && ack.status() == Status.OK);
        } catch (RuntimeException failure) {
            stage = CompletableFuture.completedFuture(false);
        }
        stage.whenComplete((ok, error) -> ui.run(() -> {
            if (error != null || !Boolean.TRUE.equals(ok)) ackFailed(key, seen, problem);
            else ackSucceeded(key);
        }));
    }

    private void ackFailed(OpKey key, Status seen, Problem problem) {
        if (!live()) return;
        acknowledging.remove(key);
        Result<Receipt> displayed = seen == Status.FAILED && problem != null
                ? new Result<>(Status.FAILED, null, problem) : null;
        pendingAcks.put(key, new PendingAck(key, seen, displayed));
        ackProblem = EditorResults.problem(Code.PENDING, "结果交付确认失败，请重试确认", null);
        changed();
        completeDelivery(key, EditorResults.failed(Code.PENDING));
    }

    private void ackSucceeded(OpKey key) {
        if (!live()) return;
        acknowledging.remove(key);
        if (pendingAcks.remove(key) != null && pendingAcks.isEmpty()) ackProblem = null;
        changed();
        completeDelivery(key, EditorResults.ok(Unit.DONE));
    }

    /**
     * Retries only the acknowledgement of already-applied terminal results; never re-applies
     * bindings or submits a new formal write.
     */
    public CompletionStage<Result<Unit>> retryAcknowledge() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        return ui.deliver(() -> {
            if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
            if (pendingAcks.isEmpty()) return EditorResults.completed(EditorResults.ok(Unit.DONE));
            var entries = new ArrayList<>(pendingAcks.values());
            CompletionStage<Result<Unit>> chain = EditorResults.completed(EditorResults.ok(Unit.DONE));
            for (PendingAck entry : entries) {
                chain = chain.thenCompose(result -> result.status() == Status.OK
                        ? retryOne(entry) : EditorResults.completed(result));
            }
            return chain;
        });
    }

    private CompletionStage<Result<Unit>> retryOne(PendingAck ack) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!acknowledging.add(ack.key())) return EditorResults.completedFailure(Code.RESOURCE_BUSY);
        CompletionStage<Boolean> stage;
        try {
            if (ack.status() == Status.FAILED) {
                stage = commands == null ? CompletableFuture.completedFuture(false)
                        : ReceiptDelivery.confirmDisplayed(projects, commands, Optional.of(session),
                                ack.key(), ack.displayed());
            } else {
                stage = projects.acknowledge(Optional.of(session), ack.key(), ack.status())
                        .thenApply(reply -> reply != null && reply.status() == Status.OK);
            }
        } catch (RuntimeException failure) {
            stage = CompletableFuture.completedFuture(false);
        }
        var answer = new CompletableFuture<Result<Unit>>();
        stage.whenComplete((ok, error) -> ui.run(() -> {
            if (!live()) {
                answer.complete(EditorResults.failed(Code.SESSION_INVALID));
            } else if (error == null && Boolean.TRUE.equals(ok)) {
                ackSucceeded(ack.key());
                answer.complete(EditorResults.ok(Unit.DONE));
            } else {
                acknowledging.remove(ack.key());
                changed();
                completeDelivery(ack.key(), EditorResults.failed(Code.PENDING));
                answer.complete(EditorResults.failed(Code.PENDING, "交付确认失败，请稍后重试"));
            }
        }));
        return answer;
    }

    private void completeLookup(SaveAttempt attempt, Result<Lookup> result) {
        var pending = verifications.remove(attempt.key());
        if (pending != null) pending.complete(result);
    }

    private CompletionStage<Result<Lookup>> lookupAndApply(Target target, SaveAttempt attempt) {
        CompletionStage<Result<Lookup>> existing = verifications.get(attempt.key());
        if (existing != null) return existing;
        CompletionStage<Result<Lookup>> raw;
        try {
            raw = commands == null ? EditorResults.completedFailure(Code.STATE_CONFLICT)
                    : EditorResults.guard(commands.receipt(new Query(session, UUID.randomUUID()), attempt.key()));
        } catch (RuntimeException failure) {
            raw = EditorResults.completedFailure(Code.PERSISTENCE_ERROR);
        }
        var future = new CompletableFuture<Result<Lookup>>();
        verifications.put(attempt.key(), future);
        raw.whenComplete((lookup, error) -> ui.run(() -> {
            if (!live() || !owns(attempt)) {
                completeLookup(attempt, EditorResults.failed(Code.SESSION_INVALID));
                return;
            }
            if (lookup == null || lookup.status() == Status.OK && !attempt.key().equals(lookup.value().key())) {
                completeLookup(attempt, EditorResults.failed(Code.OPERATION_MISMATCH));
                return;
            }
            if (lookup.status() == Status.OK) {
                attempt.lastLookup(lookup);
                Result<Receipt> inner = lookup.value().outcome();
                if (inner.status() != Status.UNKNOWN) onResult(target, attempt, inner, true);
                // The first verification includes asynchronous application on the UI thread.
                if (inner.status() == Status.OK) return;
            }
            completeLookup(attempt, lookup);
        }));
        return future;
    }

    /** Only verifies the original key of a pending UNKNOWN save; never submits again. */
    public CompletionStage<Result<Lookup>> verifyUnknown(Target target) {
        if (!live() || target == null || !session.equals(target.session())) {
            return EditorResults.completedFailure(Code.SESSION_INVALID);
        }
        SaveAttempt attempt = pendingUnknown.get(target.draftId());
        if (attempt == null) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待核对的保存"));
        if (attempt.applying()) {
            Result<Lookup> last = attempt.lastLookup();
            return EditorResults.completed(last != null ? last
                    : EditorResults.failed(Code.STATE_CONFLICT, "正在应用核对结果"));
        }
        return lookupAndApply(target, attempt);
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
        if (inFlight != null) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        if (completed.contains(operation.key())) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "原操作已核对完成"));
        }
        DraftId draft = operation.submitted().draft();
        SaveAttempt existing = pendingUnknown.get(draft);
        if (existing != null) {
            if (!existing.key().equals(operation.key())) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "该草稿已有另一未决操作"));
            }
            if (existing.applying()) {
                Result<Lookup> last = existing.lastLookup();
                return EditorResults.completed(last != null ? last
                        : EditorResults.failed(Code.STATE_CONFLICT, "正在应用核对结果"));
            }
            return lookupAndApply(target, existing);
        }
        DraftMark mark = operation.submitted();
        var write = new Write(session, operation.key().id(), null, mark, null);
        var attempt = new SaveAttempt(operation.key().id(), operation.key().action(), mark, write,
                null, mark.sequence(), null);
        attempt.problem(operation.status() == Status.UNKNOWN
                ? EditorResults.problem(Code.PENDING, "保存结果待核对", null) : null);
        pendingUnknown.put(draft, attempt);
        status = SaveStatus.AWAITING_VERIFY;
        changed();
        return lookupAndApply(target, attempt);
    }

    @Override
    public void close() {
        closed = true;
        if (revalidating != null) {
            revalidating.complete(EditorResults.failed(Code.SESSION_INVALID));
            revalidating = null;
        }
        for (var key : new ArrayList<>(deliveryWaiters.keySet())) {
            completeDelivery(key, EditorResults.failed(Code.SESSION_INVALID));
        }
        for (var future : new ArrayList<>(verifications.values())) {
            future.complete(EditorResults.failed(Code.SESSION_INVALID));
        }
        verifications.clear();
    }

    /** Same edit ignoring a FRAME draft's session-scoped preparation token. */
    private static boolean sameEdit(Edit first, Edit second) {
        if (Objects.equals(first, second)) return true;
        if (first instanceof AssetEdit a && second instanceof AssetEdit b
                && a.kind() == org.panelweft.api.Kind.FRAME && b.kind() == org.panelweft.api.Kind.FRAME) {
            return Objects.equals(a.base(), b.base())
                    && Objects.equals(a.baseLinkRevision(), b.baseLinkRevision())
                    && Objects.equals(a.name(), b.name())
                    && Objects.equals(a.content(), b.content())
                    && Objects.equals(a.inputs(), b.inputs())
                    && Objects.equals(a.sourceNote(), b.sourceNote())
                    && Objects.equals(a.changeNote(), b.changeNote());
        }
        return false;
    }
}

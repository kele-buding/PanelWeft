package org.panelweft.editor.service;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.panelweft.api.Code;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Problem;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.editor.model.DraftReconcile;
import org.panelweft.editor.model.DraftRebase;
import org.panelweft.editor.model.DraftState;
import org.panelweft.editor.model.SaveAttempt;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.runtime.UiScheduler;

/**
 * One draft channel: sequence, autosave debounce, single in-flight put, late result
 * protection and restore/discard. It never interprets business content and never
 * issues formal writes; a formal save pauses new put starts until its terminal result.
 */
public final class DraftCoordinator implements AutoCloseable {
    public static final long DEFAULT_DEBOUNCE_MS = 800;
    public static final long DEFAULT_MAX_INTERVAL_MS = 5_000;

    private final Session session;
    private final DraftId draftId;
    private final DraftService drafts;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Consumer<DraftState> listener;
    private final long debounceMillis;
    private final long maxIntervalMillis;

    private long sequence;
    private long lastAckedSequence;
    private DraftHead lastHead;
    private boolean dirty;
    private SaveStatus status = SaveStatus.CLEAN;
    private Problem lastProblem;
    private boolean conflict;
    private Edit latestSnapshot;
    private boolean savePaused;
    private UiScheduler.ScheduledHandle timer;
    private long firstPendingAt = -1;
    private PutInFlight inFlight;
    private boolean closed;

    private static final class PutInFlight {
        final DraftMark mark;
        final Edit snapshot;
        final CompletableFuture<Result<DraftHead>> future = new CompletableFuture<>();

        PutInFlight(DraftMark mark, Edit snapshot) {
            this.mark = mark;
            this.snapshot = snapshot;
        }
    }

    public DraftCoordinator(Session session, DraftId draftId, DraftService drafts, UiScheduler ui,
                            BooleanSupplier alive, Consumer<DraftState> listener) {
        this(session, draftId, drafts, ui, alive, listener, DEFAULT_DEBOUNCE_MS, DEFAULT_MAX_INTERVAL_MS);
    }

    public DraftCoordinator(Session session, DraftId draftId, DraftService drafts, UiScheduler ui,
                            BooleanSupplier alive, Consumer<DraftState> listener,
                            long debounceMillis, long maxIntervalMillis) {
        this.session = Objects.requireNonNull(session, "session");
        this.draftId = Objects.requireNonNull(draftId, "draftId");
        this.drafts = Objects.requireNonNull(drafts, "drafts");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? ignored -> { } : listener;
        this.debounceMillis = Math.max(0, debounceMillis);
        this.maxIntervalMillis = Math.max(this.debounceMillis, maxIntervalMillis);
    }

    public Session session() { return session; }
    public DraftId draftId() { return draftId; }
    public long sequence() { return sequence; }
    public long lastAckedSequence() { return lastAckedSequence; }
    public DraftHead lastHead() { return lastHead; }
    public boolean dirty() { return dirty; }
    public SaveStatus status() { return status; }
    public Problem lastProblem() { return lastProblem; }
    public boolean conflict() { return conflict; }
    public boolean closed() { return closed; }
    public boolean savePaused() { return savePaused; }
    public boolean putInFlight() { return inFlight != null; }
    public Edit latestSnapshot() { return latestSnapshot; }

    public DraftState state() {
        return new DraftState(draftId, sequence, lastAckedSequence, lastHead, dirty, status, lastProblem, conflict);
    }

    private void changed() {
        if (!closed) listener.accept(state());
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
    }

    private void cancelTimer() {
        if (timer != null) {
            timer.cancel();
            timer = null;
        }
    }

    /** Increments the edit sequence, marks the channel dirty and schedules an autosave. */
    public DraftMark markNewEdit(Edit snapshot) {
        if (closed) throw new IllegalStateException("草稿通道已关闭");
        sequence++;
        latestSnapshot = Objects.requireNonNull(snapshot, "snapshot");
        dirty = true;
        status = SaveStatus.DIRTY;
        if (firstPendingAt < 0) firstPendingAt = now();
        scheduleAutosave();
        changed();
        return new DraftMark(draftId, sequence);
    }

    /** Replaces the current snapshot after a formal save rebinds the base for newer input. */
    public void replaceSnapshot(Edit snapshot) {
        if (closed) return;
        latestSnapshot = Objects.requireNonNull(snapshot, "snapshot");
        if (dirty) scheduleAutosave();
        changed();
    }

    /** Explicit retry of the latest failed/stuck autosave; same sequence is retried only on request. */
    public void retryAutosave() {
        if (closed || !dirty || savePaused || inFlight != null || latestSnapshot == null) return;
        cancelTimer();
        scheduleAutosave();
    }

    private void scheduleAutosave() {
        if (closed || !dirty || savePaused || inFlight != null || latestSnapshot == null) return;
        cancelTimer();
        long delay = debounceMillis;
        if (firstPendingAt > 0) {
            long elapsed = Math.max(0, now() - firstPendingAt);
            delay = Math.max(0, Math.min(delay, maxIntervalMillis - elapsed));
        }
        timer = ui.schedule(() -> {
            timer = null;
            autosaveTick();
        }, delay);
    }

    private void autosaveTick() {
        if (closed || !dirty || savePaused || inFlight != null || latestSnapshot == null) return;
        var mark = new DraftMark(draftId, sequence);
        var put = new PutInFlight(mark, latestSnapshot);
        inFlight = put;
        CompletionStage<Result<DraftHead>> stage = drafts.put(session, mark, put.snapshot);
        EditorResults.guardWrite(stage).whenComplete((result, error) -> ui.run(() -> {
            put.future.complete(result);
            onPutResult(put, result);
        }));
    }

    /** Explicit flush: sends the current snapshot without waiting for the debounce timer. */
    public CompletionStage<Result<DraftHead>> putNow(DraftMark mark, Edit snapshot) {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (mark == null || snapshot == null || !draftId.equals(mark.draft())) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "草稿标记不匹配"));
        }
        if (inFlight != null) {
            if (inFlight.mark.equals(mark) && inFlight.snapshot.equals(snapshot)) return inFlight.future;
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "暂存仍在进行"));
        }
        cancelTimer();
        var put = new PutInFlight(mark, snapshot);
        inFlight = put;
        CompletionStage<Result<DraftHead>> stage = drafts.put(session, mark, snapshot);
        EditorResults.guardWrite(stage).whenComplete((result, error) -> ui.run(() -> {
            put.future.complete(result);
            onPutResult(put, result);
        }));
        return put.future;
    }

    private void onPutResult(PutInFlight put, Result<DraftHead> result) {
        if (inFlight == put) inFlight = null;
        if (!live()) return;
        if (put.mark.sequence() < lastAckedSequence) {
            if (dirty && sequence > lastAckedSequence) scheduleAutosave();
            return;
        }
        if (result.status() == Status.OK) {
            DraftHead head = result.value();
            lastAckedSequence = Math.max(lastAckedSequence, head.sequence());
            lastHead = head;
            lastProblem = null;
            if (sequence <= lastAckedSequence) {
                status = SaveStatus.DRAFT_SAVED;
                firstPendingAt = -1;
            } else {
                status = SaveStatus.DIRTY;
                scheduleAutosave();
            }
            changed();
        } else if (result.status() == Status.UNKNOWN) {
            verifyUnknownPut(put);
        } else {
            lastProblem = result.problem();
            if (!dirty) {
                // Already saved or discarded: a late failed put must not change the clean state.
            } else if (put.mark.sequence() < sequence) {
                // An older request failed while newer input is queued: schedule the latest snapshot.
                status = SaveStatus.DIRTY;
                scheduleAutosave();
            } else if (sequence > lastAckedSequence) {
                // The latest snapshot failed: keep input and the last verified draft; retry on request or next edit.
                status = SaveStatus.DIRTY;
            } else {
                status = SaveStatus.DRAFT_SAVED;
            }
            changed();
        }
    }

    private void verifyUnknownPut(PutInFlight put) {
        CompletionStage<Result<Optional<Draft>>> stage =
                drafts.read(new Query(session, UUID.randomUUID()), draftId);
        EditorResults.guard(stage).whenComplete((read, error) -> ui.run(() -> {
            if (!live()) return;
            boolean adopted = false;
            if (read.status() == Status.OK && read.value().isPresent()) {
                Draft stored = read.value().get();
                adopted = stored.head().sequence() == put.mark.sequence() && stored.edit().equals(put.snapshot);
                if (adopted) {
                    lastAckedSequence = Math.max(lastAckedSequence, stored.head().sequence());
                    lastHead = stored.head();
                }
            }
            if (adopted || sequence <= lastAckedSequence) {
                status = sequence <= lastAckedSequence ? SaveStatus.DRAFT_SAVED : SaveStatus.DIRTY;
                if (sequence > lastAckedSequence) scheduleAutosave();
            } else {
                // Keep input; do not spin on the same mark. Retry is explicit (retryAutosave) or next edit.
                lastProblem = EditorResults.problem(Code.PENDING, "草稿结果待核对", null);
                status = SaveStatus.DIRTY;
            }
            changed();
        }));
    }

    /** A formal save started: no new autosave starts until the save reaches a terminal state. */
    public void saveStarted() {
        savePaused = true;
        cancelTimer();
        changed();
    }

    /**
     * Called after the controller applied an OK/CHECK/FAILED receipt. For OK the submitted
     * sequence is retired; any newer input stays dirty and is autosaved with the rebound base.
     */
    public void onSaveTerminal(SaveAttempt attempt, Result<Receipt> result) {
        if (closed) return;
        savePaused = false;
        if (result.status() == Status.OK) {
            sequence = Math.max(sequence, attempt.submitted().sequence());
            lastAckedSequence = Math.max(lastAckedSequence, attempt.submitted().sequence());
            if (attempt.submitted().sequence() >= sequence) {
                dirty = false;
                latestSnapshot = null;
                status = SaveStatus.CLEAN;
                firstPendingAt = -1;
            } else {
                dirty = true;
                boolean alreadyStored = lastHead != null && lastHead.sequence() == sequence
                        && status == SaveStatus.DRAFT_SAVED;
                if (alreadyStored) {
                    // The newer snapshot was already re-staged under a valid new sequence.
                    firstPendingAt = -1;
                } else {
                    status = SaveStatus.DIRTY;
                    scheduleAutosave();
                }
            }
        } else if (dirty && latestSnapshot != null) {
            scheduleAutosave();
        }
        changed();
    }

    /** The formal save is UNKNOWN: editing/autosave continues but formal saves stay blocked by SaveCoordinator. */
    public void onSaveUnknown(SaveAttempt attempt) {
        if (closed) return;
        savePaused = false;
        if (dirty && latestSnapshot != null) scheduleAutosave();
        changed();
    }

    public CompletionStage<Result<Optional<Draft>>> restore() {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        return EditorResults.guard(drafts.read(new Query(session, UUID.randomUUID()), draftId));
    }

    /**
     * Safely rebinds a newer local snapshot after a formal save committed. Reads the stored draft:
     * an exact match is reused; an older snapshot with the same content but old basis gets a fresh
     * sequence; a higher sequence or different same-sequence content is a conflict and never overwritten.
     */
    public CompletionStage<DraftRebase> rebindAfterSave(DraftMark submitted, Edit rebound) {
        if (closed) return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
        return ui.deliver(() -> {
            if (closed) return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
            if (sequence <= submitted.sequence()) {
                latestSnapshot = rebound;
                return CompletableFuture.completedFuture(DraftRebase.NONE);
            }
            return EditorResults.guard(drafts.read(new Query(session, UUID.randomUUID()), draftId))
                    .thenCompose(read -> ui.deliver(() -> {
                        if (closed) return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
                        if (read == null || read.status() != Status.OK) {
                            lastProblem = EditorResults.problem(Code.PENDING, "草稿状态待核对，请重试核对原操作", null);
                            changed();
                            return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
                        }
                        if (read.value().isEmpty()) {
                            latestSnapshot = rebound;
                            conflict = false;
                            lastProblem = null;
                            // No stored draft: stage the rebound snapshot under the current (newer) sequence.
                            return persistRebound(rebound, DraftRebase.REBASED);
                        }
                        Draft stored = read.value().get();
                        long storedSeq = stored.head().sequence();
                        if (stored.edit().equals(rebound)) {
                            latestSnapshot = rebound;
                            lastAckedSequence = Math.max(lastAckedSequence, storedSeq);
                            lastHead = stored.head();
                            conflict = false;
                            lastProblem = null;
                            changed();
                            return CompletableFuture.completedFuture(DraftRebase.REUSED);
                        }
                        if (storedSeq > sequence) {
                            conflict = true;
                            lastProblem = EditorResults.problem(Code.STATE_CONFLICT, "草稿序号已被更高输入占用，请核对", null);
                            changed();
                            return CompletableFuture.completedFuture(DraftRebase.CONFLICT);
                        }
                        if (storedSeq == sequence) {
                            if (!sameContentIgnoringBase(stored.edit(), rebound)) {
                                conflict = true;
                                lastProblem = EditorResults.problem(Code.STATE_CONFLICT, "草稿同序内容不一致，已保留本地输入", null);
                                changed();
                                return CompletableFuture.completedFuture(DraftRebase.CONFLICT);
                            }
                            // Same local content with the old basis: discard only the verified stale
                            // stored snapshot, allocate a fresh sequence, then stage the rebound input.
                            return replaceStaleStored(rebound, storedSeq, true);
                        }
                        // Stored draft is an older snapshot of this draft: discard the stale snapshot
                        // first, then keep the current sequence with the new basis.
                        return replaceStaleStored(rebound, storedSeq, false);
                    }));
        });
    }

    /** Discards a verified stale stored snapshot, then stages the rebound local input. */
    private CompletionStage<DraftRebase> replaceStaleStored(Edit rebound, long storedSequence, boolean allocateNewSequence) {
        return discard(new DraftMark(draftId, storedSequence)).thenCompose(discarded -> ui.deliver(() -> {
            if (!live()) return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
            if (discarded.status() != Status.OK) {
                conflict = true;
                lastProblem = discarded.problem() != null ? discarded.problem()
                        : EditorResults.problem(Code.PENDING, "旧草稿清理失败，已保留本地输入", null);
                changed();
                return CompletableFuture.completedFuture(DraftRebase.CONFLICT);
            }
            conflict = false;
            lastProblem = null;
            if (allocateNewSequence || sequence <= storedSequence) markNewEdit(rebound);
            return persistRebound(rebound, DraftRebase.REBASED);
        }));
    }

    /**
     * Persists a rebound snapshot and verifies the result. If a previous put is still in flight
     * the normal queued autosave handles it; deterministic failure keeps local input and reports
     * the draft problem for explicit retry.
     */
    private CompletionStage<DraftRebase> persistRebound(Edit rebound, DraftRebase success) {
        if (closed) return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
        latestSnapshot = rebound;
        changed();
        if (inFlight != null) {
            // An older-basis put is still running; onPutResult will schedule the newest snapshot.
            return CompletableFuture.completedFuture(success);
        }
        cancelTimer();
        var mark = new DraftMark(draftId, sequence);
        var put = new PutInFlight(mark, rebound);
        inFlight = put;
        CompletionStage<Result<DraftHead>> stage = drafts.put(session, mark, rebound);
        EditorResults.guardWrite(stage).whenComplete((result, error) -> ui.run(() -> {
            put.future.complete(result);
            onPutResult(put, result);
        }));
        return put.future.thenCompose(result -> ui.deliver(() -> {
            if (!live()) return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
            if (result.status() == Status.OK) {
                lastAckedSequence = Math.max(lastAckedSequence, mark.sequence());
                conflict = false;
                return CompletableFuture.completedFuture(success);
            }
            if (result.problem() != null && result.problem().code() == Code.STATE_CONFLICT) {
                conflict = true;
                lastProblem = result.problem();
                changed();
                return CompletableFuture.completedFuture(DraftRebase.CONFLICT);
            }
            // Failed/UNKNOWN draft put keeps local input and dirty state; the save receipt itself is
            // already committed, so return the rebase outcome and surface the draft problem.
            lastProblem = result.problem() != null ? result.problem()
                    : EditorResults.problem(Code.PENDING, "草稿改绑后暂存失败", null);
            changed();
            return CompletableFuture.completedFuture(success);
        }));
    }

    private static boolean sameContentIgnoringBase(Edit first, Edit second) {
        if (first instanceof AssetEdit a && second instanceof AssetEdit b) {
            return a.kind() == b.kind() && a.name().equals(b.name()) && a.content().equals(b.content())
                    && a.inputs().equals(b.inputs()) && Objects.equals(a.preparation(), b.preparation())
                    && Objects.equals(a.sourceNote(), b.sourceNote())
                    && Objects.equals(a.changeNote(), b.changeNote());
        }
        return first.equals(second);
    }

    /** Removes an untouched sequence-0 placeholder created by NewDraftOpener when the tab closes. */
    public CompletionStage<Result<Unit>> discardPlaceholder() {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (sequence != 0 || dirty) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "草稿已有输入，不能按占位稿清理"));
        }
        return ui.deliver(() -> EditorResults.guardWrite(drafts.discard(session, new DraftMark(draftId, 0))))
                .thenCompose(result -> ui.deliver(() -> {
                    if (result.status() == Status.OK) {
                        lastAckedSequence = Math.max(lastAckedSequence, 0);
                        lastProblem = null;
                        changed();
                    }
                    return CompletableFuture.completedFuture(result);
                }));
    }

    /** Installs a restored draft snapshot; it stays dirty relative to the formal version. */
    public void adoptRestored(Draft draft) {
        if (closed || draft == null) return;
        long headSequence = draft.head().sequence();
        sequence = Math.max(sequence, headSequence);
        lastAckedSequence = Math.max(lastAckedSequence, headSequence);
        lastHead = draft.head();
        latestSnapshot = draft.edit();
        dirty = true;
        status = SaveStatus.DIRTY;
        firstPendingAt = -1;
        changed();
    }

    public CompletionStage<Result<Unit>> discard(DraftMark through) {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (through == null || !draftId.equals(through.draft())) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "草稿标记不匹配"));
        }
        cancelTimer();
        var answer = new CompletableFuture<Result<Unit>>();
        EditorResults.guardWrite(drafts.discard(session, through)).whenComplete((result, error) -> ui.run(() -> {
            if (live() && result != null && result.status() == Status.OK) {
                lastAckedSequence = Math.max(lastAckedSequence, through.sequence());
                if (sequence <= through.sequence()) {
                    dirty = false;
                    latestSnapshot = null;
                    status = SaveStatus.CLEAN;
                    firstPendingAt = -1;
                }
                changed();
            }
            answer.complete(result);
        }));
        return answer;
    }

    /**
     * Compares the stored draft with the snapshot expected after a formal save. A same-sequence
     * draft with different content is reported as a conflict and never overwritten.
     */
    public CompletionStage<DraftReconcile> reconcileAfterSave(DraftMark submitted, Receipt receipt, Edit expected) {
        if (closed) return java.util.concurrent.CompletableFuture.completedFuture(DraftReconcile.READ_FAILED);
        return EditorResults.guard(drafts.read(new Query(session, UUID.randomUUID()), submitted.draft()))
                .thenApply(read -> {
                    if (read.status() != Status.OK) return DraftReconcile.READ_FAILED;
                    if (read.value().isEmpty()) return DraftReconcile.NONE;
                    Draft stored = read.value().get();
                    boolean sameContent = expected != null && stored.edit().equals(expected);
                    if (stored.head().sequence() == submitted.sequence()) {
                        return sameContent ? DraftReconcile.MATCH : DraftReconcile.DIFFERENT_CONTENT;
                    }
                    if (stored.head().sequence() > submitted.sequence()) {
                        return sameContent ? DraftReconcile.MATCH : DraftReconcile.NONE;
                    }
                    return DraftReconcile.NONE;
                });
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        cancelTimer();
    }
}

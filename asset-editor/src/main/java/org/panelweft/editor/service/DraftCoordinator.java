package org.panelweft.editor.service;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Code;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Kind;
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
public final class DraftCoordinator implements DraftSink, AutoCloseable {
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
    private Edit lastStoredSnapshot;
    private boolean dirty;
    private SaveStatus status = SaveStatus.CLEAN;
    private Problem lastProblem;
    private boolean conflict;
    private Edit latestSnapshot;
    private boolean savePaused;
    private UiScheduler.ScheduledHandle timer;
    private long firstPendingAt = -1;
    private PutInFlight inFlight;
    private Rebind rebind;
    private boolean closed;

    /** A local edit before and after its controller installed the committed bindings on the UI thread. */
    private record Rebind(long sequence, Edit before, Edit after) { }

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
        latestSnapshot = Objects.requireNonNull(snapshot, "snapshot");
        var mark = new DraftMark(draftId, ++sequence);
        dirty = true;
        status = SaveStatus.DIRTY;
        if (firstPendingAt < 0) firstPendingAt = now();
        scheduleAutosave();
        changed();
        return mark;
    }

    /** Updates transient preparation state without changing the durable contents of the edit. */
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
        if (!live() || !dirty || savePaused || inFlight != null || latestSnapshot == null) return;
        putNow(new DraftMark(draftId, sequence), latestSnapshot);
    }

    /** Flush the approved edit only. A newer keystroke invalidates the close request. */
    public CompletionStage<Result<Unit>> keepCurrent() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!dirty || savePaused || conflict || latestSnapshot == null) {
            return EditorResults.completedFailure(Code.STATE_CONFLICT);
        }
        var mark = new DraftMark(draftId, sequence);
        Edit snapshot = latestSnapshot;
        if (inFlight != null && inFlight.mark.sequence() < sequence) {
            return inFlight.future.thenCompose(previous -> {
                if (previous.status() != Status.OK) {
                    return EditorResults.completed(new Result<>(previous.status(), null, previous.problem()));
                }
                if (mark.sequence() != sequence || snapshot != latestSnapshot) {
                    return EditorResults.completedFailure(Code.STATE_CONFLICT);
                }
                return keepCurrent();
            });
        }
        return putNow(mark, snapshot).thenApply(result -> {
            if (result.status() != Status.OK) return new Result<>(result.status(), null, result.problem());
            if (!live() || !dirty || savePaused || conflict || mark.sequence() != sequence
                    || snapshot != latestSnapshot || lastAckedSequence != sequence
                    || !sameStoredEdit(lastStoredSnapshot, snapshot)) {
                return EditorResults.failed(Code.STATE_CONFLICT);
            }
            return EditorResults.ok(Unit.DONE);
        });
    }

    private static <T> CompletionStage<Result<T>> write(Supplier<CompletionStage<Result<T>>> send) {
        try {
            return EditorResults.guardWrite(send.get());
        } catch (RuntimeException failure) {
            return EditorResults.completedFailure(Code.PENDING);
        }
    }

    /** Explicit flush: sends the current snapshot without waiting for the debounce timer. */
    public CompletionStage<Result<DraftHead>> putNow(DraftMark mark, Edit snapshot) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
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
        write(() -> drafts.put(session, mark, snapshot)).thenAccept(result -> ui.run(() -> {
            if (live() && dirty && result.status() == Status.UNKNOWN) {
                verifyUnknownPut(put, result);
            } else {
                finishPut(put, result);
            }
        }));
        return put.future;
    }

    private void finishPut(PutInFlight put, Result<DraftHead> result) {
        if (result.status() == Status.OK && (!draftId.equals(result.value().id())
                || result.value().sequence() != put.mark.sequence())) {
            result = EditorResults.failed(Code.STATE_CONFLICT, "暂存回执与当前草稿标记不符");
        }
        onPutResult(put, result);
        // A continuation may start another put or a formal save. Deliver only after releasing the slot.
        put.future.complete(result);
    }

    private void onPutResult(PutInFlight put, Result<DraftHead> result) {
        if (inFlight != put) return;
        inFlight = null;
        if (!live() || !dirty) return;
        if (put.mark.sequence() < lastAckedSequence) {
            if (sequence > lastAckedSequence) scheduleAutosave();
            return;
        }
        if (result.status() == Status.OK) {
            DraftHead head = result.value();
            lastAckedSequence = Math.max(lastAckedSequence, head.sequence());
            lastHead = head;
            lastStoredSnapshot = put.snapshot;
            lastProblem = null;
            if (sequence == head.sequence() && sameStoredEdit(put.snapshot, latestSnapshot)) {
                status = SaveStatus.DRAFT_SAVED;
                firstPendingAt = -1;
            } else {
                status = SaveStatus.DIRTY;
                scheduleAutosave();
            }
            changed();
        } else {
            lastProblem = result.problem();
            if (put.mark.sequence() < sequence) {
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

    private void verifyUnknownPut(PutInFlight put, Result<DraftHead> unknown) {
        // Keep the slot through verification. A late read cannot overtake the next put or rebind.
        restore().thenAccept(read -> ui.run(() -> {
            Draft stored = read.status() == Status.OK ? read.value().orElse(null) : null;
            boolean adopted = stored != null && draftId.equals(stored.head().id())
                    && stored.head().sequence() == put.mark.sequence()
                    && sameStoredEdit(stored.edit(), put.snapshot);
            finishPut(put, adopted ? EditorResults.ok(stored.head()) : unknown);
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
        rebind = null;
        savePaused = false;
        if (result.status() == Status.OK) {
            sequence = Math.max(sequence, attempt.submitted().sequence());
            lastAckedSequence = Math.max(lastAckedSequence, attempt.submitted().sequence());
            if (attempt.submitted().sequence() >= sequence) {
                dirty = false;
                latestSnapshot = null;
                lastStoredSnapshot = null;
                lastHead = null;
                lastProblem = null;
                status = SaveStatus.CLEAN;
                firstPendingAt = -1;
            } else {
                dirty = true;
                boolean alreadyStored = lastHead != null && lastHead.sequence() == sequence
                        && sameStoredEdit(lastStoredSnapshot, latestSnapshot)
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
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        try {
            return EditorResults.guard(drafts.read(new Query(session, UUID.randomUUID()), draftId));
        } catch (RuntimeException failure) {
            return EditorResults.completedFailure(Code.PERSISTENCE_ERROR);
        }
    }

    /**
     * Called on the UI thread immediately after installing the committed base and member bindings.
     * Only this synchronous step may replace the local snapshot. Later edits already encode against
     * those bindings. The asynchronous steps must always take their mark and edit together.
     */
    public CompletionStage<DraftRebase> rebindAfterSave(DraftMark submitted, Edit rebound) {
        if (!live()) return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
        if (!draftId.equals(submitted.draft())) return CompletableFuture.completedFuture(DraftRebase.CONFLICT);
        if (sequence <= submitted.sequence()) return CompletableFuture.completedFuture(DraftRebase.NONE);

        // UNKNOWN permits autosaving until the original receipt arrives. Suspend again and wait
        // for its last put (including a possible read-back) before inspecting the durable snapshot.
        savePaused = true;
        cancelTimer();
        Edit before = rebind != null && rebind.sequence() == sequence ? rebind.before() : latestSnapshot;
        var request = new Rebind(sequence, before, Objects.requireNonNull(rebound));
        rebind = request;
        latestSnapshot = rebound;
        status = SaveStatus.DIRTY;
        CompletionStage<?> prior = inFlight == null ? CompletableFuture.completedFuture(null) : inFlight.future;
        return prior.thenCompose(ignored -> ui.deliver(() -> {
            if (!active(request)) return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
            return restore().thenCompose(read -> ui.deliver(() -> reconcileRebind(request, read)));
        }));
    }

    private boolean active(Rebind request) {
        return live() && request == rebind && dirty && latestSnapshot != null
                && (sequence > request.sequence() || sequence == request.sequence() && latestSnapshot == request.after());
    }

    private CompletionStage<DraftRebase> reconcileRebind(Rebind request, Result<Optional<Draft>> read) {
        if (!active(request)) return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
        if (read.status() != Status.OK) return rebindFailed(read.problem());
        Draft stored = read.value().orElse(null);
        if (stored == null) return persistRebound(request);

        long storedSeq = stored.head().sequence();
        // Compare with the generation at dispatch, never a sequence reached while read() was pending.
        if (!draftId.equals(stored.head().id()) || storedSeq > request.sequence()) {
            return rebindConflict("草稿标记不匹配或序号已被更高输入占用");
        }
        if (storedSeq == request.sequence() && sameStoredEdit(stored.edit(), request.after())) {
            if (sequence > storedSeq) return persistRebound(request);
            lastHead = stored.head();
            lastStoredSnapshot = stored.edit();
            lastAckedSequence = storedSeq;
            status = SaveStatus.DRAFT_SAVED;
            conflict = false;
            lastProblem = null;
            changed();
            return CompletableFuture.completedFuture(DraftRebase.REUSED);
        }
        // Core's DraftHandoff auto-rebases an in-flight newer draft at the same mark, keeping
        // the saved base but writing linkRevision 0. Recognize that exact content/base and
        // restage it under a fresh sequence with the controller's current link revision.
        if (storedSeq == request.sequence() && sameRebasedContent(stored.edit(), request.after())) {
            lastHead = stored.head();
            lastStoredSnapshot = stored.edit();
            lastAckedSequence = Math.max(lastAckedSequence, storedSeq);
            return stageAfterStored(request, storedSeq);
        }

        boolean known = (storedSeq == request.sequence() && sameStoredEdit(stored.edit(), request.before()))
                || (stored.head().equals(lastHead) && sameStoredEdit(stored.edit(), lastStoredSnapshot));
        if (!known) return rebindConflict("无法确认旧草稿的次序或内容，已保留本地输入");

        // Only the transition from an unbound text draft to its first asset changes editor
        // identity. For existing assets, put atomically replaces the old draft. In particular
        // a FRAME draft may be the only resource hold authorizing the next put.
        if (request.after() instanceof AssetEdit asset && asset.kind() != Kind.FRAME
                && stored.head().base() == null && asset.base() != null) {
            return replaceStaleStored(request, storedSeq);
        }
        return stageAfterStored(request, storedSeq);
    }

    private CompletionStage<DraftRebase> replaceStaleStored(Rebind request, long storedSeq) {
        // Unlike an explicit user discard, retirement must never clear the in-memory edit.
        var through = new DraftMark(draftId, storedSeq);
        return write(() -> drafts.discard(session, through)).thenCompose(result -> ui.deliver(() -> {
            if (!active(request)) return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
            if (result.status() != Status.OK) {
                // An uncertain discard might already have retired this mark.
                if (result.status() == Status.UNKNOWN && sequence == storedSeq) sequence++;
                return rebindFailed(result.problem());
            }
            lastHead = null;
            lastStoredSnapshot = null;
            return stageAfterStored(request, storedSeq);
        }));
    }

    private CompletionStage<DraftRebase> stageAfterStored(Rebind request, long storedSeq) {
        // Only a change of basis at an already occupied mark needs a fresh sequence. If the user
        // typed during read/discard, their newer mark is already valid and must not be incremented.
        if (sequence == storedSeq) sequence++;
        return persistRebound(request);
    }

    private CompletionStage<DraftRebase> persistRebound(Rebind request) {
        if (!active(request)) return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
        var mark = new DraftMark(draftId, sequence);
        Edit snapshot = latestSnapshot;
        return putNow(mark, snapshot).thenCompose(result -> ui.deliver(() -> {
            if (!active(request)) return CompletableFuture.completedFuture(DraftRebase.READ_FAILED);
            // A definitive storage failure of a superseded put must not strand queued input.
            // Never loop on the same mark or skip verification of an uncertain/conflicting put.
            if (sequence > mark.sequence() && result.status() == Status.FAILED
                    && result.problem().code() == Code.PERSISTENCE_ERROR) return persistRebound(request);
            if (result.status() != Status.OK) return rebindFailed(result.problem());
            if (sequence > mark.sequence()) return persistRebound(request);
            if (latestSnapshot != snapshot) return rebindConflict("暂存期间草稿内容已变化");
            conflict = false;
            lastProblem = null;
            return CompletableFuture.completedFuture(DraftRebase.REBASED);
        }));
    }

    private CompletionStage<DraftRebase> rebindConflict(String message) {
        return rebindFailed(EditorResults.problem(Code.STATE_CONFLICT, message, null));
    }

    private CompletionStage<DraftRebase> rebindFailed(Problem problem) {
        lastProblem = problem;
        conflict = problem != null && problem.code() == Code.STATE_CONFLICT;
        status = SaveStatus.DIRTY;
        changed();
        return CompletableFuture.completedFuture(conflict ? DraftRebase.CONFLICT : DraftRebase.READ_FAILED);
    }

    /** DraftService never persists a hand-edit preparation token (contract §4.3). */
    private static boolean sameStoredEdit(Edit first, Edit second) {
        if (Objects.equals(first, second)) return true;
        if (first instanceof AssetEdit a && second instanceof AssetEdit b && a.kind() == Kind.FRAME) {
            return a.kind() == b.kind() && Objects.equals(a.base(), b.base())
                    && Objects.equals(a.baseLinkRevision(), b.baseLinkRevision())
                    && a.name().equals(b.name()) && a.content().equals(b.content()) && a.inputs().equals(b.inputs())
                    && Objects.equals(a.sourceNote(), b.sourceNote()) && Objects.equals(a.changeNote(), b.changeNote());
        }
        return false;
    }

    /** Same stored content/base as the rebound edit, differing only in the link revision snapshot. */
    private static boolean sameRebasedContent(Edit stored, Edit rebound) {
        if (!(stored instanceof AssetEdit a) || !(rebound instanceof AssetEdit b)) return false;
        return a.kind() == b.kind() && Objects.equals(a.base(), b.base())
                && Objects.equals(a.name(), b.name()) && Objects.equals(a.content(), b.content())
                && Objects.equals(a.inputs(), b.inputs())
                && Objects.equals(a.sourceNote(), b.sourceNote())
                && Objects.equals(a.changeNote(), b.changeNote());
    }

    /** Removes an untouched sequence-0 placeholder created by NewDraftOpener when the tab closes. */
    public CompletionStage<Result<Unit>> discardPlaceholder() {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (sequence != 0 || dirty) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "草稿已有输入，不能按占位稿清理"));
        }
        return ui.deliver(() -> write(() -> drafts.discard(session, new DraftMark(draftId, 0))))
                .thenCompose(result -> ui.deliver(() -> {
                    if (result.status() == Status.OK) {
                        lastAckedSequence = Math.max(lastAckedSequence, 0);
                        lastProblem = null;
                        changed();
                    }
                    return CompletableFuture.completedFuture(result);
                }));
    }

    /** Reserve a sibling draft's occupied mark without adopting, writing or discarding its content. */
    void reserveSequence(long occupied) {
        if (dirty || closed || inFlight != null) throw new IllegalStateException("草稿通道已开始编辑");
        sequence = Math.max(sequence, occupied);
    }

    /** Installs a restored draft snapshot; it stays dirty relative to the formal version. */
    public void adoptRestored(Draft draft) {
        if (closed || draft == null) return;
        long headSequence = draft.head().sequence();
        sequence = Math.max(sequence, headSequence);
        lastAckedSequence = Math.max(lastAckedSequence, headSequence);
        lastHead = draft.head();
        lastStoredSnapshot = draft.edit();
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
        write(() -> drafts.discard(session, through)).whenComplete((result, error) -> ui.run(() -> {
            if (live() && result != null && result.status() == Status.OK) {
                lastAckedSequence = Math.max(lastAckedSequence, through.sequence());
                if (lastHead != null && lastHead.sequence() <= through.sequence()) {
                    lastHead = null;
                    lastStoredSnapshot = null;
                }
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

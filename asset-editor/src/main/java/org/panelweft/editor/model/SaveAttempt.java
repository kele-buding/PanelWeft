package org.panelweft.editor.model;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.Action;
import org.panelweft.api.Edit;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.Problem;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Write;
import org.panelweft.api.DraftMark;

/**
 * One frozen formal-save confirmation. The same instance is reused by repeated clicks
 * of the same confirmation; a lookup result is applied through the same terminal path.
 */
public final class SaveAttempt {
    private final OperationId opId;
    private final Action action;
    private final DraftMark submitted;
    private final Write write;
    private final Edit snapshot;
    private final long snapshotSeq;
    private final PendingCheck origin;
    private final CompletableFuture<Result<Receipt>> future = new CompletableFuture<>();
    private SavePhase phase = SavePhase.SUBMITTING;
    private Receipt receipt;
    private Problem problem;
    private boolean terminalApplied;
    private boolean applying;
    private Result<org.panelweft.api.Lookup> lastLookup;

    public SaveAttempt(OperationId opId, Action action, DraftMark submitted, Write write,
                       Edit snapshot, long snapshotSeq, PendingCheck origin) {
        this.opId = Objects.requireNonNull(opId, "opId");
        this.action = Objects.requireNonNull(action, "action");
        this.submitted = Objects.requireNonNull(submitted, "submitted");
        this.write = Objects.requireNonNull(write, "write");
        this.snapshot = snapshot;
        this.snapshotSeq = snapshotSeq;
        this.origin = origin;
    }

    public OperationId opId() { return opId; }
    public Action action() { return action; }
    public DraftMark submitted() { return submitted; }
    public Write write() { return write; }
    public Edit snapshot() { return snapshot; }
    public long snapshotSeq() { return snapshotSeq; }
    public PendingCheck origin() { return origin; }
    public OpKey key() { return new OpKey(write.session().project(), action, opId); }
    public SavePhase phase() { return phase; }
    public Receipt receipt() { return receipt; }
    public Problem problem() { return problem; }
    public boolean terminalApplied() { return terminalApplied; }
    public boolean applying() { return applying; }
    public boolean beginApply() {
        if (applying || terminalApplied) return false;
        applying = true;
        return true;
    }
    public void endApply() { applying = false; }
    public Result<org.panelweft.api.Lookup> lastLookup() { return lastLookup; }
    public void lastLookup(Result<org.panelweft.api.Lookup> lookup) { this.lastLookup = lookup; }
    public CompletionStage<Result<Receipt>> future() { return future; }
    public CompletableFuture<Result<Receipt>> completer() { return future; }

    public void phase(SavePhase phase) { this.phase = Objects.requireNonNull(phase); }
    public void receipt(Receipt receipt) { this.receipt = receipt; }
    public void problem(Problem problem) { this.problem = problem; }
    public void markTerminal() { this.terminalApplied = true; }
}

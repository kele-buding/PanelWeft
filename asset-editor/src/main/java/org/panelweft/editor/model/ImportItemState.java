package org.panelweft.editor.model;

import java.util.Objects;
import java.util.UUID;
import org.panelweft.api.OpKey;
import org.panelweft.api.PreparedImage;
import org.panelweft.api.Problem;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;

/** Mutable row state for one image import; only the owning controller updates it on the UI thread. */
public final class ImportItemState {
    private final UUID rowKey = UUID.randomUUID();
    private final ImportItemInput input;
    private ImportPhase phase = ImportPhase.WAITING;
    private PreparedImage prepared;
    private boolean formatConfirmed;
    private boolean preparationReleased;
    private OpKey currentKey;
    private Receipt receipt;
    private Ref savedRef;
    private Problem problem;
    private boolean abandoned;
    // Delivery and cleanup outlive a row's business result. Neither failure changes that result.
    private Result<Receipt> pendingDelivery;
    private boolean acknowledging;
    private boolean releasing;
    private Problem releaseProblem;

    public ImportItemState(ImportItemInput input) {
        this.input = Objects.requireNonNull(input, "input");
    }

    public UUID rowKey() { return rowKey; }
    public ImportItemInput input() { return input; }
    public ImportPhase phase() { return phase; }
    public void phase(ImportPhase phase) { this.phase = Objects.requireNonNull(phase, "phase"); }
    public PreparedImage prepared() { return prepared; }
    public void prepared(PreparedImage prepared) { this.prepared = prepared; }
    public boolean formatConfirmed() { return formatConfirmed; }
    public void formatConfirmed(boolean formatConfirmed) { this.formatConfirmed = formatConfirmed; }
    public boolean preparationReleased() { return preparationReleased; }
    public void preparationReleased(boolean preparationReleased) { this.preparationReleased = preparationReleased; }
    public OpKey currentKey() { return currentKey; }
    public void currentKey(OpKey currentKey) { this.currentKey = currentKey; }
    public Receipt receipt() { return receipt; }
    public void receipt(Receipt receipt) { this.receipt = receipt; }
    public Ref savedRef() { return savedRef; }
    public void savedRef(Ref savedRef) { this.savedRef = savedRef; }
    public Problem problem() { return problem; }
    public void problem(Problem problem) { this.problem = problem; }
    public boolean abandoned() { return abandoned; }
    public void abandoned(boolean abandoned) { this.abandoned = abandoned; }
    public Result<Receipt> pendingDelivery() { return pendingDelivery; }
    public void pendingDelivery(Result<Receipt> result) { pendingDelivery = result; }
    public boolean acknowledging() { return acknowledging; }
    public void acknowledging(boolean value) { acknowledging = value; }
    public boolean releasing() { return releasing; }
    public void releasing(boolean value) { releasing = value; }
    public Problem releaseProblem() { return releaseProblem; }
    public void releaseProblem(Problem problem) { releaseProblem = problem; }
    public boolean pendingCleanup() { return releasing || releaseProblem != null; }
    public boolean awaitingDecision() {
        return phase == ImportPhase.WAITING_FORMAT || phase == ImportPhase.NEEDS_CONFIRM;
    }
    public boolean editable() {
        return !pendingCleanup() && pendingDelivery == null && (phase == ImportPhase.WAITING || awaitingDecision());
    }

    // Editable before submission or after a CHECK; a submitted/unknown op must not be renamed.
    private String name = null;
    private String sourceNote = null;
    private String changeNote = null;

    public String name() { return name == null ? input.name() : name; }
    public void name(String name) { this.name = name == null ? "" : name; }
    public String sourceNote() { return sourceNote == null ? input.sourceNote() : sourceNote; }
    public void sourceNote(String sourceNote) { this.sourceNote = sourceNote; }
    public String changeNote() { return changeNote == null ? input.changeNote() : changeNote; }
    public void changeNote(String changeNote) { this.changeNote = changeNote; }
}

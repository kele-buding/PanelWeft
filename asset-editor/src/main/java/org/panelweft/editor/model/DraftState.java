package org.panelweft.editor.model;

import java.util.Objects;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.Problem;

/** Immutable snapshot of one draft channel for listeners/UI. */
public record DraftState(DraftId id, long sequence, long lastAckedSequence, DraftHead lastHead,
                         boolean dirty, SaveStatus status, Problem lastProblem, boolean conflict) {
    public DraftState {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(status, "status");
    }
}

package org.panelweft.editor.model;

import java.util.Objects;
import org.panelweft.api.Problem;

/** A CHECK result waiting for the user's explicit confirm/rebase/cancel decision. */
public record PendingCheck(Problem problem, SaveAttempt attempt) {
    public PendingCheck {
        Objects.requireNonNull(problem, "problem");
        Objects.requireNonNull(attempt, "attempt");
    }
}

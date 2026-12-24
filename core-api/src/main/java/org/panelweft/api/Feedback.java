package org.panelweft.api;

import java.util.Objects;
import java.util.UUID;

public record Feedback(UUID plan, UUID step, long expectedRevision, Fact fact,
                       TaskId task, Integer attempt, OpKey saved, String message) {
    public Feedback {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(step, "step");
        Objects.requireNonNull(fact, "fact");
        if (expectedRevision < 0) {
            throw new IllegalArgumentException("invalid expectedRevision");
        }
        if (attempt != null && attempt <= 0) {
            throw new IllegalArgumentException("invalid attempt");
        }
        if ((task == null) != (attempt == null)) {
            throw new IllegalArgumentException("task and attempt must be paired");
        }
        if ((fact == Fact.SAVED) != (saved != null)) {
            throw new IllegalArgumentException("SAVED requires the operation key");
        }
    }
}

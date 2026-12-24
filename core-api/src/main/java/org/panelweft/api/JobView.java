package org.panelweft.api;

import java.util.Objects;
import java.util.UUID;

public record JobView(UUID job, Session session, String label, JobState state, Progress progress,
                      boolean cancellable, String message) {
    public JobView {
        Objects.requireNonNull(job, "job");
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(progress, "progress");
        if (label.isBlank()) {
            throw new IllegalArgumentException("label cannot be blank");
        }
    }

    @Override
    public String toString() {
        return "JobView[redacted]";
    }
}

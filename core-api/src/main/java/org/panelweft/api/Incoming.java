package org.panelweft.api;

import java.util.Objects;

public record Incoming(TaskId task, int attempt, int ordinal, CandidateId candidate,
                       ResourceId image, PreparationId preparation) implements CandidateCommand {
    public Incoming {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(image, "image");
        Objects.requireNonNull(preparation, "preparation");
        if (attempt <= 0) {
            throw new IllegalArgumentException("invalid attempt");
        }
        if (ordinal <= 0) {
            throw new IllegalArgumentException("invalid ordinal");
        }
    }
}

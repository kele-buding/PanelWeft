package org.panelweft.api;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record GenerationSource(TaskId task, int attempt, CandidateId candidate,
                               Endpoint endpoint, Ref shot, List<Link> inputs,
                               Ref originalFrame, String prompt, Parameters sent,
                               Instant confirmedAt) {
    public GenerationSource {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(shot, "shot");
        inputs = List.copyOf(inputs);
        Objects.requireNonNull(prompt, "prompt");
        Objects.requireNonNull(sent, "sent");
        Objects.requireNonNull(confirmedAt, "confirmedAt");
        if (attempt <= 0) {
            throw new IllegalArgumentException("invalid attempt");
        }
        if (prompt.isBlank()) {
            throw new IllegalArgumentException("prompt cannot be blank");
        }
    }

    @Override
    public String toString() {
        return "GenerationSource[redacted]";
    }
}

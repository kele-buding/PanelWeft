package org.panelweft.api;

import java.util.Objects;

public record Step(StepSpec spec, StepState state, Ref result, TaskId task,
                   Integer attempt, String message) {
    public Step {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(state, "state");
        if (attempt != null && attempt <= 0) {
            throw new IllegalArgumentException("invalid attempt");
        }
        if ((task == null) != (attempt == null)) {
            throw new IllegalArgumentException("task and attempt must be paired");
        }
        if (state == StepState.DONE && result == null) {
            throw new IllegalArgumentException("completed step needs a version");
        }
    }
}

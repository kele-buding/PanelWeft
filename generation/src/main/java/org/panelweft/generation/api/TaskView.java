package org.panelweft.generation.api;

import java.util.Objects;
import org.panelweft.api.Mode;
import org.panelweft.api.Ref;
import org.panelweft.api.Support;
import org.panelweft.api.TaskId;

public record TaskView(TaskId task, Ref shot, Mode mode, int attempt, TaskState state,
                       Integer requested, int available, Integer percent,
                       Support canQuery, Support canCancel, String message) {
    public TaskView {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(shot, "shot");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(canQuery, "canQuery");
        Objects.requireNonNull(canCancel, "canCancel");
        if (attempt <= 0) {
            throw new IllegalArgumentException("invalid attempt");
        }
        if (requested != null && requested <= 0) {
            throw new IllegalArgumentException("invalid requested");
        }
        if (available < 0) {
            throw new IllegalArgumentException("invalid available");
        }
        if (percent != null && percent < 0) {
            throw new IllegalArgumentException("invalid percent");
        }
        if (percent != null && percent > 100) {
            throw new IllegalArgumentException("invalid percentage");
        }
    }

    @Override
    public String toString() {
        return "TaskView[redacted]";
    }
}

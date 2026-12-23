package org.panelweft.api;

import java.util.Objects;

public record OpKey(ProjectId project, Action action, OperationId id) {
    public OpKey {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(id, "id");
    }
}

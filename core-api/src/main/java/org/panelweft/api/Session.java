package org.panelweft.api;

import java.util.Objects;

public record Session(ProjectId project, SessionId id) {
    public Session {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(id, "id");
    }
}

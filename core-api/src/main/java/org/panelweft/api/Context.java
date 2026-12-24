package org.panelweft.api;

import java.util.Objects;

public record Context(Session session, ProjectInfo project) {
    public Context {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(project, "project");
        if (!session.project().equals(project.id())) {
            throw new IllegalArgumentException("project mismatch");
        }
    }
}

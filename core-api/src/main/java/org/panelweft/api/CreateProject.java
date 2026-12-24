package org.panelweft.api;

import java.nio.file.Path;
import java.util.Objects;

public record CreateProject(ProjectId id, OperationId operation, Path directory,
                            String name, String description) {
    public CreateProject {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(name, "name");
        name = name.strip();
        if (name.isBlank()) {
            throw new IllegalArgumentException("name cannot be blank");
        }
    }

    @Override
    public String toString() {
        return "CreateProject[redacted]";
    }
}

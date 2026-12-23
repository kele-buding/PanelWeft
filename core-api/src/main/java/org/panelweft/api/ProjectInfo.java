package org.panelweft.api;

import java.nio.file.Path;
import java.util.Objects;

public record ProjectInfo(ProjectId id, String name, String description, Path directory,
                          boolean readable, boolean writable) {
    public ProjectInfo {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        name = name.strip();
        Objects.requireNonNull(directory, "directory");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name cannot be blank");
        }
    }

    @Override
    public String toString() {
        return "ProjectInfo[redacted]";
    }
}

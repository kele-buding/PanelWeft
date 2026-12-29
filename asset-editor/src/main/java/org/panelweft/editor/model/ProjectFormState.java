package org.panelweft.editor.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Plain form model for the project page. The JavaFX controls write into this state; the
 * controller submission clears the form only when the current values still equal the
 * submitted snapshot, so text typed while a creation is in flight is never lost.
 */
public final class ProjectFormState {
    private String name = "";
    private String description = "";
    private Path directory;
    private boolean autoOpen;

    public String name() { return name; }
    public void name(String name) { this.name = name == null ? "" : name; }
    public String description() { return description; }
    public void description(String description) { this.description = description == null ? "" : description; }
    public Path directory() { return directory; }
    public void directory(Path directory) { this.directory = directory; }
    public boolean autoOpen() { return autoOpen; }
    public void autoOpen(boolean autoOpen) { this.autoOpen = autoOpen; }

    public ProjectForm snapshot() {
        return new ProjectForm(name, description, directory, autoOpen);
    }

    public boolean sameAs(ProjectForm other) {
        return other != null && Objects.equals(name, other.name())
                && Objects.equals(description, other.description())
                && Objects.equals(directory, other.directory())
                && autoOpen == other.autoOpen();
    }

    public void clear() {
        name = "";
        description = "";
        directory = null;
        autoOpen = false;
    }

    public boolean isDirty() {
        return !name.isBlank() || !description.isBlank() || directory != null || autoOpen;
    }
}

package org.panelweft.editor.model;

import java.nio.file.Path;
import java.util.Objects;

/** Immutable selection row chosen before a batch starts. */
public record ImportItemInput(Path sourceFile, String name, String sourceNote, String changeNote) {
    public ImportItemInput {
        Objects.requireNonNull(sourceFile, "sourceFile");
        name = name == null ? "" : name;
    }

    public static ImportItemInput of(Path file, String name) {
        return new ImportItemInput(file, name, null, null);
    }
}

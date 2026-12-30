package org.panelweft.generation.task;

import java.util.Objects;

import org.panelweft.api.Ref;
import org.panelweft.api.Use;

/** One traced fragment of the generated prompt: exact asset version, role and text. */
public record PromptSegment(Ref source, Use use, String title, long versionNumber,
                            String position, String text) {
    public PromptSegment {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(use, "use");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(position, "position");
        Objects.requireNonNull(text, "text");
        if (versionNumber <= 0) {
            throw new IllegalArgumentException("invalid version number");
        }
        if (title.isBlank() || position.isBlank()) {
            throw new IllegalArgumentException("empty segment identity");
        }
    }
}

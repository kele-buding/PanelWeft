package org.panelweft.api;

import java.util.Objects;

public record ChapterEntry(Ref chapter, String title) {
    public ChapterEntry {
        Objects.requireNonNull(chapter, "chapter");
        Objects.requireNonNull(title, "title");
        if (title.isBlank()) {
            throw new IllegalArgumentException("title cannot be blank");
        }
    }
}

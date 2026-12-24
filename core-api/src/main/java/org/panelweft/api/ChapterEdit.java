package org.panelweft.api;

import java.util.Objects;

public record ChapterEdit(DraftId local, Ref base, String title, String body, Span original) {
    public ChapterEdit {
        Objects.requireNonNull(local, "local");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(body, "body");
    }

    @Override
    public String toString() {
        return "ChapterEdit[redacted]";
    }
}

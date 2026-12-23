package org.panelweft.api;

import java.util.List;
import java.util.Objects;

public record NovelContent(String source, List<ChapterEntry> chapters) implements Content {
    public NovelContent {
        Objects.requireNonNull(source, "source");
        chapters = List.copyOf(chapters);
    }

    @Override
    public String toString() {
        return "NovelContent[redacted]";
    }
}

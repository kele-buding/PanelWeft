package org.panelweft.api;

import java.util.List;
import java.util.Objects;
import java.util.Set;

public record NovelEdit(Ref base, String name, String source, List<ChapterEdit> chapters,
                        Set<AssetId> removed, String sourceNote, String changeNote) implements Edit {
    public NovelEdit {
        Objects.requireNonNull(name, "name");
        chapters = List.copyOf(chapters);
        removed = Set.copyOf(removed);
        if ((base == null) == (source == null)) {
            throw new IllegalArgumentException("provide either base or imported source");
        }
    }

    @Override
    public String toString() {
        return "NovelEdit[redacted]";
    }
}

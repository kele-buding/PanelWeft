package org.panelweft.api;

import java.util.Objects;

public record Link(Ref input, Use use, String position, String note,
                   Ref sourceNovel, Integer chapterIndex) {
    public Link {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(use, "use");
        Objects.requireNonNull(position, "position");
        if (chapterIndex != null && chapterIndex < 0) {
            throw new IllegalArgumentException("invalid chapterIndex");
        }
        if ((sourceNovel == null) != (chapterIndex == null)) {
            throw new IllegalArgumentException("novel and chapter index must be paired");
        }
    }
}

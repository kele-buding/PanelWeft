package org.panelweft.api;

import java.util.Objects;

public record DraftMark(DraftId draft, long sequence) {
    public DraftMark {
        Objects.requireNonNull(draft, "draft");
        if (sequence < 0) {
            throw new IllegalArgumentException("invalid sequence");
        }
    }
}

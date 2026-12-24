package org.panelweft.api;

import java.time.Instant;
import java.util.Objects;

public record DraftHead(DraftId id, long sequence, Kind kind, Ref base, Instant savedAt) {
    public DraftHead {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(savedAt, "savedAt");
        if (sequence < 0) {
            throw new IllegalArgumentException("invalid sequence");
        }
    }
}

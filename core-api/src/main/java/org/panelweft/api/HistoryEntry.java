package org.panelweft.api;

import java.time.Instant;
import java.util.Objects;

public record HistoryEntry(Instant time, Action action, Ref before, Long beforeNumber,
                           Ref after, long afterNumber, String sourceNote, String changeNote) {
    public HistoryEntry {
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(after, "after");
        if (beforeNumber != null && beforeNumber <= 0) {
            throw new IllegalArgumentException("invalid beforeNumber");
        }
        if (afterNumber <= 0) {
            throw new IllegalArgumentException("invalid afterNumber");
        }
        if ((before == null) != (beforeNumber == null)) {
            throw new IllegalArgumentException("before and beforeNumber must be paired");
        }
    }
}

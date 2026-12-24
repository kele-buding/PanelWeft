package org.panelweft.api;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record Correction(Instant time, String reason, List<Link> before, List<Link> after) {
    public Correction {
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(reason, "reason");
        before = List.copyOf(before);
        after = List.copyOf(after);
        if (reason.isBlank()) {
            throw new IllegalArgumentException("reason cannot be blank");
        }
    }
}

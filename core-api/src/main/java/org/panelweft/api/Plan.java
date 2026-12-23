package org.panelweft.api;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record Plan(UUID id, long revision, List<Step> ordered) {
    public Plan {
        Objects.requireNonNull(id, "id");
        ordered = List.copyOf(ordered);
        if (revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
    }
}

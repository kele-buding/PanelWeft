package org.panelweft.api;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record Receipt(OpKey key, Instant recorded, List<Binding> versions,
                      Long structureRevision, List<UUID> objects, int affected,
                      boolean changed, UUID diagnostic) {
    public Receipt {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(recorded, "recorded");
        versions = List.copyOf(versions);
        objects = List.copyOf(objects);
        Objects.requireNonNull(diagnostic, "diagnostic");
        if (structureRevision != null && structureRevision < 0) {
            throw new IllegalArgumentException("invalid structureRevision");
        }
        if (affected < 0) {
            throw new IllegalArgumentException("invalid affected");
        }
    }
}

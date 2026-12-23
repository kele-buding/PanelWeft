package org.panelweft.api;

import java.util.Objects;
import java.util.UUID;

public record ImportImage(UUID batch, Kind kind, ResourceId ready, PreparationId preparation,
                          String name, String sourceNote, String changeNote, boolean formatSeen) {
    public ImportImage {
        Objects.requireNonNull(batch, "batch");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(ready, "ready");
        Objects.requireNonNull(preparation, "preparation");
        Objects.requireNonNull(name, "name");
        name = name.strip();
        if (name.isBlank()) {
            throw new IllegalArgumentException("name cannot be blank");
        }
        if (kind != Kind.IMAGE && kind != Kind.FRAME) {
            throw new IllegalArgumentException("invalid image kind");
        }
    }
}

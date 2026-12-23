package org.panelweft.api;

import java.util.Objects;
import java.util.UUID;

public record VersionId(UUID value) {
    public VersionId {
        Objects.requireNonNull(value, "value");
    }
}

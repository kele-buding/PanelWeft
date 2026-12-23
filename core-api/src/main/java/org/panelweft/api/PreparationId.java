package org.panelweft.api;

import java.util.Objects;
import java.util.UUID;

public record PreparationId(UUID value) {
    public PreparationId {
        Objects.requireNonNull(value, "value");
    }
}

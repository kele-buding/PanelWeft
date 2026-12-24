package org.panelweft.api;

import java.util.Objects;
import java.util.UUID;

public record DraftId(UUID value) {
    public DraftId {
        Objects.requireNonNull(value, "value");
    }
}

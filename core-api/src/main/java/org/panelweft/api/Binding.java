package org.panelweft.api;

import java.util.Objects;

public record Binding(DraftId local, Ref saved, long versionNumber) {
    public Binding {
        Objects.requireNonNull(saved, "saved");
        if (versionNumber <= 0) {
            throw new IllegalArgumentException("invalid versionNumber");
        }
    }
}

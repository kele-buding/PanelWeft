package org.panelweft.api;

import java.util.Objects;

public record SlotChange(Position position, Ref original, Ref replacement) {
    public SlotChange {
        Objects.requireNonNull(position, "position");
        Objects.requireNonNull(original, "original");
        Objects.requireNonNull(replacement, "replacement");
    }
}

package org.panelweft.api;

import java.util.Objects;

public record Slot(Position position, Ref frame) {
    public Slot {
        Objects.requireNonNull(position, "position");
    }
}

package org.panelweft.api;

import java.util.List;
import java.util.Objects;

public record PageLayout(Layout layout, List<Slot> slots) implements Content {
    public PageLayout {
        Objects.requireNonNull(layout, "layout");
        slots = List.copyOf(slots);
    }
}

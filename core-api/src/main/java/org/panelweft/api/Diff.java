package org.panelweft.api;

import java.util.List;
import java.util.Objects;

public record Diff(Detail left, Detail right, List<Link> removed, List<Link> added) {
    public Diff {
        Objects.requireNonNull(left, "left");
        Objects.requireNonNull(right, "right");
        removed = List.copyOf(removed);
        added = List.copyOf(added);
    }
}

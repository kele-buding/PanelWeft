package org.panelweft.api;

import java.util.List;
import java.util.Objects;

public record Swap(Ref page, long linkRevision, List<SlotChange> selected,
                   List<Decision> otherDecisions, String sourceNote, String changeNote) implements Edit {
    public Swap {
        Objects.requireNonNull(page, "page");
        selected = List.copyOf(selected);
        otherDecisions = List.copyOf(otherDecisions);
        if (linkRevision < 0) {
            throw new IllegalArgumentException("invalid linkRevision");
        }
    }
}

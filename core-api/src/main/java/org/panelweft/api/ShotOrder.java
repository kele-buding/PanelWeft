package org.panelweft.api;

import java.util.List;

public record ShotOrder(long revision, List<ShotMember> members, List<Removal> removed,
                        Ref filterScript) implements Edit {
    public ShotOrder {
        members = List.copyOf(members);
        removed = List.copyOf(removed);
        if (revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
        if (filterScript != null && !removed.isEmpty()) {
            throw new IllegalArgumentException("filtered reorder cannot remove shots");
        }
    }
}

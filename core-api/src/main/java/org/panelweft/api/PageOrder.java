package org.panelweft.api;

import java.util.List;

public record PageOrder(long revision, List<AssetId> members) implements Edit {
    public PageOrder {
        members = List.copyOf(members);
        if (revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
    }
}

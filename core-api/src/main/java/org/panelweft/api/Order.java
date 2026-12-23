package org.panelweft.api;

import java.util.List;
import java.util.Objects;

public record Order(OrderKind kind, long revision, List<AssetId> members) {
    public Order {
        Objects.requireNonNull(kind, "kind");
        members = List.copyOf(members);
        if (revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
    }
}

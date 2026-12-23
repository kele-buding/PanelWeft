package org.panelweft.api;

import java.util.List;
import java.util.Objects;

public record Usage(AssetId asset, long revision, List<Edge> users) {
    public Usage {
        Objects.requireNonNull(asset, "asset");
        users = List.copyOf(users);
        if (revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
    }
}

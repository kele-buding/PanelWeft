package org.panelweft.api;

import java.util.Objects;

public record Removal(AssetId asset, long usageRevision) {
    public Removal {
        Objects.requireNonNull(asset, "asset");
        if (usageRevision < 0) {
            throw new IllegalArgumentException("invalid usageRevision");
        }
    }
}

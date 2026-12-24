package org.panelweft.api;

import java.util.Objects;

public record Ref(AssetId asset, VersionId version) {
    public Ref {
        Objects.requireNonNull(asset, "asset");
        Objects.requireNonNull(version, "version");
    }
}

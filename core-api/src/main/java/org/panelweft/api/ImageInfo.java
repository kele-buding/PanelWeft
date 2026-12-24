package org.panelweft.api;

import java.util.Objects;

public record ImageInfo(ResourceId id, Media format, int width, int height,
                        Access access) {
    public ImageInfo {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(access, "access");
        if (width <= 0) {
            throw new IllegalArgumentException("invalid width");
        }
        if (height <= 0) {
            throw new IllegalArgumentException("invalid height");
        }
    }
}

package org.panelweft.api;

import java.util.Objects;
import java.util.UUID;

public record ReadImage(ResourceId id, ReadUse use, Integer width, Integer height,
                        UUID exportLease) {
    public ReadImage {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(use, "use");
        if (width != null && width <= 0) {
            throw new IllegalArgumentException("invalid width");
        }
        if (height != null && height <= 0) {
            throw new IllegalArgumentException("invalid height");
        }
        if (use == ReadUse.THUMBNAIL ? width == null || height == null : width != null || height != null) {
            throw new IllegalArgumentException("dimensions belong to thumbnails");
        }
        if ((use == ReadUse.EXPORT) != (exportLease != null)) {
            throw new IllegalArgumentException("invalid export lease");
        }
    }
}

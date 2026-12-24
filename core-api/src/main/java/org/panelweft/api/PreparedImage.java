package org.panelweft.api;

import java.util.Objects;

public record PreparedImage(PreparationId preparation, ImageInfo image, boolean extensionMismatch) {
    public PreparedImage {
        Objects.requireNonNull(preparation, "preparation");
        Objects.requireNonNull(image, "image");
    }
}

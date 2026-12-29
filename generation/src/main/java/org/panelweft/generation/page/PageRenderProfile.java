package org.panelweft.generation.page;

import java.util.Objects;

/** B-private output/preview profile; it is never stored in Core PageLayout. */
public record PageRenderProfile(
        double width,
        double height,
        double margin,
        double gap,
        double pageNumberBand,
        String background,
        double pageNumberFontSize,
        int dpi) {

    public PageRenderProfile {
        Objects.requireNonNull(background, "background");
        if (width <= 0 || height <= 0 || margin < 0 || gap < 0 || pageNumberBand < 0
                || pageNumberFontSize <= 0 || dpi <= 0 || background.isBlank()) {
            throw new IllegalArgumentException("invalid page render profile");
        }
        if (width - 2 * margin <= 0 || height - 2 * margin - pageNumberBand <= 0) {
            throw new IllegalArgumentException("page content area must be positive");
        }
    }

    public double contentX() {
        return margin;
    }

    public double contentY() {
        return margin;
    }

    public double contentWidth() {
        return width - 2 * margin;
    }

    public double contentHeight() {
        return height - 2 * margin - pageNumberBand;
    }

    public double pageNumberY() {
        return height - margin - pageNumberBand;
    }
}

package org.panelweft.api;

public record Parameters(Integer count, Integer width, Integer height, String aspect) {
    public Parameters {
        if (count != null && count <= 0) {
            throw new IllegalArgumentException("invalid count");
        }
        if (width != null && width <= 0) {
            throw new IllegalArgumentException("invalid width");
        }
        if (height != null && height <= 0) {
            throw new IllegalArgumentException("invalid height");
        }
        if ((width == null) != (height == null)) {
            throw new IllegalArgumentException("width and height must be paired");
        }
    }
}

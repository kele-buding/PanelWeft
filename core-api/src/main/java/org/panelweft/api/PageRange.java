package org.panelweft.api;

public record PageRange(Integer first, Integer last) {
    public PageRange {
        if (first != null && first <= 0) {
            throw new IllegalArgumentException("invalid first");
        }
        if (last != null && last <= 0) {
            throw new IllegalArgumentException("invalid last");
        }
        if ((first == null) != (last == null) || first != null && first > last) {
            throw new IllegalArgumentException("invalid page range");
        }
    }
}

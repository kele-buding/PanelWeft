package org.panelweft.api;

public record Span(int start, int end) {
    public Span {
        if (start < 0) {
            throw new IllegalArgumentException("invalid start");
        }
        if (end < 0) {
            throw new IllegalArgumentException("invalid end");
        }
        if (end < start) {
            throw new IllegalArgumentException("end precedes start");
        }
    }
}

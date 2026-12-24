package org.panelweft.testing;

public record Counts(int versions, int issues, int adopted, int holds, int calls,
                     int candidates, int successReceipts) {
    public Counts {
        if (versions < 0) {
            throw new IllegalArgumentException("invalid versions");
        }
        if (issues < 0) {
            throw new IllegalArgumentException("invalid issues");
        }
        if (adopted < 0) {
            throw new IllegalArgumentException("invalid adopted");
        }
        if (holds < 0) {
            throw new IllegalArgumentException("invalid holds");
        }
        if (calls < 0) {
            throw new IllegalArgumentException("invalid calls");
        }
        if (candidates < 0) {
            throw new IllegalArgumentException("invalid candidates");
        }
        if (successReceipts < 0) {
            throw new IllegalArgumentException("invalid successReceipts");
        }
    }
}

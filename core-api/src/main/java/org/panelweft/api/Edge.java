package org.panelweft.api;

import java.util.Objects;

public record Edge(Ref output, Link link, Long actualNumber, Ref currentInput,
                   Long currentNumber, boolean inUse, Access access) {
    public Edge {
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(link, "link");
        Objects.requireNonNull(access, "access");
        if (actualNumber != null && actualNumber <= 0) {
            throw new IllegalArgumentException("invalid actualNumber");
        }
        if (currentNumber != null && currentNumber <= 0) {
            throw new IllegalArgumentException("invalid currentNumber");
        }
        // The pointer can survive a missing version record. Never invent its display number.
        if (currentInput == null && currentNumber != null) {
            throw new IllegalArgumentException("current number requires a current input");
        }
    }
}

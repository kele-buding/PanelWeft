package org.panelweft.api;

import java.util.Objects;

public record Lookup(OpKey key, Result<Receipt> outcome) {
    public Lookup {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(outcome, "outcome");
        if (outcome.status() == Status.OK && !key.equals(outcome.value().key())) {
            throw new IllegalArgumentException("receipt key mismatch");
        }
    }
}

package org.panelweft.api;

import java.util.Objects;
import java.util.UUID;

public record Endpoint(UUID id, Mode mode, String address, String model) {
    public Endpoint {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(model, "model");
        if (mode == Mode.REAL && (address == null || address.isBlank())) {
            throw new IllegalArgumentException("missing provider address");
        }
    }

    @Override
    public String toString() {
        return "Endpoint[redacted]";
    }
}

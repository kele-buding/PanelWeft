package org.panelweft.api;

import java.util.Objects;
import java.util.UUID;

public record Evidence(OperationId prior, UUID token) {
    public Evidence {
        Objects.requireNonNull(prior, "prior");
        Objects.requireNonNull(token, "token");
    }
}

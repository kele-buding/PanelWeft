package org.panelweft.api;

import java.util.Objects;
import java.util.UUID;

public record Query(Session session, UUID request) {
    public Query {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(request, "request");
    }
}

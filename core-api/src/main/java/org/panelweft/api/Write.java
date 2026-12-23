package org.panelweft.api;

import java.util.Objects;
import java.util.UUID;

public record Write(Session session, OperationId id, Evidence confirmed,
                    DraftMark submitted, UUID step) {
    public Write {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(id, "id");
    }
}

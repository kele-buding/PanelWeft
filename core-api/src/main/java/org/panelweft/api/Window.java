package org.panelweft.api;

import java.util.Objects;

public record Window(Query query, int offset, int limit, Long revision) {
    public Window {
        Objects.requireNonNull(query, "query");
        if (revision != null && revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
        if (offset < 0 || limit <= 0 || (offset == 0) != (revision == null)) {
            throw new IllegalArgumentException("invalid offset, limit or revision");
        }
    }
}

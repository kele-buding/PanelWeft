package org.panelweft.api;

import java.util.List;
import java.util.Objects;

public record Batch<T>(Query query, List<T> items, Integer nextOffset, long revision) {
    public Batch {
        Objects.requireNonNull(query, "query");
        items = List.copyOf(items);
        if (revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
        if (nextOffset != null && nextOffset <= 0) {
            throw new IllegalArgumentException("nextOffset must advance");
        }
    }
}

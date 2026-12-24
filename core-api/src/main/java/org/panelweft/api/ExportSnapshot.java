package org.panelweft.api;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record ExportSnapshot(UUID lease, Session session, long orderRevision,
                             List<ExportPage> pages, boolean sampleRequired) {
    public ExportSnapshot {
        Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(session, "session");
        pages = List.copyOf(pages);
        if (orderRevision < 0) {
            throw new IllegalArgumentException("invalid orderRevision");
        }
    }
}

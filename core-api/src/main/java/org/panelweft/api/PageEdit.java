package org.panelweft.api;

import java.util.Objects;

public record PageEdit(Ref base, String name, PageLayout layout, Long orderRevision,
                       Position keepFrom, Long linkRevision, String sourceNote, String changeNote) implements Edit {
    public PageEdit {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(layout, "layout");
        if (orderRevision != null && orderRevision < 0) {
            throw new IllegalArgumentException("invalid orderRevision");
        }
        if (linkRevision != null && linkRevision < 0) {
            throw new IllegalArgumentException("invalid linkRevision");
        }
        if ((base == null) == (orderRevision == null) || (base == null) != (linkRevision == null)) {
            throw new IllegalArgumentException("invalid page edit basis");
        }
    }
}

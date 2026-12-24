package org.panelweft.api;

import java.util.Objects;

public record Change(Ref seen, Ref current) {
    public Change {
        Objects.requireNonNull(seen, "seen");
    }
}

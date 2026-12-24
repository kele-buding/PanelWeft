package org.panelweft.api;

import java.util.Objects;

public record Filter(Kind kind, String fragment, Purpose purpose, boolean includeDisabled) {
    public Filter {
        Objects.requireNonNull(purpose, "purpose");
    }
}

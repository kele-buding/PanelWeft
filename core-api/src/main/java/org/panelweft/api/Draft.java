package org.panelweft.api;

import java.util.Objects;

public record Draft(DraftHead head, Edit edit) {
    public Draft {
        Objects.requireNonNull(head, "head");
        Objects.requireNonNull(edit, "edit");
    }
}

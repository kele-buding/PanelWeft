package org.panelweft.api;

import java.util.Objects;

public record Progress(String stage, long completed, Long total) {
    public Progress {
        Objects.requireNonNull(stage, "stage");
        if (completed < 0) {
            throw new IllegalArgumentException("invalid completed");
        }
        if (total != null && total < 0) {
            throw new IllegalArgumentException("invalid total");
        }
    }
}

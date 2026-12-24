package org.panelweft.api;

import java.util.UUID;

public record Requirement(Ref existing, UUID predecessor) {
    public Requirement {
        if ((existing == null) == (predecessor == null)) {
            throw new IllegalArgumentException("one input or predecessor required");
        }
    }
}

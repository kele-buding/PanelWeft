package org.panelweft.api;

import java.util.List;
import java.util.Objects;

public record Adoption(CandidateView selected, String name, Ref expectedFrame,
                       List<Ref> observedInputs, String sourceNote, String changeNote) implements CandidateCommand {
    public Adoption {
        Objects.requireNonNull(selected, "selected");
        Objects.requireNonNull(name, "name");
        name = name.strip();
        observedInputs = List.copyOf(observedInputs);
        if (name.isBlank()) {
            throw new IllegalArgumentException("name cannot be blank");
        }
    }
}

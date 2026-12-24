package org.panelweft.api;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record StepSpec(UUID id, Ref base, Work work, List<UUID> issues,
                       List<Requirement> inputs) {
    public StepSpec {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(work, "work");
        issues = List.copyOf(issues);
        inputs = List.copyOf(inputs);
    }
}

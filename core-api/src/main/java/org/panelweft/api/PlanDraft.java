package org.panelweft.api;

import java.util.List;

public record PlanDraft(List<StepSpec> selected, long revision) {
    public PlanDraft {
        selected = List.copyOf(selected);
        if (revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
    }
}

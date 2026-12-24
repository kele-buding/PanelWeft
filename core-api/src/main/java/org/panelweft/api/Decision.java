package org.panelweft.api;

import java.util.Objects;
import java.util.UUID;

public record Decision(UUID issue, long revision, Ref output, Ref actual, Ref target,
                       Choice choice, String reason) {
    public Decision {
        Objects.requireNonNull(issue, "issue");
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(actual, "actual");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(choice, "choice");
        Objects.requireNonNull(reason, "reason");
        if (revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
        if (reason.isBlank()) {
            throw new IllegalArgumentException("reason cannot be blank");
        }
    }
}

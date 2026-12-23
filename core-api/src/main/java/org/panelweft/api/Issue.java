package org.panelweft.api;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record Issue(UUID id, long revision, IssueKind kind, IssueState state, Ref output,
                    Ref actual, Ref target, ResourceId resource, List<String> positions,
                    List<ReviewRecord> history) {
    public Issue {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(actual, "actual");
        positions = List.copyOf(positions);
        history = List.copyOf(history);
        if (revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
        if (kind == IssueKind.CHANGED && target == null) {
            throw new IllegalArgumentException("missing change target");
        }
        if (resource != null && (kind != IssueKind.BROKEN || target != null)) {
            throw new IllegalArgumentException("invalid broken resource");
        }
    }
}

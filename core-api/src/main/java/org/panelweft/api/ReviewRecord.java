package org.panelweft.api;

import java.time.Instant;
import java.util.Objects;

public record ReviewRecord(Instant time, IssueState state, Choice choice, String reason) {
    public ReviewRecord {
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(reason, "reason");
    }
}

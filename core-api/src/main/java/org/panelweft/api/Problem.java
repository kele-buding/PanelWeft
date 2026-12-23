package org.panelweft.api;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record Problem(Code code, String message, String location, UUID diagnostic,
                      List<Ref> matches, List<Change> differences,
                      List<Ref> cycle, List<UUID> waiting, Evidence evidence) {
    public Problem {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(diagnostic, "diagnostic");
        matches = List.copyOf(matches);
        differences = List.copyOf(differences);
        cycle = List.copyOf(cycle);
        waiting = List.copyOf(waiting);
    }

    @Override
    public String toString() {
        return "Problem[redacted]";
    }
}

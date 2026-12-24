package org.panelweft.api;

import java.util.Objects;

public record Cleanup(CandidateId candidate, ResourceId image, long revision) implements CandidateCommand {
    public Cleanup {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(image, "image");
        if (revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
    }
}

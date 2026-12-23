package org.panelweft.api;

import java.util.Objects;

public record CandidateView(GenerationSource source, ResourceId image, long revision) {
    public CandidateView {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(image, "image");
        if (revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
    }
}

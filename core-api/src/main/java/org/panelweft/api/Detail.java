package org.panelweft.api;

import java.util.List;
import java.util.Objects;

public record Detail(VersionInfo info, Kind kind, String name, Content content,
                     List<Link> original, List<Link> effective, List<Correction> corrections,
                     GenerationSource generation, long linkRevision) {
    public Detail {
        Objects.requireNonNull(info, "info");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(name, "name");
        name = name.strip();
        Objects.requireNonNull(content, "content");
        original = List.copyOf(original);
        effective = List.copyOf(effective);
        corrections = List.copyOf(corrections);
        if (name.isBlank()) {
            throw new IllegalArgumentException("name cannot be blank");
        }
        if (linkRevision < 0) {
            throw new IllegalArgumentException("invalid linkRevision");
        }
    }
}

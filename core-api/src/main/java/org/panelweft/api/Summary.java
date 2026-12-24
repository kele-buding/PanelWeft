package org.panelweft.api;

import java.util.Objects;
import java.util.Set;

public record Summary(AssetId id, Kind kind, String name, boolean active, Ref current,
                      long currentVersionNumber, long versionCount, Access content,
                      Ability ability, Set<IssueKind> problems) {
    public Summary {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(name, "name");
        name = name.strip();
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(ability, "ability");
        problems = Set.copyOf(problems);
        if (name.isBlank()) {
            throw new IllegalArgumentException("name cannot be blank");
        }
        if (currentVersionNumber <= 0) {
            throw new IllegalArgumentException("invalid currentVersionNumber");
        }
        if (versionCount <= 0) {
            throw new IllegalArgumentException("invalid versionCount");
        }
        if (!id.equals(current.asset()) || currentVersionNumber > versionCount) {
            throw new IllegalArgumentException("invalid current version");
        }
    }
}

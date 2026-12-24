package org.panelweft.api;

import java.time.Instant;
import java.util.Objects;

public record VersionInfo(Ref ref, long versionNumber, Ref current, long currentVersionNumber,
                          boolean inUse, Origin origin, Instant saved, String sourceNote,
                          String changeNote, Ref restoredFrom, Access content, Ability ability) {
    public VersionInfo {
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(saved, "saved");
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(ability, "ability");
        if (versionNumber <= 0) {
            throw new IllegalArgumentException("invalid versionNumber");
        }
        if (currentVersionNumber <= 0) {
            throw new IllegalArgumentException("invalid currentVersionNumber");
        }
        if (!ref.asset().equals(current.asset())
                || ref.equals(current) != (versionNumber == currentVersionNumber)) {
            throw new IllegalArgumentException("inconsistent version identity");
        }
    }
}

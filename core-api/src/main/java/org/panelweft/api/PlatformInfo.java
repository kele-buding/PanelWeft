package org.panelweft.api;

import java.util.Objects;

public record PlatformInfo(String system, boolean revealAvailable, boolean credentialAvailable) {
    public PlatformInfo {
        Objects.requireNonNull(system, "system");
    }
}

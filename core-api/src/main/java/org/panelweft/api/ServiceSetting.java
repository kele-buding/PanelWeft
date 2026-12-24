package org.panelweft.api;

import java.util.Objects;

public record ServiceSetting(Endpoint endpoint, boolean enabled, long revision) {
    public ServiceSetting {
        Objects.requireNonNull(endpoint, "endpoint");
        if (revision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
    }
}

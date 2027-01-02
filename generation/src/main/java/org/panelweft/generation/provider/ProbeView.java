package org.panelweft.generation.provider;

import java.time.Instant;
import java.util.Objects;

import org.panelweft.api.ServiceSetting;

/**
 * A revision-bound protocol report. A documented profile may be available even when the
 * endpoint has no catalog. Neither kind of report proves that inference will succeed.
 */
public record ProbeView(ServiceSetting setting, Instant testedAt, ProviderCapabilities capabilities,
                        boolean catalogVerified) {
    public ProbeView(ServiceSetting setting, Instant testedAt, ProviderCapabilities capabilities) {
        this(setting, testedAt, capabilities, setting.endpoint().mode() == org.panelweft.api.Mode.REAL);
    }

    public ProbeView {
        Objects.requireNonNull(setting, "setting");
        Objects.requireNonNull(testedAt, "testedAt");
        Objects.requireNonNull(capabilities, "capabilities");
    }
}

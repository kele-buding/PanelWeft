package org.panelweft.generation.provider;

import java.time.Instant;
import java.util.Objects;

import org.panelweft.api.ServiceSetting;

/**
 * Last verified capability report, bound to the exact setting revision that was tested.
 * It contains no credential material or creative content.
 */
public record ProbeView(ServiceSetting setting, Instant testedAt, ProviderCapabilities capabilities) {
    public ProbeView {
        Objects.requireNonNull(setting, "setting");
        Objects.requireNonNull(testedAt, "testedAt");
        Objects.requireNonNull(capabilities, "capabilities");
    }
}

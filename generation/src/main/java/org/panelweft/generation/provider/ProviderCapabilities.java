package org.panelweft.generation.provider;

import java.util.Objects;

import org.panelweft.api.Support;

/**
 * Three-valued capability report. UNKNOWN means the capability was not verified; it is never
 * treated as support. A direct one-image response is required by the first release.
 */
public record ProviderCapabilities(
        Support textToImage,
        Support singleImageDirect,
        Support requestCount,
        Support widthHeight,
        Support aspectRatio,
        Support progress,
        Support query,
        Support cancel,
        Support usageReporting,
        Support costReporting) {

    public ProviderCapabilities {
        Objects.requireNonNull(textToImage, "textToImage");
        Objects.requireNonNull(singleImageDirect, "singleImageDirect");
        Objects.requireNonNull(requestCount, "requestCount");
        Objects.requireNonNull(widthHeight, "widthHeight");
        Objects.requireNonNull(aspectRatio, "aspectRatio");
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(cancel, "cancel");
        Objects.requireNonNull(usageReporting, "usageReporting");
        Objects.requireNonNull(costReporting, "costReporting");
    }

    public static ProviderCapabilities unknown() {
        return new ProviderCapabilities(Support.UNKNOWN, Support.UNKNOWN, Support.UNKNOWN,
                Support.UNKNOWN, Support.UNKNOWN, Support.UNKNOWN, Support.UNKNOWN,
                Support.UNKNOWN, Support.UNKNOWN, Support.UNKNOWN);
    }

    public static ProviderCapabilities mock() {
        return new ProviderCapabilities(Support.YES, Support.YES, Support.YES, Support.YES,
                Support.YES, Support.UNKNOWN, Support.UNKNOWN, Support.UNKNOWN,
                Support.UNKNOWN, Support.UNKNOWN);
    }
}

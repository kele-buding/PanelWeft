package org.panelweft.generation.provider;

import java.util.Objects;

import org.panelweft.api.Support;

/**
 * Documented model-level constraints. These are configuration facts, not a claim that a real
 * account or endpoint was verified; the connection probe/authorization remains a separate gate.
 */
public record BailianModelProfile(
        String model,
        ProviderCapabilities capabilities,
        long minOutputPixels,
        long maxOutputPixels,
        int maxOutputImages,
        boolean supportsUrlResponse,
        boolean supportsB64Response,
        boolean acceptsResponseFormat,
        boolean supportsPromptExtend,
        boolean supportsThinkingMode,
        Integer documentedReferenceImageLimit) {

    public BailianModelProfile {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(capabilities, "capabilities");
        if (model.isBlank() || minOutputPixels <= 0 || maxOutputPixels < minOutputPixels
                || maxOutputImages <= 0) {
            throw new IllegalArgumentException("invalid model profile");
        }
        if (!supportsUrlResponse && !supportsB64Response) {
            throw new IllegalArgumentException("model must return a usable image reference");
        }
        if (documentedReferenceImageLimit != null && documentedReferenceImageLimit <= 0) {
            throw new IllegalArgumentException("invalid reference image limit");
        }
    }

    public Support referenceImages() {
        return documentedReferenceImageLimit == null ? Support.UNKNOWN : Support.YES;
    }

    @Override
    public String toString() {
        return "BailianModelProfile[" + model + "]";
    }
}

package org.panelweft.generation.provider;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.panelweft.api.Support;

/** The first-release Bailian allow-list and its document-backed capability profiles. */
public final class BailianModels {
    public static final String DEFAULT_MODEL = "wan2.7-image";

    private static final ProviderCapabilities CAPABILITIES = new ProviderCapabilities(
            Support.YES, Support.YES, Support.YES, Support.YES, Support.NO,
            Support.NO, Support.NO, Support.NO, Support.YES, Support.NO);

    private static final Map<String, BailianModelProfile> MODELS = Map.of(
            "wan2.7-image", new BailianModelProfile("wan2.7-image", CAPABILITIES,
                    768L * 768L, 2048L * 2048L, 4, true, false, false, false, true, 9),
            "wan2.7-image-pro", new BailianModelProfile("wan2.7-image-pro", CAPABILITIES,
                    768L * 768L, 4096L * 4096L, 4, true, false, false, false, true, 9),
            "qwen-image-3.0-pro", new BailianModelProfile("qwen-image-3.0-pro", CAPABILITIES,
                    512L * 512L, 2048L * 2048L, 6, true, true, true, true, false, 3));

    private BailianModels() {}

    public static Optional<BailianModelProfile> find(String model) {
        return Optional.ofNullable(model).map(MODELS::get);
    }

    public static List<String> modelNames() {
        return List.of("wan2.7-image", "wan2.7-image-pro", "qwen-image-3.0-pro");
    }

    public static String displayName(String model) {
        return switch (require(model).model()) {
            case DEFAULT_MODEL -> "万相 2.7";
            case "wan2.7-image-pro" -> "万相 2.7 Pro";
            case "qwen-image-3.0-pro" -> "千问图像 3.0 Pro";
            default -> model;
        };
    }

    public static BailianModelProfile require(String model) {
        Objects.requireNonNull(model, "model");
        BailianModelProfile profile = MODELS.get(model);
        if (profile == null) {
            throw new IllegalArgumentException("unsupported Bailian model");
        }
        return profile;
    }
}

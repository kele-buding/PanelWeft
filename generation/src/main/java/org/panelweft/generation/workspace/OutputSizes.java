package org.panelweft.generation.workspace;

import java.util.ArrayList;
import java.util.List;
import org.panelweft.api.Parameters;
import org.panelweft.generation.provider.BailianImageProvider;
import org.panelweft.generation.provider.BailianModels;
import org.panelweft.generation.provider.ProviderCallException;

/** One validated preset list for service defaults and per-request overrides. */
final class OutputSizes {
    private OutputSizes() {}

    static final Parameters AUTOMATIC = new Parameters(1, null, null, null);
    static final Parameters STANDARD = size(1024, 1024);
    private static final List<Parameters> MOCK = List.of(AUTOMATIC, STANDARD, size(1280, 960), size(960, 1280));
    private static final List<Parameters> SIZES = List.of(
            STANDARD, size(1280, 960), size(960, 1280), size(2048, 2048), size(4096, 4096), size(512, 512));

    private static Parameters size(int width, int height) {
        return new Parameters(1, width, height, null);
    }

    static String label(Parameters value) {
        return value.width() == null ? "默认尺寸" : value.width() + " × " + value.height();
    }

    static List<Parameters> choices(String model, Parameters saved) {
        if (model == null) return MOCK;
        var profile = BailianModels.require(model);
        var options = new ArrayList<Parameters>();
        var candidates = new ArrayList<>(SIZES);
        if (saved != null && saved.width() != null && !candidates.contains(saved)) candidates.add(saved);
        for (var value : candidates) {
            try {
                BailianImageProvider.validateOutput(profile, value);
                options.add(value);
            } catch (ProviderCallException unsupported) {
                // The caller tells the user if its previous selection is no longer offered.
            }
        }
        return List.copyOf(options);
    }
}

package org.panelweft.generation.page;

import java.util.Objects;

import org.panelweft.api.AssetCommandService;
import org.panelweft.api.DraftService;

/** Optional project-scoped actions for the existing PAGE tab. */
public record PageTools(ReplacementService replacements, PageOrderService orders,
                        ExportPreflightService preflight, ExportService exports,
                        AssetCommandService commands, DraftService drafts) {
    public PageTools {
        Objects.requireNonNull(replacements);
        Objects.requireNonNull(orders);
        Objects.requireNonNull(preflight);
        Objects.requireNonNull(exports);
        Objects.requireNonNull(commands);
        Objects.requireNonNull(drafts);
    }
}

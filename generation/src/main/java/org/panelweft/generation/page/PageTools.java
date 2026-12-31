package org.panelweft.generation.page;

import java.util.Objects;

import org.panelweft.api.AssetCommandService;
import org.panelweft.api.DraftService;
import org.panelweft.api.ProjectService;

/** Optional project-scoped actions for the existing PAGE tab. */
public record PageTools(ReplacementService replacements, PageOrderService orders,
                        ExportPreflightService preflight, ExportService exports,
                        AssetCommandService commands, DraftService drafts, ProjectService projects) {
    /** Legacy assembly: retain a live tab for unresolved operations. Core owns project recovery. */
    public PageTools(ReplacementService replacements, PageOrderService orders,
                     ExportPreflightService preflight, ExportService exports,
                     AssetCommandService commands, DraftService drafts) {
        this(replacements, orders, preflight, exports, commands, drafts, null);
    }

    public PageTools {
        Objects.requireNonNull(replacements);
        Objects.requireNonNull(orders);
        Objects.requireNonNull(preflight);
        Objects.requireNonNull(exports);
        Objects.requireNonNull(commands);
        Objects.requireNonNull(drafts);
    }
}

package org.panelweft.editor.model;

import java.util.List;
import java.util.Objects;
import org.panelweft.api.AssetId;
import org.panelweft.api.Ref;

/**
 * Read-only filter result bound to one order revision and exact script version. It is only
 * for display; it is never written to a draft or used to submit a filtered order.
 */
public record ShotFilterMatch(long orderRevision, Ref filterScript, List<AssetId> fullOrder,
                              List<AssetId> matches, boolean valid) {
    public ShotFilterMatch {
        Objects.requireNonNull(filterScript, "filterScript");
        fullOrder = List.copyOf(fullOrder);
        matches = List.copyOf(matches);
    }
}

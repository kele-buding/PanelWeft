package org.panelweft.editor.model;

import java.util.List;
import java.util.Objects;
import org.panelweft.api.Filter;
import org.panelweft.api.Problem;
import org.panelweft.api.Session;
import org.panelweft.api.Summary;

/** Immutable view state of the paged asset list. */
public record AssetListState(Session session, Filter filter, LoadPhase phase, List<Summary> items,
                             long revision, Integer nextOffset, Problem problem,
                             Problem moreProblem, boolean loadingMore, int generation) {
    public AssetListState {
        Objects.requireNonNull(phase, "phase");
        items = List.copyOf(items);
    }
}

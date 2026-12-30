package org.panelweft.editor.model;

import java.util.List;
import java.util.Objects;
import org.panelweft.api.AssetId;
import org.panelweft.api.Detail;
import org.panelweft.api.Problem;
import org.panelweft.api.Ref;
import org.panelweft.api.VersionInfo;

/** Detail/versions state for the currently selected asset or pinned exact version. */
public record AssetDetailState(AssetId asset, Ref shownRef, Detail detail, List<VersionInfo> versions,
                               LoadPhase phase, Problem problem) {
    public AssetDetailState {
        Objects.requireNonNull(phase, "phase");
        versions = List.copyOf(versions);
    }
}

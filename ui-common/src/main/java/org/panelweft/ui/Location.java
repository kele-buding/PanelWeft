package org.panelweft.ui;

import java.util.Objects;
import java.util.UUID;
import org.panelweft.api.AssetId;
import org.panelweft.api.CandidateId;
import org.panelweft.api.DraftId;
import org.panelweft.api.Position;
import org.panelweft.api.Ref;
import org.panelweft.api.Session;
import org.panelweft.api.TaskId;

public record Location(View view, Session session, AssetId asset, Ref exact, Ref compareWith,
                       DraftId draft, Position position, String linkPosition,
                       TaskId task, CandidateId candidate,
                       UUID plan, UUID step) {
    public Location {
        Objects.requireNonNull(view, "view");
        if (session == null && view != View.PROJECTS && view != View.SETTINGS) {
            throw new IllegalArgumentException("missing project session");
        }
        if (step != null && plan == null) {
            throw new IllegalArgumentException("missing plan");
        }
        if (candidate != null && task == null) {
            throw new IllegalArgumentException("missing task");
        }
        if (exact != null && asset != null && !asset.equals(exact.asset())) {
            throw new IllegalArgumentException("wrong asset");
        }
        if (compareWith != null && (exact == null || !exact.asset().equals(compareWith.asset()))) {
            throw new IllegalArgumentException("comparison requires two versions of one asset");
        }
    }
}

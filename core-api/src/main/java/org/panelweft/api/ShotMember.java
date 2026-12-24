package org.panelweft.api;

import java.util.Objects;

public record ShotMember(DraftId local, Ref base, Ref copiedFrom, AssetEdit edit) {
    public ShotMember {
        Objects.requireNonNull(local, "local");
        if (base == null && edit == null) {
            throw new IllegalArgumentException("new shot requires content");
        }
        if (edit != null && (edit.kind() != Kind.SHOT || !Objects.equals(base, edit.base()))) {
            throw new IllegalArgumentException("invalid shot base");
        }
    }
}

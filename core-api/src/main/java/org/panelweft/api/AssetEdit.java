package org.panelweft.api;

import java.util.List;
import java.util.Objects;

public record AssetEdit(Kind kind, Ref base, Long baseLinkRevision, String name, Content content,
                        List<Link> inputs, PreparationId preparation,
                        String sourceNote, String changeNote) implements Edit {
    public AssetEdit {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(content, "content");
        inputs = List.copyOf(inputs);
        if (baseLinkRevision != null && baseLinkRevision < 0) {
            throw new IllegalArgumentException("invalid baseLinkRevision");
        }
        if ((base == null) != (baseLinkRevision == null)) {
            throw new IllegalArgumentException("base and revision must be paired");
        }
        if (preparation != null && kind != Kind.FRAME) {
            throw new IllegalArgumentException("only hand-edited frames use a preparation");
        }
    }
}

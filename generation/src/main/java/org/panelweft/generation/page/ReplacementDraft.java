package org.panelweft.generation.page;

import java.util.Objects;

import org.panelweft.api.DraftMark;
import org.panelweft.api.Swap;

/** A frozen, confirmed selection together with its stable draft marker. */
public record ReplacementDraft(ReplacementHints hints, Swap swap, DraftMark submitted) {
    public ReplacementDraft {
        Objects.requireNonNull(hints, "hints");
        Objects.requireNonNull(swap, "swap");
        Objects.requireNonNull(submitted, "submitted");
        if (!swap.page().equals(hints.page())
                || swap.linkRevision() != hints.linkRevision()) {
            throw new IllegalArgumentException("replacement draft uses another page revision");
        }
    }
}

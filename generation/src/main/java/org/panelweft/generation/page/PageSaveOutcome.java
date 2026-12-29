package org.panelweft.generation.page;

import java.util.Objects;

import org.panelweft.api.DraftMark;
import org.panelweft.api.Receipt;

/** The verified formal save result and the exact draft marker sent with it. */
public record PageSaveOutcome(Receipt receipt, DraftMark submitted) {
    public PageSaveOutcome {
        Objects.requireNonNull(receipt, "receipt");
        Objects.requireNonNull(submitted, "submitted");
    }
}

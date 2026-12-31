package org.panelweft.generation.page;

import java.util.Objects;

import org.panelweft.api.Receipt;

/** Successful reorder receipt together with the next editing snapshot at its new revision. */
public record PageOrderSubmission(PageOrderEditing editing, Receipt receipt) {
    public PageOrderSubmission {
        Objects.requireNonNull(editing, "editing");
        Objects.requireNonNull(receipt, "receipt");
    }
}

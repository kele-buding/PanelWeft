package org.panelweft.generation.page;

import org.panelweft.api.DraftMark;
import org.panelweft.api.Receipt;

/** Successful SAVE_PAGE with the original input, operation key and binding. */
public final class PageSaveOutcome {
    private final Receipt receipt;
    private final PageSubmission attempt;

    PageSaveOutcome(Receipt receipt, PageSubmission attempt) {
        this.receipt = receipt;
        this.attempt = attempt;
    }

    public Receipt receipt() { return receipt; }
    public DraftMark submitted() { return attempt.write().submitted(); }
    PageSubmission attempt() { return attempt; }
}

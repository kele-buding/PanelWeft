package org.panelweft.editor.model;

import java.util.Objects;
import org.panelweft.api.DraftId;
import org.panelweft.ui.Leave;

/**
 * A user's discard confirmation bound to one draft and edit sequence. Any newer input
 * makes this consent stale; {@code discardConfirmed} then refuses to delete the new draft.
 */
public record LeaveConsent(DraftId draftId, long consentSequence, Leave choice, long createdAt) {
    public LeaveConsent {
        Objects.requireNonNull(draftId, "draftId");
        Objects.requireNonNull(choice, "choice");
    }
}

package org.panelweft.editor.service;

import java.util.Objects;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.Result;
import org.panelweft.api.Unit;
import org.panelweft.editor.model.LeaveConsent;
import org.panelweft.ui.Leave;

/**
 * Leave three-way coordination for one editor tab. The user's explicit choice is kept for
 * the next requestLeave; a DISCARD answer records a consent bound to the exact draft and
 * edit version so any later input rejects the old answer instead of deleting new content.
 */
public final class LeaveCoordinator {
    private Leave preferred;
    private LeaveConsent consent;

    /** User explicitly chose SAVE/DISCARD/CANCEL in the leave confirmation UI. */
    public void choose(Leave choice) {
        if (choice == Leave.SAVE || choice == Leave.DISCARD || choice == Leave.CANCEL) preferred = choice;
    }

    public void clearChoice() {
        preferred = null;
    }

    public LeaveConsent consent() {
        return consent;
    }

    public void clear() {
        consent = null;
        preferred = null;
    }

    /**
     * Answers the workbench requestLeave protocol. Blocked editors never return SAVE/DISCARD;
     * clean editors return CLEAN; dirty editors return the chosen answer (default DISCARD so
     * the existing confirmation flow still asks the user before discarding).
     */
    public Result<Leave> requestLeave(boolean blocked, boolean dirty, boolean canSave,
                                      DraftId draftId, long version) {
        if (blocked) {
            consent = null;
            return EditorResults.ok(Leave.CANCEL);
        }
        if (!dirty) {
            consent = null;
            return EditorResults.ok(Leave.CLEAN);
        }
        Leave choice = preferred == null ? Leave.DISCARD : preferred;
        preferred = null;
        if (choice == Leave.CANCEL) {
            consent = null;
            return EditorResults.ok(Leave.CANCEL);
        }
        if (choice == Leave.SAVE) {
            consent = null;
            if (!canSave) return EditorResults.ok(Leave.CANCEL);
            return EditorResults.ok(Leave.SAVE);
        }
        consent = new LeaveConsent(draftId, version, Leave.DISCARD, System.currentTimeMillis());
        return EditorResults.ok(Leave.DISCARD);
    }

    /** True only when the discard confirmation belongs to the exact current draft version. */
    public boolean acceptsDiscard(DraftId draftId, long version) {
        return consent != null && consent.choice() == Leave.DISCARD
                && Objects.equals(consent.draftId(), draftId) && consent.consentSequence() == version;
    }

    /** Checks the consent and consumes it; returns a state-conflict failure when stale. */
    public Result<Unit> confirmDiscard(DraftId draftId, long version) {
        if (!acceptsDiscard(draftId, version)) {
            return EditorResults.failed(Code.STATE_CONFLICT, "编辑已变化，拒绝旧放弃");
        }
        consent = null;
        return EditorResults.ok(Unit.DONE);
    }
}

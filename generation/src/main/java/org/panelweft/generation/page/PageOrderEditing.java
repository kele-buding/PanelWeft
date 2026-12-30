package org.panelweft.generation.page;

import java.util.List;
import java.util.Objects;

import org.panelweft.api.AssetId;
import org.panelweft.api.DraftId;
import org.panelweft.api.Session;

/**
 * Immutable snapshot of one page-order editing session. The coordinator is shared and carries the
 * monotonic sequence; stagedRevision/stagedSequence identify the complete PageOrder preview that
 * is allowed to back the next formal submission.
 */
public record PageOrderEditing(Session session, long revision, List<AssetId> members,
                               List<AssetId> local, PageDraftCoordinator drafts,
                               long stagedRevision, long stagedSequence) {
    public PageOrderEditing {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(drafts, "drafts");
        members = List.copyOf(members);
        local = List.copyOf(local);
        if (revision < 0 || stagedRevision < -1 || stagedSequence < -1) {
            throw new IllegalArgumentException("invalid page order editing revision");
        }
    }

    public DraftId draftId() {
        return drafts.draftId();
    }

    public long localSequence() {
        return drafts.localSequence();
    }

    public boolean localChanged() {
        return !local.equals(members);
    }

    public boolean staged() {
        return stagedSequence >= 0 && stagedSequence == drafts.localSequence()
                && stagedRevision == revision;
    }
}

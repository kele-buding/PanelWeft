package org.panelweft.generation.page;

import java.util.Objects;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;

/**
 * One page-edit session's draft sequence state. Drafts remain Core-owned; this class only keeps
 * the stable identity and the monotonic local sequence, and never lets a late lower-sequence
 * response replace a newer saved head. Formal save success advances the formal lower bound
 * without discarding edits made while that save was in flight.
 */
public final class PageDraftCoordinator {
    private final DraftService drafts;
    private final DraftId draftId;
    private long localSequence;
    private long savedSequence;
    private long formalSequence;
    private DraftHead latestHead;

    public PageDraftCoordinator(DraftService drafts, DraftId draftId) {
        this.drafts = Objects.requireNonNull(drafts, "drafts");
        this.draftId = Objects.requireNonNull(draftId, "draftId");
    }

    public PageDraftCoordinator(DraftService drafts, DraftHead restored) {
        this(drafts, restored.id());
        this.localSequence = restored.sequence();
        this.savedSequence = restored.sequence();
        this.latestHead = restored;
    }

    public DraftId draftId() {
        return draftId;
    }

    public synchronized long localSequence() {
        return localSequence;
    }

    public synchronized long savedSequence() {
        return savedSequence;
    }

    public synchronized long formalSequence() {
        return formalSequence;
    }

    public synchronized boolean dirty() {
        return localSequence > formalSequence;
    }

    public synchronized DraftHead latestHead() {
        return latestHead;
    }

    /** Reserve the next draft sequence and persist one immutable edit snapshot. */
    public CompletionStage<Result<DraftHead>> store(Session session, Edit edit) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(edit, "edit");
        long sequence;
        synchronized (this) {
            sequence = ++localSequence;
        }
        long expectedSequence = sequence;
        CompletionStage<Result<DraftHead>> stored;
        try {
            stored = drafts.put(session, new DraftMark(draftId, sequence), edit);
            if (stored == null) {
                return java.util.concurrent.CompletableFuture.completedFuture(PageResults.failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿暂存没有返回结果"));
            }
        } catch (RuntimeException failure) {
            return java.util.concurrent.CompletableFuture.completedFuture(PageResults.failed(
                    org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿暂存失败"));
        }
        return stored.handle((result, failure) -> {
            if (failure != null || result == null) {
                return PageResults.<DraftHead>failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿暂存失败");
            }
            synchronized (this) {
                if (result.status() == Status.OK) {
                    DraftHead head = result.value();
                    if (head == null || !draftId.equals(head.id())
                            || head.sequence() != expectedSequence) {
                        return PageResults.<DraftHead>failed(
                                org.panelweft.api.Code.STATE_CONFLICT,
                                "草稿回执与本次序列不匹配");
                    }
                    if (head.sequence() > savedSequence) {
                        savedSequence = head.sequence();
                        latestHead = head;
                    }
                }
            }
            return result;
        });
    }

    /** Use the current local sequence as the formal save marker. */
    public synchronized DraftMark submitMark() {
        return new DraftMark(draftId, localSequence);
    }

    /**
     * Called only after savePage returned a verified OK receipt. A newer local input (higher
     * localSequence) is retained and remains dirty.
     */
    public synchronized void formalSaveSucceeded(DraftMark submitted) {
        Objects.requireNonNull(submitted, "submitted");
        if (!draftId.equals(submitted.draft())) {
            throw new IllegalArgumentException("formal save belongs to another draft");
        }
        if (submitted.sequence() > formalSequence) {
            formalSequence = submitted.sequence();
        }
        if (localSequence < formalSequence) {
            localSequence = formalSequence;
        }
        savedSequence = Math.max(savedSequence, formalSequence);
    }
}

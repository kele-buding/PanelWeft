package org.panelweft.generation.page;

import java.util.Objects;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Kind;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;

/**
 * One page-edit session's draft sequence state. Drafts remain Core-owned; this class only keeps
 * the stable identity and the monotonic local sequence, and never lets a late lower-sequence
 * response replace a newer saved head. Formal save success advances the formal lower bound
 * without discarding edits made while that save was in flight.
 */
public final class PageDraftCoordinator {
    private final DraftService drafts;
    private final DraftId draftId;
    private final boolean readOnly;
    private final Session owner;
    private final Class<? extends Edit> type;
    private long localSequence;
    private long savedSequence;
    private long formalSequence;
    private DraftHead latestHead;
    private boolean discarded;
    private PageSubmission pending;
    private PageSubmission lastBound;
    private PageSubmission orderConflict;
    private DraftMark updatingOrder;

    synchronized boolean reserve(PageSubmission attempt) {
        if (pending != null || orderConflict != null || discarded || readOnly
                || !draftId.equals(attempt.write().submitted().draft())
                || !accepts(attempt.write().session(), attempt.edit())
                || lastBound != null && attempt.write().submitted().sequence() <= formalSequence) return false;
        pending = attempt;
        return true;
    }

    synchronized PageSubmission lastAttempt() {
        return pending == null ? lastBound : pending;
    }

    synchronized void bound(PageSubmission attempt) {
        if (pending == attempt) {
            lastBound = attempt;
            pending = null;
        }
    }

    synchronized void finish(PageSubmission attempt) {
        if (pending == attempt) pending = null;
    }

    synchronized void orderChanged(PageSubmission attempt) {
        if (pending == attempt) {
            orderConflict = attempt;
            pending = null;
        }
    }

    synchronized PageSubmission orderConflict(PageEditing form) {
        return orderConflict != null && !discarded && form.drafts() == this && form.base() == null
                && orderConflict.write().session().equals(form.session())
                && orderConflict.edit().orderRevision().equals(form.orderRevision()) ? orderConflict : null;
    }

    synchronized DraftMark beginOrderUpdate(PageEditing form, PageSubmission conflict) {
        if (updatingOrder != null || orderConflict(form) != conflict) return null;
        updatingOrder = beginEdit();
        return updatingOrder;
    }

    synchronized void endOrderUpdate(boolean stored) {
        if (stored) orderConflict = null;
        // An uncertain put may have reached Core. Never reuse its sequence for the old basis.
        else if (localSequence == updatingOrder.sequence()) beginEdit();
        updatingOrder = null;
    }

    public PageDraftCoordinator(DraftService drafts, DraftId draftId) {
        this(drafts, draftId, null, Edit.class, false);
    }

    PageDraftCoordinator(DraftService drafts, DraftId draftId, Session owner,
                         Class<? extends Edit> type, boolean readOnly) {
        this.owner = owner;
        this.type = Objects.requireNonNull(type);
        this.readOnly = readOnly;
        this.drafts = Objects.requireNonNull(drafts, "drafts");
        this.draftId = Objects.requireNonNull(draftId, "draftId");
    }

    public PageDraftCoordinator(DraftService drafts, DraftHead restored) {
        this(drafts, restored, null, Edit.class);
    }

    PageDraftCoordinator(DraftService drafts, DraftHead restored, Session owner, Class<? extends Edit> type) {
        this(drafts, restored.id(), owner, type, false);
        this.localSequence = restored.sequence();
        this.savedSequence = restored.sequence();
        this.latestHead = restored;
        if (restored.sequence() == 0) formalSequence = -1;
    }

    private boolean accepts(Session session, Edit edit) {
        return (owner == null || owner.equals(session)) && type.isInstance(edit);
    }

    private static CompletionStage<Result<DraftHead>> wrongOwner() {
        return java.util.concurrent.CompletableFuture.completedFuture(
                PageResults.failed(org.panelweft.api.Code.STATE_CONFLICT, "草稿会话或编辑类型不符"));
    }

    public boolean readOnly() {
        return readOnly;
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
        return !discarded && localSequence > formalSequence;
    }

    public synchronized DraftHead latestHead() {
        return latestHead;
    }

    public synchronized boolean discarded() {
        return discarded;
    }

    /**
     * Reserve the next sequence immediately when an in-memory edit happens. The UI may then save
     * this immutable snapshot later, or skip the draft put and submit the current mark formally.
     */
    public synchronized DraftMark beginEdit() {
        if (readOnly) throw new IllegalStateException("指定版本只读");
        if (discarded) {
            throw new IllegalStateException("draft has been discarded");
        }
        return new DraftMark(draftId, ++localSequence);
    }

    /** Reserve the next sequence and persist one immutable edit snapshot. */
    public CompletionStage<Result<DraftHead>> store(Session session, Edit edit) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(edit, "edit");
        if (!accepts(session, edit)) return wrongOwner();
        try {
            return store(session, beginEdit(), edit);
        } catch (IllegalStateException closed) {
            return java.util.concurrent.CompletableFuture.completedFuture(PageResults.failed(
                    org.panelweft.api.Code.STATE_CONFLICT, "只读或已放弃的草稿不能暂存"));
        }
    }

    /** Persist an already reserved edit sequence without allocating another one. */
    public CompletionStage<Result<DraftHead>> store(Session session, DraftMark expected,
                                                     Edit edit) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(edit, "edit");
        if (!accepts(session, edit)) return wrongOwner();
        long expectedSequence = expected.sequence();
        synchronized (this) {
            // A simultaneous autosave could obtain an equal mark from submitMark(), but would
            // serialize the old order. Only the reserved mark itself may write during this put.
            if (readOnly || discarded || updatingOrder != null && updatingOrder != expected) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        PageResults.failed(org.panelweft.api.Code.STATE_CONFLICT,
                                "当前草稿不能暂存"));
            }
            if (!draftId.equals(expected.draft()) || expectedSequence > localSequence) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        PageResults.failed(org.panelweft.api.Code.INVALID_ARGUMENT,
                                "草稿序列不属于当前编辑"));
            }
        }
        CompletionStage<Result<DraftHead>> stored;
        try {
            stored = drafts.put(session, expected, edit);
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
                            || head.sequence() != expectedSequence
                            || expected == updatingOrder && (head.kind() != Kind.PAGE || head.base() != null)) {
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

    /** Explicitly abandon the whole current draft session after user confirmation. */
    public CompletionStage<Result<Unit>> discard(Session session) {
        Objects.requireNonNull(session, "session");
        if (owner != null && !owner.equals(session)) return java.util.concurrent.CompletableFuture.completedFuture(
                PageResults.failed(org.panelweft.api.Code.SESSION_INVALID, "草稿不属于当前会话"));
        if (readOnly) return java.util.concurrent.CompletableFuture.completedFuture(
                PageResults.failed(org.panelweft.api.Code.FORBIDDEN, "只读版本不能放弃草稿"));
        long through;
        synchronized (this) {
            if (pending != null || updatingOrder != null || PageCommand.find(session, draftId) != null) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        PageResults.failed(org.panelweft.api.Code.STATE_CONFLICT, "请先核对原保存"));
            }
            if (discarded) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        PageResults.ok(Unit.DONE));
            }
            through = localSequence;
        }
        CompletionStage<Result<Unit>> result;
        try {
            result = drafts.discard(session, new DraftMark(draftId, through));
            if (result == null) {
                return java.util.concurrent.CompletableFuture.completedFuture(PageResults.failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "放弃草稿没有返回结果"));
            }
        } catch (RuntimeException failure) {
            return java.util.concurrent.CompletableFuture.completedFuture(PageResults.failed(
                    org.panelweft.api.Code.PERSISTENCE_ERROR, "放弃草稿失败"));
        }
        return result.handle((saved, failure) -> {
            if (failure != null || saved == null) {
                return PageResults.failed(org.panelweft.api.Code.PERSISTENCE_ERROR,
                        "放弃草稿失败");
            }
            if (saved.status() == Status.OK) {
                synchronized (this) {
                    discarded = true;
                }
            }
            return saved;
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

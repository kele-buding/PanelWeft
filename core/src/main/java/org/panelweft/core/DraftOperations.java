package org.panelweft.core;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import org.panelweft.api.*;
import org.panelweft.core.WriteCoordinator.Operation;

import static org.panelweft.core.DraftCodec.persistent;
import static org.panelweft.core.DraftHandoff.*;
import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

public final class DraftOperations implements DraftService {
    private final WriteCoordinator writes;

    public DraftOperations(WriteCoordinator writes) {
        this.writes = writes;
    }

    static void verify() {
        DraftStore.verify();
    }

    @Override public CompletionStage<Result<Batch<DraftHead>>> list(Window window, AssetId asset) {
        return writes.read(window.query(), () -> DraftStore.list(window, asset));
    }

    @Override public CompletionStage<Result<Optional<Draft>>> read(Query query, DraftId id) {
        return writes.read(query, () -> ok(DraftStore.get(id)));
    }

    /** Per-coordinator calls whose immutable edit was already in flight when the save reached its commit point. */
    static final class InFlight {
        private final Set<Pending> active = new HashSet<>();

        synchronized Pending start(Session session, DraftMark mark) {
            var call = new Pending(session, mark);
            active.add(call);
            return call;
        }

        synchronized void end(Pending request) {
            active.remove(request);
        }

        synchronized void published(long op, Write write, DraftHandoff handoff) {
            for (var request : active) {
                if (request.session.equals(write.session()) && request.mark.draft().equals(handoff.id())
                        && request.mark.sequence() > write.submitted().sequence()) {
                    request.proof = new Proof(op, handoff);
                }
            }
        }
    }

    private record Proof(long op, DraftHandoff handoff) {}

    private static final class Pending {
        final Session session;
        final DraftMark mark;
        volatile Proof proof;

        Pending(Session session, DraftMark mark) {
            this.session = session;
            this.mark = mark;
        }
    }

    @Override public CompletionStage<Result<DraftHead>> put(Session session, DraftMark mark, Edit edit) {
        var pending = writes.drafts.start(session, mark);
        return writes.mutate(session, () -> put(pending, edit))
                .whenComplete((result, error) -> writes.drafts.end(pending));
    }

    private static Result<DraftHead> put(Pending request, Edit input) {
        DraftMark mark = request.mark;
        var floor = DraftStore.floor(mark.draft());
        if (mark.sequence() <= floor.through()) return fail(Code.STATE_CONFLICT);
        // A proof may have been prepared before a rollback. Verify its transaction actually committed.
        Proof proof = request.proof;
        if (proof != null && floor.lastOperation() == proof.op()) {
            Edit first = editor(mark.draft(), proof.handoff().submitted(), input);
            if (!sameBasis(first, input)) return fail(Code.STATE_CONFLICT);
            input = new DraftHandoff(mark.draft(), first, proof.handoff().receipt()).rebase(input);
        }
        if (!floor.accepts(mark.draft(), input)) return fail(Code.STATE_CONFLICT);
        var current = DraftStore.get(mark.draft()).orElse(null);
        Edit edit = persistent(input);
        if (current != null) {
            long sequence = current.head().sequence();
            if (sequence == mark.sequence()) {
                return current.edit().equals(edit) ? ok(current.head()) : fail(Code.STATE_CONFLICT);
            }
            if (sequence > mark.sequence() || !sameEditor(current.edit(), edit)) return fail(Code.STATE_CONFLICT);
        }
        if (!DraftReferences.valid(input)) return fail(Code.ILLEGAL_REFERENCE);
        if (input instanceof AssetEdit asset && asset.content() instanceof ImageContent) {
            Code error = ResourceOperations.protectDraft(request.session, mark, asset);
            if (error != null) return fail(error);
        }
        var head = DraftStore.store(mark, edit, Instant.now());
        if (current != null) ResourceOperations.releaseDraft(mark.draft(), current.head().sequence());
        return ok(head);
    }

    @Override public CompletionStage<Result<Unit>> discard(Session session, DraftMark through) {
        return writes.mutate(session, () -> {
            String id = through.draft().value().toString();
            if (DraftStore.floor(through.draft()).through() >= through.sequence()) return ok(Unit.DONE);
            if (!sql().query("SELECT 1 FROM operation WHERE draft_id=? AND status='UNKNOWN' LIMIT 1",
                    row -> true, id).isEmpty()) return fail(Code.STATE_CONFLICT);
            sql().update("UPDATE draft_floor SET through_seq=?,last_op=NULL WHERE id=?", through.sequence(), id);
            DraftStore.clear(through);
            return ok(Unit.DONE);
        });
    }

    /** A first shot may have been autosaved by its text editor and submitted in the full project order. */
    private static Edit editor(DraftId id, Edit edit, Edit prior) {
        if (edit instanceof ShotOrder order && prior instanceof AssetEdit asset && asset.kind() == Kind.SHOT) {
            for (var member : order.members()) {
                if (member.local().equals(id) && member.edit() != null) return member.edit();
            }
        }
        return edit;
    }

    /** Runs in the caller's business transaction. Any failure rolls back versions, draft, and resource holds together. */
    static Result<Receipt> submit(WriteCoordinator writes, Operation op, Write write, Edit edit,
                                  Supplier<Result<Receipt>> save) {
        DraftMark mark = write.submitted();
        if (mark == null) return fail(Code.INVALID_ARGUMENT);
        DraftId id = mark.draft();
        var floor = DraftStore.floor(id);
        if (mark.sequence() <= floor.through() || !floor.accepts(id, edit)) return fail(Code.STATE_CONFLICT);
        var prior = DraftStore.get(id).orElse(null);
        Edit submitted = prior == null ? edit : editor(id, edit, prior.edit());
        if (prior != null) {
            long sequence = prior.head().sequence();
            if (!sameEditor(submitted, prior.edit())
                    || sequence == mark.sequence() && !prior.edit().equals(persistent(submitted))
                    || sequence > mark.sequence() && !sameBasis(submitted, prior.edit())) {
                return fail(Code.STATE_CONFLICT);
            }
        }
        var result = save.get();
        if (result.status() != Status.OK) return result;
        var handoff = new DraftHandoff(id, submitted, result.value());
        var binding = handoff.bound();
        sql().update("UPDATE draft_floor SET through_seq=?,bound_id=?,last_op=? WHERE id=?",
                mark.sequence(), binding == null ? null : LinkRepository.id(binding), op.seq(), id.value().toString());
        DraftStore.clear(mark);
        if (prior != null && prior.head().sequence() > mark.sequence()) {
            var rebased = handoff.rebase(prior.edit());
            DraftStore.store(new DraftMark(id, prior.head().sequence()), rebased, prior.head().savedAt());
        }
        writes.drafts.published(op.seq(), write, handoff);
        return result;
    }
}

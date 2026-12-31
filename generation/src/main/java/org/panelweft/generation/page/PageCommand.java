package org.panelweft.generation.page;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.*;

/**
 * Frozen swap/order identity. Services share only in-flight exclusions and confirmed draft
 * floors within a live session. Values must not retain that session. Core owns durable recovery.
 */
record PageCommand(OpKey key, DraftMark mark, AssetId asset, Edit edit, UUID step, Boolean changed) {
    private enum Owner { ACTIVE, DETACHED }
    private record Saved(long sequence, OpKey key) {}
    private static final Map<Session, Map<PageCommand, Owner>> ACTIVE = new WeakHashMap<>();
    private static final Map<Session, Map<DraftId, Saved>> SAVED = new WeakHashMap<>();

    static PageCommand freeze(Write write, Edit edit, boolean changed) {
        Action action = edit instanceof Swap ? Action.REPLACE_SLOTS : Action.ORDER_PAGES;
        return new PageCommand(new OpKey(write.session().project(), action, write.id()), write.submitted(),
                edit instanceof Swap swap ? swap.page().asset() : null, edit, write.step(), changed);
    }

    static synchronized PageCommand find(Session session, DraftId draft) {
        for (var original : ACTIVE.getOrDefault(session, Map.of()).keySet()) {
            if (original.mark.draft().equals(draft)) return original;
        }
        return null;
    }

    static synchronized boolean busy(Session session, AssetId asset) {
        return ACTIVE.getOrDefault(session, Map.of()).keySet().stream()
                .anyMatch(item -> Objects.equals(asset, item.asset));
    }

    boolean saved(Session session) {
        synchronized (PageCommand.class) {
            return new Saved(mark.sequence(), key).equals(SAVED.getOrDefault(session, Map.of()).get(mark.draft()));
        }
    }

    Result<Unit> reserve(Session session) {
        synchronized (PageCommand.class) {
            var saved = SAVED.getOrDefault(session, Map.of()).get(mark.draft());
            if (saved != null && saved.sequence() >= mark.sequence()) {
                return PageResults.failed(Code.STATE_CONFLICT, "本次草稿已正式提交，请重新读取");
            }
            var active = ACTIVE.computeIfAbsent(session, ignored -> new HashMap<>());
            if (busy(session, asset) || find(session, mark.draft()) != null
                    || active.keySet().stream().anyMatch(item -> item.key.equals(key))) {
                return PageResults.unknown("上次提交尚待原操作核对，未再次提交");
            }
            active.put(this, Owner.ACTIVE);
            return PageResults.ok(Unit.DONE);
        }
    }

    boolean sameIdentity(PageCommand other) {
        return key.equals(other.key) && mark.equals(other.mark) && Objects.equals(asset, other.asset);
    }

    /** A closed tab may release ownership, never the write guard. Reattach only via Core.pending. */
    void detach(Session session) {
        synchronized (PageCommand.class) {
            if (find(session, mark.draft()) == this) ACTIVE.get(session).put(this, Owner.DETACHED);
        }
    }

    // The project inbox may have acknowledged a detached operation while this tab was closed.
    // Recover its exact in-session key even if it no longer appears in the undelivered list.
    static synchronized PageCommand detached(Session session, AssetId asset) {
        for (var item : ACTIVE.getOrDefault(session, Map.of()).entrySet()) {
            if (item.getValue() == Owner.DETACHED && Objects.equals(asset, item.getKey().asset)) {
                return item.getKey();
            }
        }
        return null;
    }

    static synchronized PageCommand attach(Session session, PageCommand recorded) {
        var active = ACTIVE.computeIfAbsent(session, ignored -> new HashMap<>());
        var original = find(session, recorded.mark.draft());
        if (original != null) {
            if (!original.sameIdentity(recorded) || active.get(original) != Owner.DETACHED) return null;
        } else if (busy(session, recorded.asset)) {
            return null;
        } else {
            original = recorded;
        }
        active.put(original, Owner.ACTIVE);
        return original;
    }

    /** Pure read. A late dialog query cannot release a tab's reservation. */
    CompletionStage<Result<Receipt>> lookup(Session session, AssetCommandService commands) {
        if (!key.project().equals(session.project())) {
            return java.util.concurrent.CompletableFuture.completedFuture(PageResults.unknown("原操作不属于当前项目"));
        }
        return PageBatches.safe(() -> commands.receipt(new Query(session, UUID.randomUUID()), key),
                "回执读取失败").thenApply(reply -> {
            if (reply.status() != Status.OK || !key.equals(reply.value().key())) {
                return PageResults.unknown("无法核对原提交，已保留原操作号");
            }
            return verified(reply.value().outcome());
        });
    }

    Result<Receipt> verified(Result<Receipt> result) {
        if (result.status() != Status.OK) return result;
        Receipt receipt = result.value();
        if (!key.equals(receipt.key()) || changed != null && changed != receipt.changed() || !matches(receipt)) {
            return PageResults.unknown("回执与原操作不符，已保留原操作号");
        }
        return result;
    }

    private boolean matches(Receipt receipt) {
        if (key.action() == Action.ORDER_PAGES) {
            return receipt.versions().isEmpty() && receipt.structureRevision() != null
                    && (!(edit instanceof PageOrder order)
                    || receipt.structureRevision() == order.revision() + (receipt.changed() ? 1 : 0));
        }
        if (key.action() != Action.REPLACE_SLOTS || receipt.versions().size() != 1
                || !receipt.changed() || receipt.structureRevision() != null) return false;
        var binding = receipt.versions().getFirst();
        return binding.versionNumber() > 1 && mark.draft().equals(binding.local()) && asset.equals(binding.saved().asset())
                && (!(edit instanceof Swap swap) || !binding.saved().equals(swap.page()));
    }

    Result<Receipt> finish(Session session, PageDraftCoordinator drafts, Result<Receipt> reply) {
        var result = verified(reply);
        if (result.status() == Status.UNKNOWN) return result;
        synchronized (PageCommand.class) {
            if (find(session, mark.draft()) == this) {
                if (result.status() == Status.OK) {
                    SAVED.computeIfAbsent(session, ignored -> new HashMap<>()).merge(mark.draft(),
                            new Saved(mark.sequence(), key), (a, b) -> a.sequence() > b.sequence() ? a : b);
                }
                ACTIVE.get(session).remove(this);
            } else if (result.status() == Status.OK && !saved(session)) {
                return PageResults.unknown("原操作已由其他核对处理");
            }
        }
        if (drafts != null && result.status() == Status.OK && drafts.formalSequence() < mark.sequence()) {
            drafts.formalSaveSucceeded(mark);
        }
        return result;
    }
}

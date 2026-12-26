package org.panelweft.core;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Supplier;
import org.panelweft.api.*;
import org.panelweft.persistence.ProjectTransactions;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;

/** Separate acceptance from business commit so an interrupted command is always discoverable. */
public final class WriteCoordinator {
    private final ProjectTransactions transactions;
    private final Supplier<Optional<Session>> active;
    private final EventBus events;
    private int submitting;
    private boolean paused;

    public WriteCoordinator(ProjectTransactions transactions, Supplier<Optional<Session>> active, EventBus events) {
        this.transactions = transactions;
        this.active = active;
        this.events = events;
    }

    private boolean current(Session session) {
        return active.get().filter(session::equals).isPresent();
    }

    /** Cover the entire two-transaction window, including off-thread hashing and event dispatch. */
    public synchronized boolean pauseIfIdle() {
        if (paused || submitting != 0) return false;
        paused = true;
        return true;
    }

    public synchronized void resume() {
        paused = false;
    }

    private synchronized void completed() {
        submitting--;
    }

    <T> CompletionStage<Result<T>> read(Query query, Supplier<Result<T>> work) {
        var session = query.session();
        if (!current(session)) return completedFuture(fail(Code.SESSION_INVALID));
        return transactions.read(session.project().value(), session.id().value(), work)
                .exceptionally(Results::storageFailure);
    }

    public CompletionStage<Result<List<PendingOperation>>> pending(Session session) {
        return read(new Query(session, UUID.randomUUID()), () -> ok(OperationRepository.pending(session.project())));
    }

    public CompletionStage<Result<Unit>> acknowledge(Session session, OpKey key, Status status) {
        if (!current(session) || !session.project().equals(key.project())) {
            return completedFuture(fail(Code.SESSION_INVALID));
        }
        if (key.action() == Action.CREATE_PROJECT) return completedFuture(fail(Code.STATE_CONFLICT));
        return transactions.write(session.project().value(), session.id().value(),
                () -> OperationRepository.acknowledge(key, status), result -> result.status() == Status.OK)
                .exceptionally(Results::storageFailure);
    }

    CompletionStage<Result<Lookup>> receipt(Query query, OpKey key) {
        if (!query.session().project().equals(key.project())) return completedFuture(fail(Code.SESSION_INVALID));
        return read(query, () -> {
            var entry = OperationRepository.find(key);
            return ok(new Lookup(key, entry == null ? fail(Code.PENDING) : entry.result()));
        });
    }

    record Operation(long seq, OpKey key, Problem prior) {
        boolean confirms(List<Ref> matches) {
            return prior != null && prior.matches().equals(matches);
        }
    }

    private record Acceptance(Operation owner, Result<Receipt> replay, boolean inserted) {}

    CompletionStage<Result<Receipt>> execute(Write write, Action action, AssetId asset, Object intent,
                                              Function<Operation, Result<Receipt>> work) {
        var session = write.session();
        synchronized (this) {
            if (!current(session)) return completedFuture(fail(Code.SESSION_INVALID));
            if (paused) return completedFuture(fail(Code.RESOURCE_BUSY));
            submitting++;
        }
        var key = new OpKey(session.project(), action, write.id());
        // Hash the frozen request off the FX and writer threads. Confirmation changes the full
        // digest, while the separate basis must still match the original CHECK exactly.
        return CompletableFuture.supplyAsync(() -> "text-v1:" + OperationRepository.digest(
                        action, asset, intent, write.submitted(), write.step()))
                .thenCompose(basis -> transactions.write(session.project().value(), session.id().value(),
                        () -> accept(write, key, asset, basis), Acceptance::inserted))
                .thenCompose(accepted -> accepted.replay() != null
                        ? completedFuture(accepted.replay()) : apply(session, accepted.owner(), work))
                .exceptionally(Results::storageFailure)
                .whenComplete((ignored, error) -> completed());
    }

    private Acceptance accept(Write write, OpKey key, AssetId asset, String basis) {
        String digest = OperationRepository.digest(basis, write.confirmed());
        var entry = OperationRepository.find(key);
        if (entry != null) {
            return new Acceptance(null,
                    entry.digest().equals(digest) ? entry.result() : fail(Code.OPERATION_MISMATCH), false);
        }
        if (OperationRepository.reserved(key.action(), write.submitted(), asset, basis)) {
            return new Acceptance(null, fail(Code.STATE_CONFLICT), false);
        }
        var evidence = write.confirmed();
        Problem prior = null;
        if (evidence != null) {
            var check = OperationRepository.find(new OpKey(key.project(), key.action(), evidence.prior()));
            if (check != null && check.status() == Status.CHECK && check.basis().equals(basis)) {
                prior = check.result().problem();
            }
        }
        long seq = OperationRepository.accept(key, digest, basis, write.submitted(), asset, write.step());
        boolean invalidEvidence = evidence != null && (prior == null || prior.code() != Code.DUPLICATE_NAME
                || !evidence.equals(prior.evidence()));
        if (invalidEvidence || write.step() != null) {
            Result<Receipt> rejected = fail(write.step() == null ? Code.OPERATION_MISMATCH : Code.STATE_CONFLICT);
            OperationRepository.finish(seq, rejected.status(), rejected.problem());
            // Persist the rejection as a terminal result without executing any business work.
            return new Acceptance(null, rejected, true);
        }
        return new Acceptance(new Operation(seq, key, prior), null, true);
    }

    private CompletionStage<Result<Receipt>> apply(Session session, Operation op,
                                                    Function<Operation, Result<Receipt>> work) {
        return transactions.write(session.project().value(), session.id().value(), () -> {
            var state = OperationRepository.find(op.key());
            if (state == null || state.seq() != op.seq() || state.status() != Status.UNKNOWN) {
                throw new IllegalStateException("Lost operation ownership");
            }
            var result = work.apply(op);
            if (result.status() == Status.OK) {
                if (!op.key().equals(result.value().key())) throw new IllegalStateException("Wrong receipt");
                OperationRepository.commit(op.seq(), result.value());
            }
            return result;
        }, result -> result.status() == Status.OK).exceptionally(Results::storageFailure)
                .thenCompose(result -> {
                    if (result.status() == Status.OK) {
                        if (result.value().changed()) publish(session, result.value());
                        return completedFuture(result);
                    }
                    if (result.status() == Status.UNKNOWN || result.problem().code() == Code.SESSION_INVALID) {
                        return completedFuture(Results.<Receipt>fail(Code.PENDING));
                    }
                    // commitIf=false or a confirmed rollback. Only return the rejection once durable.
                    return transactions.write(session.project().value(), session.id().value(), () -> {
                        OperationRepository.finish(op.seq(), result.status(), result.problem());
                        return result;
                    }, ignored -> true).exceptionally(error -> fail(Code.PENDING));
                });
    }

    private void publish(Session session, Receipt receipt) {
        List<Topic> topics = switch (receipt.key().action()) {
            case SET_ACTIVE -> List.of(Topic.ASSET_STATE_CHANGED);
            case SWITCH_VERSION -> List.of(Topic.CURRENT_CHANGED);
            default -> List.of(Topic.VERSION_CREATED, Topic.CURRENT_CHANGED);
        };
        for (var binding : receipt.versions()) {
            for (var topic : topics) {
                try {
                    events.publish(new Event(UUID.randomUUID(), session, topic, receipt.recorded(),
                            receipt.key(), binding.saved(), null, null, null));
                } catch (RuntimeException ignored) {
                    // The committed result is authoritative even when notification fails.
                }
            }
        }
    }
}

package org.panelweft.core;

import java.util.*;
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
    final DraftOperations.InFlight drafts = new DraftOperations.InFlight();
    private final ProjectTransactions transactions;
    private final Supplier<Optional<Session>> active;
    private final EventBus events;
    private final ResourceOperations resources;
    private int submitting;
    private boolean paused;

    public WriteCoordinator(ProjectTransactions transactions, Supplier<Optional<Session>> active, EventBus events) {
        this(transactions, active, events, null);
    }

    public WriteCoordinator(ProjectTransactions transactions, Supplier<Optional<Session>> active, EventBus events,
                            ResourceOperations resources) {
        this.resources = resources;
        this.transactions = transactions;
        this.active = active;
        this.events = events;
    }

    boolean current(Session session) {
        return active.get().filter(session::equals).isPresent();
    }

    /** Cover the entire two-transaction window, including off-thread hashing and event dispatch. */
    public synchronized boolean pauseIfIdle() {
        if (paused || submitting != 0) return false;
        paused = true;
        return true;
    }

    synchronized boolean pausedFor(Session session) {
        return paused && submitting == 0 && current(session);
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

    /** Short, non-journalled writes (draft and lease changes) also guard session handover. */
    <T> CompletionStage<Result<T>> mutate(Session session, Supplier<Result<T>> work) {
        synchronized (this) {
            if (!current(session)) return completedFuture(fail(Code.SESSION_INVALID));
            if (paused) return completedFuture(fail(Code.RESOURCE_BUSY));
            submitting++;
        }
        try {
            return transactions.write(session.project().value(), session.id().value(), work,
                    result -> result.status() == Status.OK).exceptionally(Results::storageFailure)
                    .whenComplete((ignored, error) -> completed());
        } catch (RuntimeException error) {
            completed();
            return completedFuture(storageFailure(error));
        }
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

    record Operation(long seq, OpKey key, Problem prior, Map<DraftId, Ref> allocated,
                     Set<IssueRepository.Notice> notices, List<Step> steps) {
        Operation(long seq, OpKey key, Problem prior) {
            this(seq, key, prior, new HashMap<>(), new LinkedHashSet<>(), new ArrayList<>());
        }

        // Keep the same IDs for projection, retries and commit. A non-draft operation has one null key.
        Ref allocate(DraftId local, Ref base) {
            return allocated.computeIfAbsent(local, ignored -> new Ref(
                    base == null ? new AssetId(UUID.randomUUID()) : base.asset(), new VersionId(UUID.randomUUID())));
        }

        boolean confirms(List<Ref> matches) {
            return prior != null && prior.matches().equals(matches);
        }
    }

    record Acceptance(Operation owner, Result<Receipt> replay, boolean inserted) {}

    CompletionStage<Result<Receipt>> execute(Write write, Action action, AssetId asset, Object intent,
                                              Function<Operation, Result<Receipt>> work) {
        return execute(write, action, asset, intent, work, null);
    }

    CompletionStage<Result<Receipt>> execute(Write write, Action action, AssetId asset, Object intent,
                                              Function<Operation, Result<Receipt>> work,
                                              CandidateTransactions joint) {
        var session = write.session();
        synchronized (this) {
            if (!current(session)) return completedFuture(fail(Code.SESSION_INVALID));
            if (paused) return completedFuture(fail(Code.RESOURCE_BUSY));
            submitting++;
        }
        var key = new OpKey(session.project(), action, write.id());
        // Hash the frozen request off the FX and writer threads. Confirmation changes the full
        // digest, while the separate basis must still match the original CHECK exactly.
        return CompletableFuture.supplyAsync(() -> joint != null ? joint.prepareBasis()
                        : textBasis(action, asset, intent, write.submitted(), write.step()))
                .thenCompose(basis -> transactions.write(session.project().value(), session.id().value(),
                        () -> joint != null ? joint.accept(basis) : accept(write, key, asset, basis, intent),
                        Acceptance::inserted))
                .thenCompose(accepted -> accepted.replay() != null
                        ? completedFuture(accepted.replay())
                        : preflight(session, intent).thenCompose(check ->
                                apply(session, accepted.owner(), write, intent, check, work, joint))
                                .exceptionally(error -> fail(Code.PENDING)))
                .exceptionally(Results::storageFailure)
                .whenComplete((ignored, error) -> completed());
    }

    static String textBasis(Action action, AssetId asset, Object intent, DraftMark submitted, UUID step) {
        return "text-v1:" + OperationRepository.digest(action, asset, canonical(intent), submitted, step);
    }

    private static Object canonical(Object intent) {
        if (!(intent instanceof NovelEdit n)) return intent;
        // Set iteration order differs between JVMs.
        return new Object[]{n.base(), n.name(), n.source(), n.chapters(), n.removed().stream()
                .sorted(java.util.Comparator.comparing(AssetId::value)).toList(), n.sourceNote(), n.changeNote()};
    }

    private CompletionStage<Result<Unit>> preflight(Session session, Object intent) {
        if (resources != null && intent instanceof Feedback feedback
                && (feedback.fact() == Fact.STARTED || feedback.fact() == Fact.READY_TO_ACCEPT)) {
            return transactions.read(session.project().value(), session.id().value(), () -> PlanRepository.resources(feedback))
                    .thenCompose(ids -> ids.isEmpty() ? completedFuture(ok(Unit.DONE)) : resources.preflight(session, ids));
        }
        if (resources == null && intent instanceof CandidateCommand) return completedFuture(fail(Code.RESOURCE_UNREADABLE));
        if (intent instanceof Incoming item) intent = List.of(item.image());
        if (intent instanceof Adoption item) intent = List.of(item.selected().image());
        return resources == null ? completedFuture(ok(Unit.DONE)) : resources.preflight(session, intent);
    }

    private Acceptance accept(Write write, OpKey key, AssetId asset, String basis, Object intent) {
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
        UUID step = intent instanceof Feedback feedback ? feedback.step() : write.step();
        long seq = OperationRepository.accept(key, digest, basis, write.submitted(), asset, step);
        boolean invalidEvidence = evidence != null && (prior == null || prior.code() != Code.DUPLICATE_NAME
                || !evidence.equals(prior.evidence()));
        OperationRepository.locate(seq, key, intent);
        Code reservation = PlanOperations.reserve(seq, step, key.action());
        if (reservation == null) reservation = ResourceOperations.reserve(seq, write, intent);
        if (invalidEvidence || reservation != null) {
            Result<Receipt> rejected = fail(invalidEvidence ? Code.OPERATION_MISMATCH : reservation);
            OperationRepository.finish(seq, rejected.status(), rejected.problem());
            // Persist the rejection as a terminal result without executing any business work.
            return new Acceptance(null, rejected, true);
        }
        return new Acceptance(new Operation(seq, key, prior), null, true);
    }

    private CompletionStage<Result<Receipt>> apply(Session session, Operation op, Write write, Object intent,
                                                    Result<Unit> check,
                                                    Function<Operation, Result<Receipt>> work,
                                                    CandidateTransactions joint) {
        var prepared = check.status() == Status.OK
                ? DependencyPlan.prepare(transactions, resources, op, write, intent)
                : completedFuture(DependencyPlan.NONE);
        return prepared.thenCompose(plan -> PlanChange.prepare(transactions, write, op, intent).thenCompose(change ->
                transactions.write(session.project().value(), session.id().value(), () -> {
            var state = OperationRepository.find(op.key());
            if (state == null || state.seq() != op.seq() || state.status() != Status.UNKNOWN) {
                throw new IllegalStateException("Lost operation ownership");
            }
            if (check.status() != Status.OK) return new Result<Receipt>(check.status(), null, check.problem());
            if (!plan.current() || !change.current()) return null;
            // Adoption must still collect both current input and target differences before rejecting.
            if (change.rejection() != null && !(intent instanceof Adoption)) return change.rejection();
            var result = intent instanceof Edit edit
                    ? DraftOperations.submit(this, op, write, edit, () -> work.apply(op)) : work.apply(op);
            if (result.status() == Status.OK) result = plan.finish(op, intent, result.value());
            if (result.status() == Status.OK) result = change.mutation().finish(op, result.value());
            if (result.status() == Status.OK) {
                if (!op.key().equals(result.value().key())) throw new IllegalStateException("Wrong receipt");
                OperationRepository.commit(op.seq(), result.value());
                // The receipt is still provisional. A declined B link rolls back every Core row too.
                if (joint != null) return joint.link(result);
            }
            return result;
        }, result -> result != null && result.status() == Status.OK))).exceptionally(Results::storageFailure)
                .thenCompose(result -> {
                    // The snapshot was superseded before any mutation. Retry on the original acceptance.
                    if (result == null) return apply(session, op, write, intent, check, work, joint);
                    if (result.status() == Status.OK) {
                        if (result.value().changed()) publish(session, op, result.value());
                        if (joint != null) joint.notifyCommitted(events, result.value());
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

    void publishSteps(Session session, OpKey cause, List<Step> steps) {
        for (var step : steps) {
            try {
                events.publish(new Event(UUID.randomUUID(), session, Topic.STEP_CHANGED, java.time.Instant.now(),
                        cause, step.result(), step.spec().id(), step.task(), null));
            } catch (RuntimeException ignored) {
                // Reopening the plan reads the authoritative committed revision.
            }
        }
    }

    private void publish(Session session, Operation operation, Receipt receipt) {
        publishSteps(session, receipt.key(), operation.steps());
        for (var notice : operation.notices()) {
            try {
                events.publish(notice.event(session, receipt.key()));
            } catch (RuntimeException ignored) {
                // The committed issue remains visible to the next query.
            }
        }
        if (receipt.structureRevision() != null) {
            try {
                events.publish(new Event(UUID.randomUUID(), session, Topic.ORDER_CHANGED, receipt.recorded(),
                        receipt.key(), null, session.project().value(), null, null));
            } catch (RuntimeException ignored) {
                // Refresh from the authoritative order if the listener fails.
            }
        }
        List<Topic> topics = switch (receipt.key().action()) {
            case CORRECT -> List.of(Topic.LINKS_CHANGED);
            case REVIEW, RECHECK, ORDER_PAGES -> List.of();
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

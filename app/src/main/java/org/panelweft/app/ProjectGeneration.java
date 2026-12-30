package org.panelweft.app;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import org.panelweft.api.*;
import org.panelweft.core.CandidateTransactions;
import org.panelweft.core.WriteCoordinator;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.GenerationPort;
import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.candidate.CandidateParticipantImpl;
import org.panelweft.generation.candidate.CandidateViewAssembler;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.GenerationSchema;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.persistence.Migration;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;

/** One per runtime. The synchronous participant is available before the service it calls back into. */
final class ProjectGeneration implements GenerationModule, GenerationPort {
    private final GenerationRepository repository = new GenerationRepository();
    private final CandidateParticipant participant = new CandidateParticipantImpl(repository,
            java.time.Clock.systemUTC(), CandidateTransactions::matchesImage);
    private Services services;
    private ProjectTxSupport transactions;
    private LocalGeneration active;
    private int running;
    private boolean paused;

    @Override public List<Migration> migrations() { return GenerationSchema.migrations(); }
    @Override public CandidateParticipant participant() { return participant; }

    @Override public GenerationPort connect(Services services) {
        if (this.services != null) throw new IllegalStateException("Generation already bound");
        this.services = services;
        transactions = new ProjectTxSupport(services.transactions());
        return this;
    }

    @Override public CompletionStage<Result<Unit>> resume(Session session) {
        var context = services.context().get();
        if (context == null || !context.session().equals(session)) return completedFuture(fail(Code.SESSION_INVALID));
        synchronized (this) {
            // A refused handover must leave the original preview and in-flight work intact.
            if (active != null) return completedFuture(active.session().equals(session)
                    ? ok(Unit.DONE) : fail(Code.RESOURCE_BUSY));
        }
        return CompletableFuture.supplyAsync(() -> {
            var local = new LocalGeneration(session, context.project().directory().resolve(".generation-responses"),
                    repository, transactions, services.assets(), services.commands(), services.resources(),
                    services.candidates(), services.platform(), services.credentials(),
                    services.retainCheck());
            synchronized (this) {
                if (services.context().get() != context) return org.panelweft.core.Results.<Unit>fail(Code.SESSION_INVALID);
                if (active == null) active = local;
                return ok(Unit.DONE);
            }
        });
    }

    @Override public synchronized CompletionStage<Result<Unit>> quiesce(Session session, boolean detachConfirmed) {
        if (active != null && !session.equals(active.session())) return completedFuture(fail(Code.SESSION_INVALID));
        if (paused || running != 0 || active != null && active.hasPendingResponse()) {
            return completedFuture(fail(Code.STATE_CONFLICT));
        }
        active = null;
        return completedFuture(ok(Unit.DONE));
    }

    /** Manual Core recovery keeps this session and all its preview identities. */
    synchronized boolean pauseIfIdle() {
        // Keep any unconfirmed response in memory through refresh. Closing still requires handoff.
        if (paused || running != 0) return false;
        paused = true;
        return true;
    }

    synchronized void unpause() { paused = false; }

    /** Cover all stages, including file I/O between short transactions. Cancelling a waiter cannot detach the writer. */
    <T> CompletionStage<Result<T>> execute(Session session, Function<LocalGeneration, CompletionStage<Result<T>>> work) {
        LocalGeneration local;
        synchronized (this) {
            local = active;
            if (local == null || !session.equals(local.session()) || services.context().get() == null) {
                return completedFuture(fail(Code.SESSION_INVALID));
            }
            if (paused) return completedFuture(fail(Code.RESOURCE_BUSY));
            running++;
        }
        try {
            return work.apply(local).whenComplete((value, failure) -> finished())
                    .toCompletableFuture().minimalCompletionStage();
        } catch (RuntimeException | Error failure) {
            finished();
            throw failure;
        }
    }

    private synchronized void finished() { running--; }

    @Override public CompletionStage<Result<TaskView>> status(Query query, TaskId task) {
        return execute(query.session(), local -> local.status(task));
    }

    /** A displayed receipt alone is insufficient if the candidate or local failure cleanup is still pending. */
    CompletionStage<Boolean> applyRetain(Session session, PendingOperation pending, Result<Receipt> displayed) {
        var key = pending.key();
        if (key.action() != Action.RETAIN || !session.project().equals(key.project())
                || (displayed.status() != Status.OK && displayed.status() != Status.FAILED)) {
            return completedFuture(false);
        }
        if (displayed.status() == Status.OK && (!key.equals(displayed.value().key())
                || !displayed.value().objects().equals(List.of(pending.candidate().value())))) {
            return completedFuture(false);
        }
        return execute(session, local -> transactions.read(session,
                () -> repository.findCandidate(session, pending.candidate())).thenCompose(candidate -> {
            if (candidate == null || !key.id().equals(candidate.retainOperationId())
                    || !candidate.resourceId().equals(pending.resource())
                    || !candidate.taskId().value().equals(pending.subject())) {
                return completedFuture(org.panelweft.core.Results.<CandidateView>fail(Code.STATE_CONFLICT));
            }
            return local.reconcileRetained(candidate.candidateId());
        })).thenApply(result -> result.status() == Status.OK
                ? displayed.status() == Status.OK && result.value().image().equals(pending.resource())
                : displayed.status() == Status.FAILED && displayed.problem().equals(result.problem()))
                .exceptionally(error -> false);
    }

    @FunctionalInterface
    interface Recovery {
        Recovery NONE = () -> completedFuture(ok(Unit.DONE));
        CompletionStage<Result<Unit>> run();
    }

    /** Called in one project transaction with admissions paused. Do not wait or start I/O here. */
    synchronized Result<Recovery> planRecovery(Session session, WriteCoordinator writes) {
        var local = active;
        if (!paused || local == null || !local.session().equals(session)) return fail(Code.SESSION_INVALID);
        if (!local.confirmStoredResponse()) return fail(Code.RESOURCE_BUSY);
        var row = repository.interruptedDelivery(session);
        if (row == null) return ok(Recovery.NONE);
        if (!repository.hasSuccessfulResponseEvidence(session, row.taskId(), row.attemptNo())) {
            return fail(Code.PENDING);
        }
        if (row.retainOperationId() == null) {
            if (!CandidateTransactions.canRestartPreparation(writes, session, row.candidateId(),
                    row.taskId(), row.attemptNo(), row.downloadedSha256())) return fail(Code.PENDING);
            if (row.state() == CandidateRecord.State.PREPARING
                    && !session.id().value().equals(repository.preparationOwner(session, row))
                    && !repository.retirePreparationClaim(session, row)) return fail(Code.PENDING);
            return ok(() -> local.recoverPreparation(row.taskId(), row.attemptNo()).thenCompose(prepared -> {
                if (prepared.status() != Status.OK) return recoveryResult(session, row, prepared);
                if (!prepared.value().candidateId().equals(row.candidateId())) return completedFuture(fail(Code.PENDING));
                return local.retain(row.candidateId()).thenCompose(result -> recoveryResult(session, row, result));
            }));
        }
        if (row.state() != CandidateRecord.State.RETAIN_PENDING) return fail(Code.PENDING);
        var attempt = repository.findAttempt(session, row.taskId(), row.attemptNo());
        if (attempt.deliveryState() != AttemptRecord.DeliveryState.READY || row.access() != Access.AVAILABLE
                || row.preparationId() == null || row.resourceId() == null
                || repository.preparationUsedByOtherCandidate(session, row.candidateId(), row.preparationId())
                || new CandidateViewAssembler(repository).assemble(session, row).status() != Status.OK) {
            return fail(Code.PENDING);
        }
        var write = new Write(session, row.retainOperationId(), null, null, null);
        var item = new Incoming(row.taskId(), row.attemptNo(), row.ordinal(), row.candidateId(),
                row.resourceId(), row.preparationId());
        var decision = CandidateTransactions.recoverRetain(writes, write, item,
                repository.preparationOwner(session, row), row.downloadedSha256());
        if (decision == CandidateTransactions.Recovery.UNVERIFIED) return fail(Code.PENDING);
        // Resume the normal writer before invoking Core. Its previous()/reserve() arbitrate
        // any late submission on the same key. B and the project handover stay paused throughout.
        return ok(() -> {
            CompletionStage<?> submission = decision == CandidateTransactions.Recovery.CONTINUE
                    ? services.candidates().retain(write, item) : completedFuture(null);
            return submission.thenCompose(ignored -> local.reconcileRetained(row.candidateId()))
                    .thenCompose(result -> recoveryResult(session, row, result));
        });
    }

    private CompletionStage<Result<Unit>> recoveryResult(Session session, CandidateRecord row, Result<?> result) {
        if (result.status() == Status.OK) return completedFuture(ok(Unit.DONE));
        if (result.status() == Status.UNKNOWN) return completedFuture(fail(Code.PENDING));
        // A verified non-commit is a successful check only after B has actually closed the attempt.
        return transactions.read(session, () -> {
            var candidate = repository.findCandidate(session, row.candidateId());
            var attempt = repository.findAttempt(session, row.taskId(), row.attemptNo());
            if (attempt.phase() != AttemptRecord.Phase.CLOSED) return fail(Code.PENDING);
            return switch (candidate.state()) {
                case RETAIN_FAILED -> ok(Unit.DONE);
                case UNREADABLE -> fail(Code.RESOURCE_UNREADABLE);
                default -> fail(Code.PENDING);
            };
        });
    }

    /** Only reconcile an existing local retain. There is no remote query, cancel or redispatch adapter here. */
    @Override public CompletionStage<Result<TaskView>> reconcile(Session session, TaskId task, int attempt) {
        return execute(session, local -> transactions.read(session, () -> {
            var current = repository.findTask(session, task);
            return current != null && current.currentAttemptNo() == attempt
                    ? repository.findCandidate(session, task, attempt, 1) : null;
        }).thenCompose(candidate -> {
            if (candidate == null) return completedFuture(fail(Code.STATE_CONFLICT));
            if (candidate.retainOperationId() == null) return completedFuture(fail(Code.PENDING));
            return local.reconcileRetained(candidate.candidateId()).thenCompose(applied ->
                    applied.status() == Status.OK ? local.status(task)
                            : completedFuture(new Result<TaskView>(applied.status(), null, applied.problem())));
        }));
    }
}

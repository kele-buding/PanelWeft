package org.panelweft.app;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import org.panelweft.api.*;
import org.panelweft.core.CandidateTransactions;
import org.panelweft.core.WriteCoordinator;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.provider.BailianImageProvider;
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
import org.panelweft.generation.workspace.GenerationWorkspace;
import org.panelweft.persistence.Migration;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;

/** One per runtime. The synchronous participant is available before the service it calls back into. */
final class ProjectGeneration implements GenerationModule, GenerationPort {
    private final GenerationRepository repository = new GenerationRepository();
    private final CandidateParticipant participant = new CandidateParticipantImpl(repository,
            java.time.Clock.systemUTC(), CandidateTransactions::matchesImage);
    private final ImageServices images;
    private Services services;

    ProjectGeneration() { this(ImageServices.production()); }

    ProjectGeneration(ImageServices images) { this.images = images; }

    /** Immediately invalidate the worker gate. The owning workspace checks its FX session again. */
    synchronized void configurationChanged(ServiceSetting setting) {
        if (active != null) active.configurationChanged();
        if (workspace != null) workspace.configurationChanged(setting);
    }

    private ProjectTxSupport transactions;
    private LocalGeneration active;
    private GenerationWorkspace workspace;
    private LocalGeneration.Recovery recovery;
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

    synchronized Optional<GenerationWorkspace> workspace(ProjectService projects, FxWorkbench host) {
        var context = services.context().get();
        if (context == null || paused || recovery != null || !bound(context.session())) {
            return Optional.empty();
        }
        if (workspace == null) {
            workspace = new GenerationWorkspace(active, repository, transactions, services.assets(),
                    services.commands(), services.resources(), services.candidates(), projects, services.plans(), host);
        }
        return Optional.of(workspace);
    }

    synchronized boolean bound(Session session) {
        return active != null && active.session().equals(session);
    }

    @Override public synchronized CompletionStage<Result<Unit>> resume(Session session) {
        var context = services.context().get();
        if (context == null || !context.session().equals(session)) return completedFuture(fail(Code.SESSION_INVALID));
        if (active != null) {
            if (!bound(session) || recovery != null) return completedFuture(fail(Code.RESOURCE_BUSY));
            // Refused handover or failed storage switch. Thaw the same previews and plan guard.
            return active.resume(session).thenApply(result -> {
                synchronized (this) {
                    if (bound(session) && result.status() == Status.OK) paused = false;
                }
                return result;
            });
        }
        return CompletableFuture.supplyAsync(() -> {
            synchronized (this) {
                if (services.context().get() != context) return org.panelweft.core.Results.<Unit>fail(Code.SESSION_INVALID);
                if (active == null) {
                    active = new LocalGeneration(session, context.project().directory().resolve(".generation-responses"),
                            repository, transactions, services.assets(), services.commands(), services.resources(),
                            services.candidates(), services.platform(), services.credentials(), services.retainCheck(),
                            new BailianImageProvider(images.inference()), images.catalog().apply(services.credentials()),
                            images.download());
                    active.taskEvents(services.events());
                }
                return ok(Unit.DONE);
            }
        });
    }

    @Override public synchronized CompletionStage<Result<Unit>> quiesce(Session session, boolean detachConfirmed) {
        if (active != null && !session.equals(active.session())) return completedFuture(fail(Code.SESSION_INVALID));
        if (recovery != null || running != 0 || workspace != null && workspace.generationRunning())
            return completedFuture(fail(Code.STATE_CONFLICT));
        if (active == null) return completedFuture(ok(Unit.DONE));
        paused = true;
        return active.quiesce(session, detachConfirmed);
    }

    /** Only release a frozen instance once the owning storage session has actually closed. */
    synchronized void detached(Session session) {
        if (!bound(session)) return;
        workspace = null;
        active = null;
        paused = false;
    }

    /** Manual Core recovery keeps this session and all its preview identities. */
    synchronized boolean pauseIfIdle() {
        // Keep any unconfirmed response in memory through refresh. Closing still requires handoff.
        if (recovery != null || running != 0 || active == null || workspace != null && workspace.generationRunning())
            return false;
        recovery = active.pauseIfIdle().orElse(null);
        return recovery != null;
    }

    synchronized void unpause() {
        recovery.close();
        recovery = null;
    }

    /** Cover all stages, including file I/O between short transactions. Cancelling a waiter cannot detach the writer. */
    <T> CompletionStage<Result<T>> execute(Session session, Function<LocalGeneration, CompletionStage<Result<T>>> work) {
        LocalGeneration local;
        synchronized (this) {
            local = active;
            if (local == null || !session.equals(local.session()) || services.context().get() == null) {
                return completedFuture(fail(Code.SESSION_INVALID));
            }
            if (paused || recovery != null) return completedFuture(fail(Code.RESOURCE_BUSY));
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
            return local.reconcileRetained(candidate.candidateId()).whenComplete((reply, error) ->
                    deliveryChanged(session, candidate.taskId()));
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
        var local = recovery;
        if (local == null || !bound(session)) return fail(Code.SESSION_INVALID);
        if (!active.confirmStoredResponse()) return fail(Code.RESOURCE_BUSY);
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

    // Manual writer recovery may close an interrupted attempt without a new Core commit.
    // In that case there is no CANDIDATE_CHANGED to invalidate the previous pending status.
    private void deliveryChanged(Session session, TaskId task) {
        try {
            services.events().publish(new Event(java.util.UUID.randomUUID(), session, Topic.TASK_CHANGED,
                    java.time.Instant.now(), null, null, null, task, null));
        } catch (RuntimeException ignored) {
            // A notification cannot alter a reconciled receipt.
        }
    }

    private CompletionStage<Result<Unit>> recoveryResult(Session session, CandidateRecord row, Result<?> result) {
        deliveryChanged(session, row.taskId());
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

    /** OK can mean an uncertain original attempt. Leave its state and evidence intact. */
    @Override public CompletionStage<Result<TaskView>> reconcile(Session session, TaskId task, int attempt) {
        return execute(session, local -> local.reconcile(session, task, attempt));
    }
}

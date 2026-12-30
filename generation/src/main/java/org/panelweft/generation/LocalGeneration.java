package org.panelweft.generation;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;

import org.panelweft.api.*;
import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.candidate.CandidateWorkflow;
import org.panelweft.generation.candidate.ResponseLandingService;
import org.panelweft.generation.candidate.ResponseStore;
import org.panelweft.generation.provider.ConnectionService;
import org.panelweft.generation.provider.CredentialGuard;
import org.panelweft.generation.provider.EndpointCapabilityCache;
import org.panelweft.generation.provider.MockImageProvider;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.task.*;
import org.panelweft.ui.Location;

import static java.util.concurrent.CompletableFuture.completedFuture;

/** One project's offline generation services. Opening a session never submits or resends a task. */
public final class LocalGeneration {
    public static final ServiceSetting MOCK = new ServiceSetting(new Endpoint(
            UUID.fromString("6096e881-b09e-4cf9-95b0-06ab5f664c84"), Mode.MOCK, null, "mock-image"), true, 1);

    private final GenerationRepository repository;
    private final ProjectTxSupport transactions;
    private final Session session;
    private final MockImageProvider provider = new MockImageProvider();
    private final ContextDraftService contexts;
    private final TaskCoordinator tasks;
    private final ResponseLandingService landing;
    private final CandidateWorkflow workflow;
    private final AtomicReference<DispatchOutcome> pendingResponse = new AtomicReference<>();

    public LocalGeneration(Session session, Path responseDirectory, GenerationRepository repository,
                           ProjectTxSupport transactions, AssetQueryService assets, AssetCommandService commands,
                           ResourceService resources, CandidateService candidates, PlatformService platform,
                           CredentialStore credentials, CandidateWorkflow.RetainCheck check) {
        this.repository = repository;
        this.transactions = transactions;
        this.session = Objects.requireNonNull(session);
        if (Files.isSymbolicLink(responseDirectory)) {
            throw new IllegalArgumentException("Response directory cannot be a symbolic link");
        }
        var clock = Clock.systemUTC();
        var capabilities = new EndpointCapabilityCache();
        var guard = new CredentialGuard(credentials, capabilities);
        var connections = new ConnectionService(capabilities, guard,
                setting -> unavailable(Code.PROVIDER_UNAVAILABLE, "未接入真实服务"), clock);
        var previews = new PreviewRegistry();
        contexts = new ContextDraftService(assets, platform, connections, new PromptComposer(), previews);
        var submissions = new SubmissionService(repository, transactions, contexts, previews, clock);
        var sends = new SendIntentCoordinator(repository, transactions, platform, assets, connections,
                guard, provider, clock);
        tasks = new TaskCoordinator(submissions, sends, repository, transactions);
        landing = new ResponseLandingService(repository, transactions, resources,
                new ResponseStore(responseDirectory), clock);
        workflow = new CandidateWorkflow(repository, transactions, candidates, commands, resources,
                clock, Objects.requireNonNull(check));
    }

    public Session session() { return session; }
    public boolean hasPendingResponse() { return pendingResponse.get() != null; }
    public int calls() { return provider.calls(); }

    public CompletionStage<Result<GenerationPreview>> preview(Location entry, GenerationDraft draft) {
        if (!session.equals(entry.session())) return unavailable(Code.SESSION_INVALID, "分镜不属于当前会话");
        if (!MOCK.endpoint().id().equals(draft.endpointId())) {
            return unavailable(Code.PROVIDER_UNAVAILABLE, "当前只支持离线模拟服务");
        }
        return contexts.preview(entry, draft);
    }

    public CompletionStage<Result<TaskView>> submit(GenerationPreview preview, OperationId confirmation) {
        if (!session.equals(preview.session())) return unavailable(Code.SESSION_INVALID, "预览不属于当前会话");
        return tasks.submit(preview, confirmation);
    }

    public CompletionStage<Result<TaskView>> status(TaskId task) {
        return tasks.status(session, task);
    }

    public CompletionStage<Result<DispatchOutcome>> dispatch(TaskId task) {
        return tasks.dispatch(session, task).thenApply(result -> {
            if (result.status() == Status.OK) pendingResponse.set(result.value());
            return result;
        }).toCompletableFuture().minimalCompletionStage();
    }

    public CompletionStage<Result<CandidateRecord>> land(DispatchOutcome response) {
        // DispatchOutcome has no session token. Only accept the exact response handed out here.
        if (response == null || pendingResponse.get() != response) {
            return unavailable(Code.STATE_CONFLICT, "响应不属于当前会话或已处理");
        }
        var task = response.view();
        return landing.land(session, task.task(), task.attempt(), response.images())
                .thenCompose(result -> handoff(response, result)).toCompletableFuture().minimalCompletionStage();
    }

    private CompletionStage<Result<CandidateRecord>> handoff(DispatchOutcome response, Result<CandidateRecord> result) {
        if (result.status() == Status.OK) {
            pendingResponse.compareAndSet(response, null);
            return completedFuture(result);
        }
        // A local prepare failure can leave durable bytes for recovery. Do not trap the window
        // waiting for a second callback, or lose an as-yet unrecorded response.
        var task = response.view();
        return transactions.read(session, () -> repository.findCandidate(session, task.task(), task.attempt(), 1))
                .handle((row, error) -> {
                    if (stored(row)) pendingResponse.compareAndSet(response, null);
                    return result;
                });
    }

    private static boolean stored(CandidateRecord row) {
        return row != null && switch (row.state()) {
            case EXPECTED, DOWNLOADING -> false;
            default -> true;
        };
    }

    /** Called on the refreshed writer before any recovery mutation, while new work is paused.
     * A lost connection may have prevented handoff from reading an already durable response. */
    public boolean confirmStoredResponse() {
        var response = pendingResponse.get();
        if (response == null) return true;
        var task = response.view();
        var row = repository.findCandidate(session, task.task(), task.attempt(), 1);
        return stored(row) && pendingResponse.compareAndSet(response, null);
    }

    /** Explicit local recovery only. An existing operation must be reconciled, never replaced. */
    public CompletionStage<Result<CandidateRecord>> recoverPreparation(TaskId task, int attempt) {
        var response = pendingResponse.get();
        if (response == null || !response.view().task().equals(task) || response.view().attempt() != attempt) {
            return landing.recover(session, task, attempt);
        }
        return transactions.read(session, () -> repository.findCandidate(session, task, attempt, 1))
                .thenCompose(row -> row != null && row.state() == CandidateRecord.State.EXPECTED
                        ? land(response) : landing.recover(session, task, attempt)
                                .thenCompose(result -> handoff(response, result)));
    }

    public CompletionStage<Result<CandidateView>> retain(CandidateId candidate) {
        return workflow.retain(session, candidate);
    }

    public CompletionStage<Result<CandidateView>> reconcileRetained(CandidateId candidate) {
        return workflow.reconcileRetained(session, candidate);
    }

    public CompletionStage<Result<CandidateView>> view(CandidateId candidate) {
        return workflow.view(session, candidate);
    }

    /** An explicit confirmation is required. Cancelling a caller's wait cannot discard a response. */
    public CompletionStage<Result<CandidateView>> generate(GenerationPreview preview, OperationId confirmation) {
        return submit(preview, confirmation).thenCompose(result -> {
            if (result.status() != Status.OK) return LocalGeneration.<CandidateView>failure(result);
            var task = result.value();
            return switch (task.state()) {
                case QUEUED -> dispatch(task.task())
                        .thenCompose(sent -> sent.status() == Status.OK
                                ? land(sent.value()) : LocalGeneration.<CandidateRecord>failure(sent))
                        .thenCompose(saved -> saved.status() == Status.OK
                                ? retain(saved.value().candidateId()) : failure(saved));
                case SUCCEEDED -> workflow.view(session, task.task(), task.attempt(), 1);
                case RUNNING, CANCELLING, UNCERTAIN -> unavailable(Code.PENDING, "请核对原任务，不会重新派发");
                case FAILED, CANCELLED -> unavailable(Code.STATE_CONFLICT, "原任务已结束，不会重新派发");
            };
        }).toCompletableFuture().minimalCompletionStage();
    }

    private static <T> CompletionStage<Result<T>> failure(Result<?> result) {
        return completedFuture(new Result<>(result.status(), null, result.problem()));
    }

    private static <T> CompletionStage<Result<T>> unavailable(Code code, String message) {
        var problem = new Problem(code, message, null, UUID.randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null);
        return completedFuture(new Result<>(code == Code.PENDING ? Status.UNKNOWN : Status.FAILED, null, problem));
    }
}

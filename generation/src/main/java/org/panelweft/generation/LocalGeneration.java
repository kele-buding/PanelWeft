package org.panelweft.generation;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;

import org.panelweft.api.*;
import org.panelweft.generation.api.GenerationPort;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.candidate.RemoteImageDownloadService;
import org.panelweft.generation.candidate.RemoteImageFetcher;
import org.panelweft.generation.candidate.CandidateWorkflow;
import org.panelweft.generation.candidate.ResponseLandingService;
import org.panelweft.generation.candidate.ResponseStore;
import org.panelweft.generation.provider.BailianImageProvider;
import org.panelweft.generation.provider.BailianModels;
import org.panelweft.generation.provider.ProviderCallException;
import org.panelweft.generation.provider.ConnectionService;
import org.panelweft.generation.provider.ImageProviderAdapter;
import org.panelweft.generation.provider.ProviderProbe;
import org.panelweft.generation.provider.CredentialGuard;
import org.panelweft.generation.provider.EndpointCapabilityCache;
import org.panelweft.generation.provider.MockImageProvider;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.task.*;
import org.panelweft.ui.Location;

import static java.util.concurrent.CompletableFuture.completedFuture;

/** One generation runtime per exclusive project session. Opening a session never submits or resends a task. */
public final class LocalGeneration implements GenerationPort {
    public static final ServiceSetting MOCK = new ServiceSetting(new Endpoint(
            UUID.fromString("6096e881-b09e-4cf9-95b0-06ab5f664c84"), Mode.MOCK, null, "mock-image"), true, 1);

    private final GenerationRepository repository;
    private final ProjectTxSupport transactions;
    private final Session session;
    private final MockImageProvider provider = new MockImageProvider();
    private final PlatformService platform;
    private final EndpointCapabilityCache capabilities = new EndpointCapabilityCache();
    private final PreviewRegistry previews = new PreviewRegistry();
    private final CredentialGuard guard;
    private final ConnectionService connections;
    private final ContextDraftService contexts;
    private final SendIntentCoordinator sends;
    private final RemoteImageDownloadService downloads;
    private boolean paused;
    private boolean checking;
    private Recovery recovery;
    private EventBus events;
    private int running;
    private final TaskCoordinator tasks;
    private final ResponseLandingService landing;
    private final CandidateWorkflow workflow;
    private final AtomicReference<DispatchOutcome> pendingResponse = new AtomicReference<>();

    public LocalGeneration(Session session, Path responseDirectory, GenerationRepository repository,
                           ProjectTxSupport transactions, AssetQueryService assets, AssetCommandService commands,
                           ResourceService resources, CandidateService candidates, PlatformService platform,
                           CredentialStore credentials, CandidateWorkflow.RetainCheck check) {
        this(session, responseDirectory, repository, transactions, assets, commands, resources, candidates,
                platform, credentials, check, null, null, null);
    }

    /** The optional real adapter, content-free probe and download transport form one explicit opt-in. */
    public LocalGeneration(Session session, Path responseDirectory, GenerationRepository repository,
                           ProjectTxSupport transactions, AssetQueryService assets, AssetCommandService commands,
                           ResourceService resources, CandidateService candidates, PlatformService platform,
                           CredentialStore credentials, CandidateWorkflow.RetainCheck check,
                           ImageProviderAdapter realProvider, ProviderProbe realProbe, RemoteImageFetcher fetcher) {
        if ((realProvider == null) != (realProbe == null) || (realProvider == null) != (fetcher == null)) {
            throw new IllegalArgumentException("Real provider, probe and downloader must be installed together");
        }
        this.platform = Objects.requireNonNull(platform);
        this.repository = repository;
        this.transactions = transactions;
        this.session = Objects.requireNonNull(session);
        if (Files.isSymbolicLink(responseDirectory)) {
            throw new IllegalArgumentException("Response directory cannot be a symbolic link");
        }
        var clock = Clock.systemUTC();
        guard = new CredentialGuard(credentials, capabilities, previews::clear);
        connections = new ConnectionService(capabilities, guard, realProbe != null ? realProbe
                : setting -> unavailable(Code.PROVIDER_UNAVAILABLE, "未接入该端点或模型"), clock);
        contexts = new ContextDraftService(assets, platform, connections, new PromptComposer(), previews);
        var submissions = new SubmissionService(repository, transactions, contexts, previews, clock);
        sends = new SendIntentCoordinator(repository, transactions, platform, assets, connections,
                guard, realProvider == null ? Map.of(Mode.MOCK, provider)
                        : Map.of(Mode.MOCK, provider, Mode.REAL, realProvider), clock);
        tasks = new TaskCoordinator(submissions, sends, repository, transactions, this::hasPendingResponse);
        landing = new ResponseLandingService(repository, transactions, resources,
                new ResponseStore(responseDirectory), clock);
        downloads = fetcher == null ? null
                : new RemoteImageDownloadService(repository, transactions, fetcher, landing, clock);
        workflow = new CandidateWorkflow(repository, transactions, candidates, commands, resources,
                clock, Objects.requireNonNull(check));
    }

    public Session session() { return session; }
    public boolean hasPendingResponse() { return pendingResponse.get() != null || sends.hasPendingResult(); }
    public boolean supportsReal() { return downloads != null; }
    public PlatformService platform() { return platform; }
    public ConnectionService connections() { return connections; }
    public CredentialGuard credentials() { return guard; }
    public boolean verified(ServiceSetting setting) { return sends.verified(setting); }
    public void configurationChanged() { capabilities.clear(); previews.clear(); }
    public void invalidatePreviews() { previews.clear(); }
    public void invalidate(Endpoint endpoint) { capabilities.invalidate(endpoint); invalidatePreviews(); }
    public void planGuard(Function<TaskId, CompletionStage<Result<Unit>>> guard) { sends.planGuard(guard); }
    public int calls() { return provider.calls(); }

    /** Bound once, before the project publishes the instance. Core publishes candidate changes separately. */
    public void taskEvents(EventBus events) {
        if (this.events != null) throw new IllegalStateException("Task events already connected");
        this.events = Objects.requireNonNull(events);
        sends.onSending(this::publishTask);
    }

    private <T> CompletionStage<Result<T>> changed(TaskId task, CompletionStage<Result<T>> work) {
        // A failed GET or reconciliation can commit new evidence, too. This signal only
        // invalidates readers. Observer failures cannot change the original command result.
        if (events != null) work.whenComplete((reply, error) -> publishTask(task));
        return work;
    }

    private void publishTask(TaskId task) {
        if (events == null) return;
        try {
            events.publish(new Event(UUID.randomUUID(), session, Topic.TASK_CHANGED,
                    Instant.now(), null, null, null, task, null));
        } catch (RuntimeException ignored) {
            // A listener must never interrupt the handoff of an already confirmed response.
        }
    }

    public CompletionStage<Result<GenerationPreview>> preview(Location entry, GenerationDraft draft) {
        if (!session.equals(entry.session())) return unavailable(Code.SESSION_INVALID, "分镜不属于当前会话");
        if (!supportsReal() && !MOCK.endpoint().id().equals(draft.endpointId())) {
            return unavailable(Code.PROVIDER_UNAVAILABLE, "当前只支持离线模拟服务");
        }
        return execute(() -> contexts.preview(entry, draft).thenApply(result -> {
            if (result.status() != Status.OK || result.value().endpoint().mode() == Mode.MOCK) return result;
            var preview = result.value();
            try {
                var profile = BailianModels.require(preview.endpoint().model());
                BailianImageProvider.validateOutput(profile, preview.parameters());
                BailianImageProvider.validatePrompt(profile, preview.prompt());
                return result;
            } catch (ProviderCallException unsupported) {
                previews.invalidate(preview);
                return issue(unsupported.code(), unsupported.getMessage());
            }
        }));
    }

    public CompletionStage<Result<TaskView>> submit(GenerationPreview preview, OperationId confirmation) {
        if (!session.equals(preview.session())) return unavailable(Code.SESSION_INVALID, "预览不属于当前会话");
        return execute(() -> changed(preview.taskId(), tasks.submit(preview, confirmation)));
    }

    public CompletionStage<Result<TaskView>> status(TaskId task) {
        return execute(() -> tasks.status(session, task));
    }

    @Override public CompletionStage<Result<TaskView>> status(Query query, TaskId task) {
        return session.equals(query.session()) ? status(task) : wrongSession();
    }

    public CompletionStage<Result<DispatchOutcome>> dispatch(TaskId task) {
        return execute(() -> changed(task, dispatchConfirmed(task)));
    }

    private CompletionStage<Result<DispatchOutcome>> dispatchConfirmed(TaskId task) {
        if (hasPendingResponse()) return unavailable(Code.RESOURCE_BUSY, "请先核对已收到的响应");
        return remember(tasks.dispatch(session, task));
    }

    /** PlanWorkflow has verified STARTED. The dispatch guard verifies it again before any transport. */
    public CompletionStage<Result<DispatchOutcome>> dispatchPlan(AttemptRecord attempt) {
        return execute(() -> changed(attempt.taskId(), remember(tasks.dispatchPlan(session, attempt))));
    }

    private CompletionStage<Result<DispatchOutcome>> remember(CompletionStage<Result<DispatchOutcome>> sent) {
        return sent.thenApply(result -> {
            if (result.status() == Status.OK) pendingResponse.set(result.value());
            return result;
        }).toCompletableFuture().minimalCompletionStage();
    }

    public CompletionStage<Result<CandidateRecord>> land(DispatchOutcome response) {
        return execute(() -> response == null ? landResponse(null)
                : changed(response.view().task(), landResponse(response)));
    }

    private CompletionStage<Result<CandidateRecord>> landResponse(DispatchOutcome response) {
        // DispatchOutcome has no session token. Only accept the exact response handed out here.
        if (response == null || pendingResponse.get() != response) {
            return unavailable(Code.STATE_CONFLICT, "响应不属于当前会话或已处理");
        }
        var task = response.view();
        if (!response.remoteImages().isEmpty()) {
            // The URL and exact attempt were committed together before dispatch returned.
            if (!pendingResponse.compareAndSet(response, null)) {
                return unavailable(Code.STATE_CONFLICT, "下载已启动，请核对原任务");
            }
            publishTask(task.task());
            return fetch(task.task(), task.attempt());
        }
        return landing.land(session, task.task(), task.attempt(), response.images())
                .thenCompose(result -> handoff(response, result)).toCompletableFuture().minimalCompletionStage();
    }

    /** Explicit GET of the original URL. Never calls submit or the image provider. */
    public CompletionStage<Result<CandidateRecord>> download(TaskId task, int attempt) {
        return execute(() -> changed(task, downloadOriginal(task, attempt)));
    }

    private CompletionStage<Result<CandidateRecord>> downloadOriginal(TaskId task, int attempt) {
        var issued = pendingResponse.get();
        if (issued != null && !issued.remoteImages().isEmpty()
                && task.equals(issued.view().task()) && attempt == issued.view().attempt()) {
            return landResponse(issued);
        }
        return fetch(task, attempt);
    }

    private CompletionStage<Result<CandidateRecord>> fetch(TaskId task, int attempt) {
        return downloads == null ? unavailable(Code.PROVIDER_UNAVAILABLE, "未安装远程图片下载服务")
                : downloads.download(session, task, attempt, () -> publishTask(task));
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
        if (sends.hasPendingResult()) return false;
        var response = pendingResponse.get();
        if (response == null) return true;
        var task = response.view();
        var row = repository.findCandidate(session, task.task(), task.attempt(), 1);
        return stored(row) && pendingResponse.compareAndSet(response, null);
    }

    /** Explicit local recovery only. An existing operation must be reconciled, never replaced. */
    public CompletionStage<Result<CandidateRecord>> recoverPreparation(TaskId task, int attempt) {
        return execute(() -> changed(task, recoverLocal(task, attempt)));
    }

    private CompletionStage<Result<CandidateRecord>> recoverLocal(TaskId task, int attempt) {
        var response = pendingResponse.get();
        if (response == null || !response.remoteImages().isEmpty() || !response.view().task().equals(task) || response.view().attempt() != attempt) {
            return landing.recover(session, task, attempt);
        }
        return transactions.read(session, () -> repository.findCandidate(session, task, attempt, 1))
                .thenCompose(row -> row != null && row.state() == CandidateRecord.State.EXPECTED
                        ? landResponse(response) : landing.recover(session, task, attempt)
                                .thenCompose(result -> handoff(response, result)));
    }

    public CompletionStage<Result<CandidateView>> retain(CandidateId candidate) {
        return execute(() -> workflow.retain(session, candidate));
    }

    public CompletionStage<Result<CandidateView>> reconcileRetained(CandidateId candidate) {
        return execute(() -> workflow.reconcileRetained(session, candidate));
    }

    public CompletionStage<Result<CandidateView>> view(CandidateId candidate) {
        return execute(() -> workflow.view(session, candidate));
    }

    /** An explicit confirmation is required. Cancelling a caller's wait cannot discard a response. */
    public CompletionStage<Result<CandidateView>> generate(GenerationPreview preview, OperationId confirmation) {
        if (!session.equals(preview.session())) return wrongSession();
        return execute(() -> changed(preview.taskId(), tasks.submit(preview, confirmation).thenCompose(result -> {
            if (result.status() != Status.OK) return LocalGeneration.<CandidateView>failure(result);
            var task = result.value();
            publishTask(task.task());
            return switch (task.state()) {
                case QUEUED -> changed(task.task(), dispatchConfirmed(task.task()))
                        .thenCompose(sent -> sent.status() == Status.OK
                                ? changed(task.task(), landResponse(sent.value())) : LocalGeneration.<CandidateRecord>failure(sent))
                        .thenCompose(saved -> saved.status() == Status.OK
                                ? workflow.retain(session, saved.value().candidateId()) : failure(saved));
                case SUCCEEDED -> workflow.view(session, task.task(), task.attempt(), 1);
                case RUNNING, CANCELLING, UNCERTAIN -> unavailable(Code.PENDING, "请核对原任务，不会重新派发");
                case FAILED, CANCELLED -> unavailable(Code.STATE_CONFLICT, "原任务已结束，不会重新派发");
            };
        })));
    }

    /**
     * Recheck only the original attempt. Never call a provider or perform a GET here.
     * A successful read of unresolved evidence is OK + UNCERTAIN, not a successful inference.
     */
    @Override public CompletionStage<Result<TaskView>> reconcile(Session expected, TaskId task, int attempt) {
        if (!session.equals(expected)) return wrongSession();
        return execute(() -> changed(task, reconcileAttempt(task, attempt)));
    }

    private CompletionStage<Result<TaskView>> reconcileAttempt(TaskId task, int attempt) {
        if (tasks.executing(session)) return unavailable(Code.RESOURCE_BUSY, "请等待正在执行的请求返回");
        return evidence(task, attempt).thenCompose(read -> {
            if (read.status() != Status.OK) return failure(read);
            if (read.value().reservedPlan()) return tasks.releasePlan(session, read.value().attempt());
            if (!read.value().interruptedSend() && !sends.hasPendingResult(session, task)) {
                return resumeDelivery(read.value());
            }
            return tasks.recover(session, task).thenCompose(result -> {
                if (result.status() == Status.OK && result.value().remoteImages().isEmpty()) {
                    pendingResponse.set(result.value());
                }
                return evidence(task, attempt).thenCompose(after -> {
                    if (after.status() != Status.OK) return failure(after);
                    if (after.value().interruptedSend() || sends.hasPendingResult(session, task)) {
                        return result.status() == Status.OK
                                ? unavailable(Code.PENDING, "原响应仍待核对") : failure(result);
                    }
                    return resumeDelivery(after.value());
                });
            });
        });
    }

    private CompletionStage<Result<TaskEvidence>> evidence(TaskId task, int attempt) {
        return transactions.read(session, () -> TaskEvidence.forReconciliation(repository, session, task, attempt));
    }

    private CompletionStage<Result<TaskView>> resumeDelivery(TaskEvidence proof) {
        var task = proof.task().taskId();
        int attempt = proof.attempt().attemptNo();
        if (proof.needsLegacyReceipt()) {
            return afterRetain(task, workflow.verifyLegacyReceipt(session, proof.candidate()));
        }
        if (proof.task().state() != TaskState.RUNNING
                || proof.attempt().remoteOutcome() != AttemptRecord.RemoteOutcome.SUCCEEDED) {
            return tasks.status(session, task);
        }
        var candidate = proof.candidate();
        if (candidate.retainOperationId() != null) {
            return afterRetain(task, workflow.reconcileRetained(session, candidate.candidateId()));
        }
        CompletionStage<Result<CandidateRecord>> prepared;
        if (candidate.state() == CandidateRecord.State.EXPECTED && proof.remoteImage()) {
            return unavailable(Code.STATE_CONFLICT, "已收到原图地址，请选择恢复下载。不会重新生成");
        }
        if (candidate.state() == CandidateRecord.State.EXPECTED && pendingResponse.get() == null) {
            // Only a verified receipt of the built-in deterministic simulator can be looked up.
            var fixture = provider.lookup(proof.call());
            if (fixture.isEmpty()) return unavailable(Code.PENDING, "原响应尚无可核实的本地图片，请勿重发");
            prepared = landing.land(session, task, attempt, List.of(fixture.get()));
        } else {
            prepared = recoverLocal(task, attempt);
        }
        return prepared.thenCompose(result -> result.status() == Status.OK
                ? afterRetain(task, workflow.retain(session, result.value().candidateId())) : failure(result));
    }

    private CompletionStage<Result<TaskView>> afterRetain(
            TaskId task, CompletionStage<Result<CandidateView>> registration) {
        return registration.thenCompose(result -> result.status() == Status.OK
                ? tasks.status(session, task) : failure(result));
    }

    /** Only local delivery is permitted while the host refreshes the writer and checks Core receipts. */
    public synchronized Optional<Recovery> pauseIfIdle() {
        if (checking || recovery != null || running != 0 || tasks.executing(session)) return Optional.empty();
        recovery = new Recovery();
        return Optional.of(recovery);
    }

    public final class Recovery implements AutoCloseable {
        private Recovery() {}

        public CompletionStage<Result<CandidateRecord>> recoverPreparation(TaskId task, int attempt) {
            return execute(this, () -> recoverLocal(task, attempt));
        }

        public CompletionStage<Result<CandidateView>> retain(CandidateId id) {
            return execute(this, () -> workflow.retain(session, id));
        }

        public CompletionStage<Result<CandidateView>> reconcileRetained(CandidateId id) {
            return execute(this, () -> workflow.reconcileRetained(session, id));
        }

        @Override public void close() {
            synchronized (LocalGeneration.this) {
                if (recovery == this) recovery = null;
            }
        }
    }

    private static final String REMOTE_OUTCOME = "attempt.remoteOutcome";

    /** A generic state conflict (e.g. live local work) is never a request for consent. */
    public static boolean needsDetachConfirmation(Result<Unit> reply) {
        return reply.status() == Status.FAILED && reply.problem().code() == Code.STATE_CONFLICT
                && REMOTE_OUTCOME.equals(reply.problem().location());
    }

    /** Keep admissions frozen even on refusal until the host explicitly resumes this session. */
    @Override public CompletionStage<Result<Unit>> quiesce(Session expected, boolean detachConfirmed) {
        if (!session.equals(expected)) return wrongSession();
        synchronized (this) {
            if (recovery != null) return unavailable(Code.STATE_CONFLICT, "仍在恢复原操作");
            paused = true;
            if (checking || running != 0 || tasks.executing(session)) {
                return unavailable(Code.STATE_CONFLICT, "仍在处理请求、原图或写入，请等待本地处理结束");
            }
            if (hasPendingResponse()) return unavailable(Code.STATE_CONFLICT, "原响应尚未完成保存，请核对原任务");
            checking = true;
        }
        return completedFuture(session).thenCompose(current -> transactions.read(current, () -> {
            boolean uncertain = false;
            for (var task : repository.listTasks(current)) {
                if (task.state() != TaskState.UNCERTAIN && task.state() != TaskState.RUNNING
                        && task.state() != TaskState.CANCELLING) continue;
                var read = TaskEvidence.read(repository, current, task.taskId(), task.currentAttemptNo());
                if (read.status() != Status.OK) return new Result<Unit>(read.status(), null, read.problem());
                var proof = read.value();
                if (proof.interruptedSend()) {
                    return LocalGeneration.<Unit>issue(Code.STATE_CONFLICT, "上次发送尚未收尾，请先核对原任务");
                }
                if (proof.attempt().remoteOutcome() == AttemptRecord.RemoteOutcome.SUCCEEDED) {
                    if (proof.candidate().state() == CandidateRecord.State.DOWNLOADING
                            || (!proof.remoteImage() && !stored(proof.candidate()))) {
                        return LocalGeneration.<Unit>issue(Code.STATE_CONFLICT, "请先核实已接收图片的完整性");
                    }
                } else if (task.state() == TaskState.UNCERTAIN) {
                    // A durable interrupted simulation cannot leave a remote job or charge behind.
                    uncertain |= task.endpoint().mode() == Mode.REAL;
                } else {
                    return LocalGeneration.<Unit>issue(Code.STATE_CONFLICT, "请先核实原任务与本地处理结果");
                }
            }
            if (uncertain && !detachConfirmed) {
                return LocalGeneration.<Unit>issue(Code.STATE_CONFLICT,
                        "原请求可能已执行并产生费用，原结果可能无法恢复。确认离开后不会自动重发", REMOTE_OUTCOME);
            }
            return new Result<>(Status.OK, Unit.DONE, null);
        })).exceptionally(TaskResults::storageFailure).whenComplete((result, error) -> {
            synchronized (this) { checking = false; }
        }).minimalCompletionStage();
    }

    /** Rebind only the original session after a refused switch. New sessions need new runtimes. */
    @Override public CompletionStage<Result<Unit>> resume(Session expected) {
        if (!session.equals(expected)) return wrongSession();
        synchronized (this) {
            if (checking || recovery != null) return unavailable(Code.RESOURCE_BUSY, "正在核对项目交接");
            checking = true;
        }
        return completedFuture(session).thenCompose(current -> transactions.read(current, () -> Unit.DONE))
                .thenApply(unit -> new Result<>(Status.OK, unit, null))
                .exceptionally(TaskResults::storageFailure)
                .whenComplete((result, error) -> {
                    synchronized (this) {
                        if (error == null && result.status() == Status.OK) paused = false;
                        checking = false;
                    }
                }).minimalCompletionStage();
    }

    /** Count work until all local callbacks finish, independently of any caller cancelling its wait. */
    private <T> CompletionStage<Result<T>> execute(Supplier<CompletionStage<Result<T>>> action) {
        return execute(null, action);
    }

    private <T> CompletionStage<Result<T>> execute(Recovery owner, Supplier<CompletionStage<Result<T>>> action) {
        synchronized (this) {
            if (recovery != owner || paused && owner == null) {
                return unavailable(Code.RESOURCE_BUSY, "项目交接中，已暂停生成工作");
            }
            running++;
        }
        return completedFuture(session).thenCompose(ignored -> action.get())
                .exceptionally(TaskResults::storageFailure)
                .whenComplete((result, failure) -> {
                    synchronized (this) { running--; }
                }).minimalCompletionStage();
    }

    private static <T> CompletionStage<Result<T>> wrongSession() {
        return unavailable(Code.SESSION_INVALID, "会话已切换，请在原项目中核对");
    }

    private static <T> CompletionStage<Result<T>> failure(Result<?> result) {
        return completedFuture(new Result<>(result.status(), null, result.problem()));
    }

    private static <T> CompletionStage<Result<T>> unavailable(Code code, String message) {
        return completedFuture(issue(code, message));
    }

    private static <T> Result<T> issue(Code code, String message) {
        return issue(code, message, null);
    }

    private static <T> Result<T> issue(Code code, String message, String location) {
        var problem = new Problem(code, message, location, UUID.randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null);
        return new Result<>(code == Code.PENDING ? Status.UNKNOWN : Status.FAILED, null, problem);
    }
}

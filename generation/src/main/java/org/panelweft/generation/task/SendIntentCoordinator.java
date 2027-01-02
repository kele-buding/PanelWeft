package org.panelweft.generation.task;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;

import org.panelweft.api.Access;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.Kind;
import org.panelweft.api.Mode;
import org.panelweft.api.PlatformService;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.ServiceSetting;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TaskId;
import org.panelweft.api.TextContent;
import org.panelweft.api.Unit;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.provider.CredentialGuard;
import org.panelweft.generation.provider.ConnectionService;
import org.panelweft.generation.provider.ImageProviderAdapter;
import org.panelweft.generation.provider.ProviderCallException;
import org.panelweft.generation.provider.ProviderRequest;
import org.panelweft.generation.provider.ProviderResult;
import org.panelweft.generation.provider.ProbeView;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.CallRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.store.RemoteImageRecord;
import org.panelweft.generation.store.SendIntentRecord;
import org.panelweft.generation.store.TaskInputRecord;
import org.panelweft.generation.store.TaskRecord;

/**
 * Owns the side-effect boundary. It rechecks the current setting, credential/capability state
 * and selected exact versions, persists an intent before any provider call, and records only the
 * evidenced outcome. A failure after sending never triggers an automatic second request.
 */
public final class SendIntentCoordinator {
    private final GenerationRepository repository;
    private final ProjectTxSupport transactions;
    private final PlatformService platform;
    private final AssetQueryService assets;
    private final ConnectionService connections;
    private final CredentialGuard credentials;
    private final Map<Mode, ImageProviderAdapter> providers;
    private volatile ServiceSetting successfulInference;
    private volatile Function<TaskId, CompletionStage<Result<Unit>>> planGuard;
    private Consumer<TaskId> sending = ignored -> {};
    private record Received(Session session, AttemptContext context, UUID intent, Instant started,
                            ProviderResult result) {}
    private final AtomicReference<Received> pending = new AtomicReference<>();
    private final Clock clock;

    public SendIntentCoordinator(GenerationRepository repository, ProjectTxSupport transactions,
                                 PlatformService platform, AssetQueryService assets,
                                 ConnectionService connections, CredentialGuard credentials,
                                 ImageProviderAdapter provider, Clock clock) {
        this(repository, transactions, platform, assets, connections, credentials,
                Map.of(provider.mode(), provider), clock);
    }

    public SendIntentCoordinator(GenerationRepository repository, ProjectTxSupport transactions,
                                 PlatformService platform, AssetQueryService assets,
                                 ConnectionService connections, CredentialGuard credentials,
                                 Map<Mode, ImageProviderAdapter> providers, Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.platform = Objects.requireNonNull(platform, "platform");
        this.assets = Objects.requireNonNull(assets, "assets");
        this.connections = Objects.requireNonNull(connections, "connections");
        this.credentials = Objects.requireNonNull(credentials, "credentials");
        this.providers = Map.copyOf(providers);
        this.providers.forEach((mode, adapter) -> {
            if (mode != adapter.mode()) throw new IllegalArgumentException("provider mode mismatch");
        });
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public boolean verified(ServiceSetting setting) {
        return setting != null && setting.equals(successfulInference);
    }

    public void onSending(Consumer<TaskId> listener) {
        sending = Objects.requireNonNull(listener);
    }

    public void planGuard(Function<TaskId, CompletionStage<Result<Unit>>> guard) {
        planGuard = Objects.requireNonNull(guard);
    }

    public boolean hasPendingResult() {
        return pending.get() != null;
    }

    public boolean hasPendingResult(Session session, TaskId task) {
        Received unsaved = pending.get();
        return unsaved != null && session.equals(unsaved.session())
                && task.equals(unsaved.context().task().taskId());
    }

    public CompletionStage<Result<DispatchOutcome>> dispatch(Session session, TaskId taskId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        return transactions.read(session, () -> inspect(session, taskId))
                .thenCompose(inspected -> {
                    if (inspected.status() != Status.OK) {
                        return completed(TaskResults.<DispatchOutcome>copyFailure(inspected));
                    }
                    AttemptContext context = inspected.value();
                    if (!context.intents().isEmpty()) {
                        SendIntentRecord intent = context.intents().getFirst();
                        if (intent.state() == SendIntentRecord.State.PREPARED
                                || intent.state() == SendIntentRecord.State.SENDING
                                || context.attempt().phase() == AttemptRecord.Phase.SENDING) {
                            return completed(TaskResults.failed(Code.RESOURCE_BUSY,
                                    "发送意图正在执行，不能重复派发"));
                        }
                        return completed(TaskResults.failed(Code.STATE_CONFLICT,
                                "任务已有发送记录，不会自动重发"));
                    }
                    if (context.task().state() != TaskState.QUEUED
                            || context.attempt().phase() != AttemptRecord.Phase.PREPARED) {
                        return completed(TaskResults.failed(Code.STATE_CONFLICT,
                                "任务不在可派发状态"));
                    }
                    if (hasPendingResult()) {
                        return completed(TaskResults.failed(Code.RESOURCE_BUSY, "请先核对尚未保存的原响应"));
                    }
                    return preflight(session, context).thenCompose(preflight -> {
                        if (preflight.status() != Status.OK) {
                            return failBeforeSend(session, context, preflight);
                        }
                        if (context.task().planId() == null) return prepareAndSend(session, context, preflight.value());
                        var guard = planGuard;
                        if (guard == null) return completed(TaskResults.failed(Code.STATE_CONFLICT,
                                "计划步骤未接入，请从增量更新计划核实启动结果"));
                        return guard.apply(taskId).thenCompose(ready -> ready.status() == Status.OK
                                ? prepareAndSend(session, context, preflight.value())
                                : completed(TaskResults.copyFailure(ready)));
                    });
                })
                .exceptionally(failure -> TaskResults.<DispatchOutcome>storageFailure(failure));
    }

    /**
     * Explicit recovery entry. Callers must only use this after confirming that the previous
     * executor has stopped. It never sends a new provider request.
     */
    public CompletionStage<Result<DispatchOutcome>> recover(Session session, TaskId taskId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        return transactions.read(session, () -> inspect(session, taskId))
                .thenCompose(inspected -> {
                    if (inspected.status() != Status.OK) {
                        return completed(TaskResults.<DispatchOutcome>copyFailure(inspected));
                    }
                    AttemptContext context = inspected.value();
                    if (context.intents().isEmpty()) {
                        if (context.task().planId() == null && context.task().state() == TaskState.QUEUED
                                && context.attempt().phase() == AttemptRecord.Phase.PREPARED) {
                            return failBeforeSend(session, context, TaskResults.failed(Code.STATE_CONFLICT,
                                    "已核对为未启动，请重新预览确认"));
                        }
                        return completed(TaskResults.failed(Code.STATE_CONFLICT, "没有可恢复的发送意图"));
                    }
                    var unsaved = pending.get();
                    if (unsaved != null && hasPendingResult(session, taskId)) {
                        return recoverReceived(session, context, unsaved);
                    }
                    return handleExisting(session, context);
                })
                .exceptionally(failure -> TaskResults.<DispatchOutcome>storageFailure(failure));
    }

    private Result<AttemptContext> inspect(Session session, TaskId taskId) {
        TaskRecord task = repository.findTask(session, taskId);
        if (task == null) {
            return TaskResults.failed(Code.INVALID_ARGUMENT, "任务不存在");
        }
        AttemptRecord attempt = repository.findAttempt(session, taskId, task.currentAttemptNo());
        if (attempt == null) {
            return TaskResults.failed(Code.PERSISTENCE_ERROR, "任务尝试记录缺失");
        }
        return TaskResults.ok(new AttemptContext(task, attempt,
                repository.findInputs(session, taskId),
                repository.listIntents(session, taskId, attempt.attemptNo())));
    }

    private CompletionStage<Result<DispatchOutcome>> handleExisting(Session session,
                                                                    AttemptContext context) {
        SendIntentRecord intent = context.intents().getFirst();
        if (intent.state() == SendIntentRecord.State.PREPARED
                && context.attempt().phase() == AttemptRecord.Phase.PREPARED) {
            return recoverPrepared(session, context, intent);
        }
        if (intent.state() == SendIntentRecord.State.SENDING
                || context.attempt().phase() == AttemptRecord.Phase.SENDING) {
            return recoverSending(session, context, intent);
        }
        return completed(TaskResults.failed(Code.STATE_CONFLICT,
                "任务已有发送记录，不会自动重发"));
    }

    private CompletionStage<Result<ProbeView>> preflight(Session session,
                                                               AttemptContext context) {
        Query query = new Query(session, UUID.randomUUID());
        return platform.settings().thenCompose(settings -> {
            if (settings.status() != Status.OK) {
                return completed(TaskResults.<ProbeView>copyFailure(settings));
            }
            ServiceSetting current = settings.value().stream()
                    .filter(candidate -> candidate.endpoint().id()
                            .equals(context.task().endpoint().id()))
                    .findFirst().orElse(null);
            if (current == null) {
                return completed(TaskResults.failed(Code.PROVIDER_UNAVAILABLE, "选定的服务端点不存在"));
            }
            if (!current.endpoint().equals(context.task().endpoint())
                    || current.revision() != context.task().configRevision()) {
                return completed(TaskResults.failed(Code.STALE_QUERY,
                        "服务配置在确认后已变化，请重新预览确认"));
            }
            if (!current.enabled()) {
                return completed(TaskResults.failed(Code.PROVIDER_UNAVAILABLE, "服务未启用"));
            }
            if (!providers.containsKey(current.endpoint().mode())) {
                return completed(TaskResults.failed(Code.PROVIDER_UNAVAILABLE,
                        "没有匹配服务模式的图像适配器"));
            }
            return connections.readyForDispatch(current).thenCompose(ready -> {
                if (ready.status() != Status.OK) {
                    return completed(TaskResults.<ProbeView>copyFailure(ready));
                }
                return validateCurrentContext(query, context).thenApply(valid -> {
                    if (valid.status() != Status.OK) {
                        return TaskResults.copyFailure(valid);
                    }
                    return TaskResults.ok(ready.value());
                });
            });
        }).exceptionally(failure -> TaskResults.storageFailure(failure));
    }

    private CompletionStage<Result<Unit>> validateCurrentContext(Query query,
                                                                 AttemptContext context) {
        List<TaskInputRecord> inputs = context.inputs();
        if (!GenerationRepository.validInputs(context.task(), inputs)) {
            return completed(TaskResults.failed(Code.INVALID_ARGUMENT, "任务来源输入不一致"));
        }
        return validateInput(query, inputs, 0).thenCompose(inputsValid -> {
            if (inputsValid.status() != Status.OK) {
                return completed(TaskResults.copyFailure(inputsValid));
            }
            return validateOriginal(query, context.task().originalFrame());
        });
    }

    private CompletionStage<Result<Unit>> validateInput(Query query, List<TaskInputRecord> inputs,
                                                        int index) {
        if (index == inputs.size()) {
            return completed(TaskResults.ok(Unit.DONE));
        }
        TaskInputRecord input = inputs.get(index);
        Kind expected = switch (input.useKind()) {
            case SOURCE -> Kind.SHOT;
            case CHARACTER -> Kind.CHARACTER;
            case SCENE -> Kind.SCENE;
            case PROP -> Kind.PROP;
            default -> null;
        };
        if (expected == null) {
            return completed(TaskResults.failed(Code.INVALID_ARGUMENT, "生成输入类型非法"));
        }
        return assets.detail(query, input.input()).thenCompose(result -> {
            if (result.status() != Status.OK) {
                return completed(TaskResults.<Unit>copyFailure(result));
            }
            Result<Unit> checked = checkTextDetail(result.value(), expected);
            if (checked.status() != Status.OK) {
                return completed(TaskResults.<Unit>copyFailure(checked));
            }
            return validateInput(query, inputs, index + 1);
        });
    }

    private CompletionStage<Result<Unit>> validateOriginal(Query query, Ref originalFrame) {
        if (originalFrame == null) {
            return completed(TaskResults.ok(Unit.DONE));
        }
        return assets.detail(query, originalFrame).thenApply(result -> {
            if (result.status() != Status.OK) {
                return TaskResults.copyFailure(result);
            }
            Detail detail = result.value();
            if (detail.kind() != Kind.FRAME) {
                return TaskResults.failed(Code.INVALID_ARGUMENT, "原画格版本类型不匹配");
            }
            if (detail.info().content() != Access.AVAILABLE
                    || !detail.info().ability().readable()) {
                return TaskResults.failed(Code.RESOURCE_UNREADABLE, "原画格当前不可读");
            }
            return TaskResults.ok(Unit.DONE);
        });
    }

    private static Result<Unit> checkTextDetail(Detail detail, Kind expected) {
        if (detail.kind() != expected || !(detail.content() instanceof TextContent)) {
            return TaskResults.failed(Code.INVALID_ARGUMENT, "生成输入类型不匹配");
        }
        if (detail.info().content() != Access.AVAILABLE
                || !detail.info().ability().readable() || !detail.info().ability().selectable()) {
            return TaskResults.failed(Code.STATE_CONFLICT, "生成输入当前不可用");
        }
        return TaskResults.ok(Unit.DONE);
    }

    private boolean unchanged(Session session, AttemptContext context) {
        var task = context.task().taskId();
        return context.task().equals(repository.findTask(session, task))
                && context.attempt().equals(repository.findAttempt(session, task, context.attempt().attemptNo()));
    }

    private CompletionStage<Result<DispatchOutcome>> failBeforeSend(
            Session session, AttemptContext context, Result<?> failure) {
        Instant now = clock.instant();
        SendIntentRecord notSent = new SendIntentRecord(UUID.randomUUID(), false,
                context.task().taskId(), context.attempt().attemptNo(), 1,
                context.task().endpoint().mode(), context.task().endpoint().id(),
                context.task().endpoint().model(), context.task().configRevision(),
                payloadDigest(context.task(), context.inputs()),
                SendIntentRecord.State.CONFIRMED_NOT_SENT,
                SendIntentRecord.SendEvidence.TRANSPORT_NOT_CALLED, now, null, now,
                failure.problem().code().name(), failure.problem().message());
        return transactions.write(session, () -> {
                    if (!unchanged(session, context) || !repository.insertIntent(session, notSent)) {
                        return TaskResults.failed(Code.STATE_CONFLICT, "发送意图已存在");
                    }
                    if (!repository.updateAttemptAfterSend(session, context.task().taskId(),
                            context.attempt().attemptNo(), context.attempt().phase(),
                            AttemptRecord.Phase.CLOSED, AttemptRecord.RemoteOutcome.NOT_SENT,
                            AttemptRecord.DeliveryState.NOT_STARTED, now, null,
                            failure.problem().code().name(), failure.problem().message(), 0)) {
                        throw new IllegalStateException("preflight failure attempt not updated");
                    }
                    if (!repository.updateTaskStatus(session, context.task().taskId(),
                            context.task().state(), TaskState.FAILED, now,
                            "发送前检查失败：" + failure.problem().message())) {
                        throw new IllegalStateException("preflight failure task not updated");
                    }
                    return TaskResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenCompose(saved -> {
                    if (saved.status() != Status.OK) {
                        return completed(TaskResults.<DispatchOutcome>copyFailure(saved));
                    }
                    return completed(TaskResults.<DispatchOutcome>copyFailure(failure));
                });
    }

    private CompletionStage<Result<DispatchOutcome>> recoverPrepared(
            Session session, AttemptContext context, SendIntentRecord intent) {
        Instant now = clock.instant();
        return transactions.write(session, () -> {
                    if (!repository.updateIntentAfterSend(session, intent.intentId(),
                            SendIntentRecord.State.PREPARED,
                            SendIntentRecord.State.CONFIRMED_NOT_SENT,
                            SendIntentRecord.SendEvidence.TRANSPORT_NOT_CALLED, now,
                            "NOT_CLAIMED", "发送意图未领取，未发送")) {
                        throw new IllegalStateException("prepared intent not recoverable");
                    }
                    if (!repository.updateAttemptAfterSend(session, context.task().taskId(),
                            context.attempt().attemptNo(), context.attempt().phase(),
                            AttemptRecord.Phase.CLOSED, AttemptRecord.RemoteOutcome.NOT_SENT,
                            AttemptRecord.DeliveryState.NOT_STARTED, now, null,
                            "NOT_CLAIMED", "发送意图未领取，未发送", 0)) {
                        throw new IllegalStateException("prepared attempt not recoverable");
                    }
                    if (!repository.updateTaskStatus(session, context.task().taskId(),
                            context.task().state(), TaskState.FAILED, now,
                            "发送意图未领取，已确认未发送")) {
                        throw new IllegalStateException("prepared task not recoverable");
                    }
                    return TaskResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenApply(saved -> TaskResults.failed(Code.STATE_CONFLICT,
                        "上次发送意图未领取，已确认未发送，不会自动重发"));
    }

    private CompletionStage<Result<DispatchOutcome>> recoverSending(
            Session session, AttemptContext context, SendIntentRecord intent) {
        Instant now = clock.instant();
        return transactions.write(session, () -> {
                    if (!repository.updateIntentAfterSend(session, intent.intentId(),
                            SendIntentRecord.State.SENDING, SendIntentRecord.State.UNKNOWN,
                            SendIntentRecord.SendEvidence.UNKNOWN, now,
                            "UNKNOWN", "发送结果无法确认，保留原意图待核对")) {
                        throw new IllegalStateException("sending intent not recoverable");
                    }
                    if (!repository.updateAttemptAfterSend(session, context.task().taskId(),
                            context.attempt().attemptNo(), AttemptRecord.Phase.SENDING,
                            AttemptRecord.Phase.CLOSED, AttemptRecord.RemoteOutcome.UNKNOWN,
                            AttemptRecord.DeliveryState.NOT_STARTED, now, null,
                            "UNKNOWN", "发送结果无法确认，保留原意图待核对", 0)) {
                        throw new IllegalStateException("sending attempt not recoverable");
                    }
                    if (!repository.updateTaskStatus(session, context.task().taskId(),
                            TaskState.RUNNING, TaskState.UNCERTAIN, now,
                            "发送结果待核对，不会自动重发")) {
                        throw new IllegalStateException("sending task not recoverable");
                    }
                    return TaskResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenApply(saved -> TaskResults.unknown(
                        "发送结果无法确认，已保留原意图待核对，不会自动重发"));
    }

    private CompletionStage<Result<DispatchOutcome>> prepareAndSend(Session session,
                                                                    AttemptContext context, ProbeView proof) {
        UUID intentId = UUID.randomUUID();
        UUID candidateId = UUID.randomUUID();
        Instant createdAt = clock.instant();
        CandidateRecord expected = new CandidateRecord(
                new org.panelweft.api.CandidateId(candidateId),
                context.task().taskId(), context.attempt().attemptNo(), 1,
                CandidateRecord.State.EXPECTED, null, "response-" + candidateId + ".part",
                null, null, 0, null, null, null, null, null, null, null, 0,
                null, null, null, null, null, createdAt, null, null, null, null);
        SendIntentRecord prepared = new SendIntentRecord(intentId, false,
                context.task().taskId(), context.attempt().attemptNo(), 1,
                context.task().endpoint().mode(), context.task().endpoint().id(),
                context.task().endpoint().model(), context.task().configRevision(),
                payloadDigest(context.task(), context.inputs()),
                SendIntentRecord.State.PREPARED, SendIntentRecord.SendEvidence.NOT_STARTED,
                createdAt, null, null, null, null);
        return transactions.write(session, () -> {
                    // An asynchronous preflight cannot dispatch an attempt parked by recovery.
                    if (!unchanged(session, context)) {
                        return TaskResults.failed(Code.STATE_CONFLICT, "派发前任务或尝试已变化，请核对原任务");
                    }
                    if (!repository.insertIntent(session, prepared)) {
                        return TaskResults.failed(Code.STATE_CONFLICT, "发送意图已存在");
                    }
                    if (!repository.insertCandidate(session, expected)) {
                        return TaskResults.failed(Code.STATE_CONFLICT,
                                "候选预登记已存在");
                    }
                    return TaskResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenCompose(preparedSaved -> {
                    if (preparedSaved.status() != Status.OK) {
                        return completed(TaskResults.<DispatchOutcome>copyFailure(preparedSaved));
                    }
                    Instant startedAt = clock.instant();
                    return transactions.write(session, () -> {
                                if (!repository.claimSending(session, intentId,
                                        context.task().taskId(), context.attempt().attemptNo(),
                                        startedAt)) {
                                    return TaskResults.failed(Code.STATE_CONFLICT,
                                            "发送意图无法领取");
                                }
                                return TaskResults.ok(Unit.DONE);
                            }, result -> result.status() == Status.OK)
                            .thenCompose(claimed -> {
                                if (claimed.status() != Status.OK) {
                                    return completed(TaskResults
                                            .<DispatchOutcome>copyFailure(claimed));
                                }
                                return invokeProvider(session, context, intentId, startedAt, proof);
                            });
                });
    }

    private CompletionStage<Result<DispatchOutcome>> invokeProvider(
            Session session, AttemptContext context, UUID intentId, Instant startedAt, ProbeView proof) {
        ProviderRequest request = new ProviderRequest(intentId, context.task().taskId(),
                context.attempt().attemptNo(), context.task().endpoint(),
                context.task().prompt(), context.task().parameters());
        if (request.endpoint().mode() == Mode.REAL) sending.accept(context.task().taskId());
        CompletionStage<ProviderResult> call;
        try {
            var provider = providers.get(request.endpoint().mode());
            var guard = request.endpoint().mode() == Mode.REAL ? credentials.boundTo(proof) : credentials;
            call = Objects.requireNonNull(provider.submit(request, guard));
        } catch (RuntimeException failure) {
            call = CompletableFuture.failedFuture(failure);
        }
        return call.handle((result, failure) -> new ProviderCall(result, failure))
                .thenCompose(providerCall -> {
                    if (providerCall.failure() != null) {
                        return failedAfterProvider(session, context, intentId,
                                providerCall.failure());
                    }
                    if (providerCall.result() == null) return failedAfterProvider(session, context,
                            intentId, new IllegalStateException("missing provider result"));
                    var received = new Received(session, context, intentId, startedAt, providerCall.result());
                    if (!pending.compareAndSet(null, received)) {
                        return completed(TaskResults.unknown("原响应待核对，禁止重复派发"));
                    }
                    return saveReceived(received);
                });
    }

    /** Recover only the exact response already received in this session after an uncertain write. */
    private CompletionStage<Result<DispatchOutcome>> recoverReceived(
            Session session, AttemptContext context, Received received) {
        var intent = context.intents().getFirst();
        if (!intent.intentId().equals(received.intent())
                || context.attempt().attemptNo() != received.context().attempt().attemptNo()
                || !intent.payloadDigest().equals(payloadDigest(context.task(), context.inputs()))) {
            return completed(TaskResults.unknown("原响应与当前尝试不符，请核对"));
        }
        if (intent.state() == SendIntentRecord.State.SENDING) return saveReceived(received);
        if (intent.state() != SendIntentRecord.State.CONFIRMED_SENT) {
            return completed(TaskResults.unknown("原响应未能核对"));
        }
        return transactions.read(session, () -> {
            var call = repository.findCallByIntent(session, received.intent());
            if (call == null || !call.taskId().equals(context.task().taskId())
                    || call.attemptNo() != intent.attemptNo()
                    || call.remoteOutcome() != received.result().remoteOutcome()
                    || !Objects.equals(call.providerRequestId(), received.result().providerRequestId())) {
                return TaskResults.unknown("未核实原调用，不会重发");
            }
            pending.compareAndSet(received, null);
            return call.remoteOutcome() == AttemptRecord.RemoteOutcome.SUCCEEDED
                    ? TaskResults.ok(new DispatchOutcome(TaskViewMapper.view(context.task()),
                            received.result().images(), received.result().remoteImages()))
                    : TaskResults.failed(Code.STATE_CONFLICT, "已核实原调用，请查看任务状态");
        });
    }

    private CompletionStage<Result<DispatchOutcome>> saveReceived(Received received) {
        Session session = received.session();
        AttemptContext context = received.context();
        UUID intentId = received.intent();
        Instant startedAt = received.started();
        ProviderResult result = received.result();
        Instant now = clock.instant();
        AttemptRecord.Phase attemptPhase = switch (result.remoteOutcome()) {
            case SUCCEEDED -> AttemptRecord.Phase.RESPONSE_RECEIVED;
            case ACCEPTED, FAILED, CANCELLED, UNKNOWN, NOT_SENT -> AttemptRecord.Phase.CLOSED;
        };
        AttemptRecord.DeliveryState delivery = result.remoteOutcome() == AttemptRecord.RemoteOutcome.SUCCEEDED
                ? AttemptRecord.DeliveryState.RETRIEVING
                : AttemptRecord.DeliveryState.NOT_STARTED;
        TaskState nextState = switch (result.remoteOutcome()) {
            case SUCCEEDED -> TaskState.RUNNING;
            case FAILED -> TaskState.FAILED;
            case CANCELLED -> TaskState.CANCELLED;
            case ACCEPTED, UNKNOWN, NOT_SENT -> TaskState.UNCERTAIN;
        };
        String taskMessage = result.message() == null || result.message().isBlank()
                ? switch (result.remoteOutcome()) {
                    case SUCCEEDED -> "已收到响应，等待本地保存";
                    case ACCEPTED -> "服务已受理，当前不自动轮询";
                    case FAILED -> "服务返回失败";
                    case CANCELLED -> "服务确认已取消";
                    case UNKNOWN, NOT_SENT -> "结果不明，待核对";
                }
                : result.message();
        CallRecord callRecord = new CallRecord(UUID.randomUUID(), intentId,
                context.task().taskId(), context.attempt().attemptNo(), 1,
                context.task().endpoint().mode(), context.task().endpoint().id(),
                context.task().endpoint().model(), result.sendEvidence(),
                result.remoteOutcome(), result.providerRequestId(), result.httpStatus(),
                result.errorCode(), startedAt, now, now, result.inputTokens(),
                result.outputTokens(), result.totalTokens(), result.reportedImageCount(),
                result.costAmount(), result.currency(), result.usageSource());
        return transactions.<Result<TaskView>>write(session, () -> {
                    TaskRecord current = repository.findTask(session, context.task().taskId());
                    if (current == null || current.currentAttemptNo() != context.attempt().attemptNo()
                            || current.state() != TaskState.RUNNING) {
                        return TaskResults.failed(Code.STALE_QUERY, "迟到响应不属于当前运行尝试");
                    }
                    if (!repository.updateIntentAfterSend(session, intentId,
                            SendIntentRecord.State.SENDING,
                            SendIntentRecord.State.CONFIRMED_SENT, result.sendEvidence(), now,
                            result.errorCode(), result.message())) {
                        throw new IllegalStateException("sending intent was not confirmed");
                    }
                    if (!repository.insertCall(session, callRecord)) {
                        throw new IllegalStateException("call record was not inserted");
                    }
                    if (!repository.updateAttemptAfterSend(session, context.task().taskId(),
                            context.attempt().attemptNo(), AttemptRecord.Phase.SENDING,
                            attemptPhase, result.remoteOutcome(), delivery,
                            attemptPhase == AttemptRecord.Phase.CLOSED ? now : null,
                            result.externalJobId(), result.errorCode(), result.message(), 0)) {
                        throw new IllegalStateException("provider response did not update attempt");
                    }
                    if (!repository.updateTaskStatus(session, context.task().taskId(),
                            TaskState.RUNNING, nextState, now, taskMessage)) {
                        throw new IllegalStateException("provider response did not update task");
                    }
                    if (result.remoteOutcome() == AttemptRecord.RemoteOutcome.SUCCEEDED
                            && !result.remoteImages().isEmpty()) {
                        if (result.remoteImages().size() != 1) {
                            throw new IllegalStateException("first release expects one remote image");
                        }
                        CandidateRecord candidate = repository.findCandidate(session,
                                context.task().taskId(), context.attempt().attemptNo(), 1);
                        if (candidate == null) {
                            throw new IllegalStateException("remote image has no preallocated candidate");
                        }
                        var remote = result.remoteImages().getFirst();
                        if (!repository.insertRemoteImage(session, new RemoteImageRecord(
                                candidate.candidateId(), remote.url(), remote.media(), 0, null,
                                now, null, null))) {
                            throw new IllegalStateException("remote image reference not inserted");
                        }
                    }
                    return TaskResults.ok(TaskViewMapper.view(repository.findTask(session, current.taskId())));
                }, saved -> saved.status() == Status.OK)
                .thenCompose(saved -> {
                    if (saved.status() != Status.OK) {
                        if (saved.problem().code() == Code.STALE_QUERY) pending.compareAndSet(received, null);
                        return completed(TaskResults.<DispatchOutcome>copyFailure(saved));
                    }
                    pending.compareAndSet(received, null);
                    if (result.remoteOutcome() == AttemptRecord.RemoteOutcome.SUCCEEDED) {
                        if (context.task().endpoint().mode() == Mode.REAL) {
                            successfulInference = new ServiceSetting(context.task().endpoint(), true,
                                    context.task().configRevision());
                        }
                        return completed(TaskResults.ok(new DispatchOutcome(
                                saved.value(),
                                result.images(), result.remoteImages())));
                    }
                    if (result.remoteOutcome() == AttemptRecord.RemoteOutcome.FAILED) {
                        return completed(TaskResults.failed(Code.PROVIDER_UNAVAILABLE,
                                taskMessage));
                    }
                    if (result.remoteOutcome() == AttemptRecord.RemoteOutcome.CANCELLED) {
                        return completed(TaskResults.failed(Code.CANCELLED,
                                "服务确认取消，未产生成功候选"));
                    }
                    if (result.remoteOutcome() == AttemptRecord.RemoteOutcome.ACCEPTED) {
                        return completed(TaskResults.unknown(
                                "服务已受理但未返回最终结果，当前不自动轮询"));
                    }
                    return completed(TaskResults.unknown("服务结果不明，已保留待核对"));
                });
    }

    private CompletionStage<Result<DispatchOutcome>> failedAfterProvider(
            Session session, AttemptContext context, UUID intentId, Throwable thrown) {
        Throwable cause = unwrap(thrown);
        boolean definitelyNotSent = cause instanceof ProviderCallException providerFailure
                && !providerFailure.maybeAccepted();
        if (definitelyNotSent) {
            ProviderCallException providerFailure = (ProviderCallException) cause;
            return markProviderBoundaryFailure(session, context, intentId,
                    SendIntentRecord.State.CONFIRMED_NOT_SENT,
                    SendIntentRecord.SendEvidence.TRANSPORT_NOT_CALLED,
                    AttemptRecord.RemoteOutcome.NOT_SENT, TaskState.FAILED,
                    providerFailure.errorCode(), "请求确定为未发送",
                    TaskResults.failed(providerFailure.code(), "请求确定为未发送"));
        }
        return markProviderBoundaryFailure(session, context, intentId,
                SendIntentRecord.State.UNKNOWN, SendIntentRecord.SendEvidence.UNKNOWN,
                AttemptRecord.RemoteOutcome.UNKNOWN, TaskState.UNCERTAIN,
                "UNKNOWN", "请求结果无法确认，保留原意图待核对",
                TaskResults.unknown("请求结果无法确认，保留原意图待核对，不会自动重发"));
    }

    private CompletionStage<Result<DispatchOutcome>> markProviderBoundaryFailure(
            Session session, AttemptContext context, UUID intentId,
            SendIntentRecord.State intentState, SendIntentRecord.SendEvidence evidence,
            AttemptRecord.RemoteOutcome remoteOutcome, TaskState taskState,
            String errorCode, String message, Result<DispatchOutcome> visible) {
        Instant now = clock.instant();
        return transactions.write(session, () -> {
                    var current = repository.findTask(session, context.task().taskId());
                    if (current == null || current.currentAttemptNo() != context.attempt().attemptNo()
                            || current.state() != TaskState.RUNNING) {
                        return TaskResults.failed(Code.STALE_QUERY, "迟到回调不属于当前运行尝试");
                    }
                    if (!repository.updateIntentAfterSend(session, intentId,
                            SendIntentRecord.State.SENDING, intentState, evidence, now,
                            errorCode, message)) {
                        throw new IllegalStateException("provider failure intent state mismatch");
                    }
                    if (!repository.updateAttemptAfterSend(session, context.task().taskId(),
                            context.attempt().attemptNo(), AttemptRecord.Phase.SENDING,
                            AttemptRecord.Phase.CLOSED, remoteOutcome,
                            AttemptRecord.DeliveryState.NOT_STARTED, now, null,
                            errorCode, message, 0)) {
                        throw new IllegalStateException("provider failure attempt mismatch");
                    }
                    if (!repository.updateTaskStatus(session, context.task().taskId(),
                            TaskState.RUNNING, taskState, now, message)) {
                        throw new IllegalStateException("provider failure task mismatch");
                    }
                    return TaskResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenApply(saved -> saved.status() == Status.OK ? visible : TaskResults.copyFailure(saved));
    }

    static String payloadDigest(TaskRecord task, List<TaskInputRecord> inputs) {
        StringBuilder value = new StringBuilder()
                .append(task.taskId().value()).append('|')
                .append(task.endpoint().id()).append('|')
                .append(task.endpoint().mode()).append('|')
                .append(task.endpoint().address()).append('|')
                .append(task.endpoint().model()).append('|')
                .append(task.configRevision()).append('|')
                .append(task.prompt()).append('|')
                .append(task.parameters().count()).append('|')
                .append(task.parameters().width()).append('|')
                .append(task.parameters().height()).append('|')
                .append(task.parameters().aspect());
        for (TaskInputRecord input : inputs) {
            value.append('|').append(input.ordinal()).append(':')
                    .append(input.input().asset().value()).append(':')
                    .append(input.input().version().value()).append(':')
                    .append(input.useKind()).append(':').append(input.position());
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException)
                && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }

    private record AttemptContext(TaskRecord task, AttemptRecord attempt,
                                  List<TaskInputRecord> inputs, List<SendIntentRecord> intents) {}

    private record ProviderCall(ProviderResult result, Throwable failure) {}
}

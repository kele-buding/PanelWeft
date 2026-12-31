package org.panelweft.generation.candidate;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.panelweft.api.CandidateId;
import org.panelweft.api.Code;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.PreparedImage;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Result;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TaskId;
import org.panelweft.api.Unit;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.provider.RawImage;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.store.TaskRecord;

/**
 * Lands one direct response into B's private response store and lets Core prepare it. B never
 * decodes the image, never writes a formal asset or page, and never creates a new inference for
 * a local delivery failure. A successful prepare stops at RETAIN_PENDING for the later joint
 * candidate-registration task.
 */
public final class ResponseLandingService {
    // Shared by all service instances for this process. A restart clears ownership,
    // leaving the durable candidate and response bytes available for explicit recovery.
    private record LandingKey(ProjectId project, TaskId task, int attempt) {}
    private static final Set<LandingKey> ACTIVE = ConcurrentHashMap.newKeySet();

    private final GenerationRepository repository;
    private final ProjectTxSupport transactions;
    private final ResourceService resources;
    private final ResponseStore store;
    private final Clock clock;
    // A single execution slot can own one delivered result. Keep its exact token across a
    // rolled-back B write. It cannot be reconstructed from a ResourceId or shared image digest.
    private record Delivery(Session session, CandidateRecord claim, Result<PreparedImage> result) {}
    private final AtomicReference<Delivery> received = new AtomicReference<>();

    public ResponseLandingService(GenerationRepository repository, ProjectTxSupport transactions,
                                  ResourceService resources, ResponseStore store, Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.resources = Objects.requireNonNull(resources, "resources");
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public CompletionStage<Result<CandidateRecord>> land(Session session, TaskId taskId,
                                                         int attemptNo, List<RawImage> images) {
        return land(session, taskId, attemptNo, images, null);
    }

    /**
     * Claim-aware landing for a remote download. The expected claim is checked in the same
     * transaction as the first candidate write, so a stale success callback cannot land after
     * another download has taken over the reference.
     */
    public CompletionStage<Result<CandidateRecord>> land(Session session, TaskId taskId,
                                                         int attemptNo, List<RawImage> images,
                                                         UUID expectedClaim) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(images, "images");
        return withCandidate(session, taskId, attemptNo, context -> {
            if (context.candidate().state() == CandidateRecord.State.EXPECTED) {
                if (images.size() != 1) {
                    return failUnrecoverable(session, context.candidate(),
                            Code.INVALID_ARGUMENT,
                            "响应图片数量异常（" + images.size() + "），不挑选替代");
                }
                return beginStore(session, context, images.getFirst(), expectedClaim);
            }
            if (context.candidate().state() == CandidateRecord.State.DOWNLOADING
                    || context.candidate().state() == CandidateRecord.State.TEMP_READY
                    || context.candidate().state() == CandidateRecord.State.PREPARING) {
                return completed(CandidateResults.failed(Code.RESOURCE_BUSY,
                        "候选正在保存或准备，原执行未确认停止前不能重复进入"));
            }
            if (context.candidate().state() == CandidateRecord.State.RETAIN_PENDING) {
                return completed(CandidateResults.ok(context.candidate()));
            }
            return completed(CandidateResults.failed(Code.STATE_CONFLICT,
                    "候选当前状态不接受新响应"));
        });
    }

    /**
     * Re-enter from disk without any response bytes or provider call. It is safe to call after
     * restart and after a budget/prepare failure.
     */
    public CompletionStage<Result<CandidateRecord>> recover(Session session, TaskId taskId,
                                                            int attemptNo) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        return withCandidate(session, taskId, attemptNo, context -> switch (context.candidate().state()) {
            case DOWNLOADING -> recoverDownloading(session, context);
            case TEMP_READY -> prepareStored(session, context.candidate());
            case PREPARING -> {
                var delivery = received.get();
                if (delivery != null && delivery.session().equals(session)
                        && delivery.claim().equals(context.candidate())) yield applyDelivery(delivery);
                yield completed(CandidateResults.unknown("准备结果未送达，请独占重开后核对原候选"));
            }
            case RETAIN_PENDING -> recoverPreparation(session, context.candidate());
            default -> completed(CandidateResults.failed(Code.STATE_CONFLICT,
                    "候选当前状态无法恢复"));
        });
    }

    private CompletionStage<Result<CandidateRecord>> recoverPreparation(Session session, CandidateRecord row) {
        // An in-flight or unknown registration owns its original key and preparation, even on restart.
        if (row.retainOperationId() != null) return completed(CandidateResults.ok(row));
        return transactions.<Result<CandidateRecord>>write(session, () -> {
            if (repository.preparedHere(session, row.candidateId(), row.preparationId())) {
                return CandidateResults.ok(row);
            }
            if (!repository.hasSuccessfulResponseEvidence(session, row.taskId(), row.attemptNo())
                    || !repository.resetUnsubmittedPreparation(session, row)) {
                return CandidateResults.unknown("无法核实旧准备是否已提交，请核对原候选");
            }
            return CandidateResults.ok(repository.findCandidate(session, row.candidateId()));
        }, result -> result.status() == Status.OK).thenCompose(result ->
                result.status() == Status.OK && result.value().state() == CandidateRecord.State.TEMP_READY
                        ? prepareStored(session, result.value()) : completed(result));
    }

    private CompletionStage<Result<CandidateRecord>> withCandidate(
            Session session, TaskId taskId, int attemptNo,
            Function<LandingContext, CompletionStage<Result<CandidateRecord>>> action) {
        var key = new LandingKey(session.project(), taskId, attemptNo);
        if (!ACTIVE.add(key)) {
            return completed(CandidateResults.failed(Code.RESOURCE_BUSY, "候选正在保存或恢复"));
        }
        try {
            var operation = transactions.read(session, () -> load(session, taskId, attemptNo))
                    .thenCompose(loaded -> loaded.status() == Status.OK
                            ? action.apply(loaded.value())
                            : completed(CandidateResults.<CandidateRecord>copyFailure(loaded)))
                    .exceptionally(failure -> CandidateResults.failed(Code.PERSISTENCE_ERROR,
                            "响应落地或恢复失败"));
            // Cancelling a caller's wait must not release a still-running writer.
            return operation.whenComplete((result, failure) -> ACTIVE.remove(key))
                    .toCompletableFuture().minimalCompletionStage();
        } catch (RuntimeException failure) {
            ACTIVE.remove(key);
            throw failure;
        }
    }

    private Result<LandingContext> load(Session session, TaskId taskId, int attemptNo) {
        TaskRecord task = repository.findTask(session, taskId);
        if (task == null) {
            return CandidateResults.failed(Code.INVALID_ARGUMENT, "任务不存在");
        }
        if (task.currentAttemptNo() != attemptNo) {
            return CandidateResults.failed(Code.STATE_CONFLICT,
                    "响应不属于当前任务尝试");
        }
        AttemptRecord attempt = repository.findAttempt(session, taskId, attemptNo);
        if (attempt == null) {
            return CandidateResults.failed(Code.PERSISTENCE_ERROR, "任务尝试记录缺失");
        }
        if (attempt.remoteOutcome() != AttemptRecord.RemoteOutcome.SUCCEEDED) {
            return CandidateResults.failed(Code.STATE_CONFLICT,
                    "任务尝试没有成功的远端结果");
        }
        if (task.state() != TaskState.RUNNING
                || (attempt.phase() != AttemptRecord.Phase.RESPONSE_RECEIVED
                && attempt.phase() != AttemptRecord.Phase.DELIVERING)) {
            return CandidateResults.failed(Code.STATE_CONFLICT,
                    "任务尝试尚未进入响应阶段");
        }
        if (!repository.hasSuccessfulResponseEvidence(session, taskId, attemptNo)) {
            return CandidateResults.failed(Code.STATE_CONFLICT,
                    "任务尝试缺少已确认发送意图或成功调用证据");
        }
        CandidateRecord candidate = repository.findCandidate(session, taskId, attemptNo, 1);
        if (candidate == null) {
            return CandidateResults.failed(Code.PERSISTENCE_ERROR, "候选预登记缺失");
        }
        return CandidateResults.ok(new LandingContext(task, attempt, candidate));
    }

    private CompletionStage<Result<CandidateRecord>> beginStore(
            Session session, LandingContext context, RawImage image, UUID expectedClaim) {
        Instant now = clock.instant();
        String tempRef = context.candidate().tempRef();
        if (tempRef == null || !tempRef.endsWith(".part")) {
            return completed(CandidateResults.failed(Code.PERSISTENCE_ERROR,
                    "候选缺少受限暂存位置"));
        }
        return transactions.<Result<CandidateRecord>>write(session, () -> {
                    if (!repository.hasSuccessfulResponseEvidence(session,
                            context.task().taskId(), context.attempt().attemptNo())) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "任务尝试或成功调用证据已变化，不能接收响应");
                    }
                    if (expectedClaim != null
                            && !repository.isCurrentRemoteFetchClaim(session,
                            context.candidate().candidateId(), expectedClaim)) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "下载领取已失效，不能用旧回调写入候选");
                    }
                    if (!repository.beginCandidateDownload(session,
                            context.candidate().candidateId())) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "候选不再等待响应或状态已变化");
                    }
                    AttemptRecord attempt = repository.findAttempt(session,
                            context.task().taskId(), context.attempt().attemptNo());
                    if (attempt == null || attempt.phase() == AttemptRecord.Phase.CLOSED) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "任务尝试已结束，不能接收响应");
                    }
                    if (!repository.updateDelivery(session, context.task().taskId(),
                            context.attempt().attemptNo(), attempt.phase(),
                            AttemptRecord.Phase.DELIVERING,
                            AttemptRecord.DeliveryState.RETRIEVING, null, null,
                            "正在保存生成响应")) {
                        throw new IllegalStateException("response attempt not started");
                    }
                    if (!repository.updateTaskStatus(session,
                            context.task().taskId(), TaskState.RUNNING, TaskState.RUNNING, now,
                            "正在保存生成响应")) {
                        throw new IllegalStateException("response task not started");
                    }
                    return CandidateResults.ok(repository.findCandidate(session,
                            context.candidate().candidateId()));
                }, result -> result.status() == Status.OK)
                .thenCompose(started -> {
                    if (started.status() != Status.OK) {
                        return completed(CandidateResults.copyFailure(started));
                    }
                    return stageAndStore(session, started.value(), image);
                });
    }

    private CompletionStage<Result<CandidateRecord>> stageAndStore(
            Session session, CandidateRecord candidate, RawImage image) {
        return CompletableFuture.supplyAsync(() -> {
                    try {
                        return CandidateResults.<StagedResponse>ok(
                                store.stage(image, candidate.tempRef()));
                    } catch (ResponseTooLargeException tooLarge) {
                        return CandidateResults.<StagedResponse>failed(Code.INVALID_ARGUMENT,
                                "生成响应超过保存上限（" + tooLarge.actual() + " > "
                                        + tooLarge.limit() + " 字节）");
                    } catch (IOException failure) {
                        return CandidateResults.<StagedResponse>failed(Code.PERSISTENCE_ERROR,
                                "生成响应暂存写入失败");
                    }
                })
                .thenCompose(staged -> {
                    if (staged.status() != Status.OK) {
                        return failUnrecoverable(session, candidate,
                                staged.problem().code(), staged.problem().message());
                    }
                    StagedResponse file = staged.value();
                    return transactions.<Result<CandidateRecord>>write(session, () -> {
                                if (!repository.hasSuccessfulResponseEvidence(session,
                                        candidate.taskId(), candidate.attemptNo())) {
                                    return CandidateResults.failed(Code.STATE_CONFLICT,
                                            "任务尝试或成功调用证据已变化");
                                }
                                if (!repository.recordCandidateBytes(session,
                                        candidate.candidateId(), file.tempRef(), file.sha256(),
                                        file.byteSize())) {
                                    return CandidateResults.failed(Code.STATE_CONFLICT,
                                            "候选字节登记状态已变化");
                                }
                                return CandidateResults.ok(repository.findCandidate(session,
                                        candidate.candidateId()));
                            }, result -> result.status() == Status.OK)
                            .thenCompose(recorded -> {
                                if (recorded.status() != Status.OK) {
                                    return completed(CandidateResults.copyFailure(recorded));
                                }
                                return publishFile(file).thenCompose(published -> {
                                    if (published.status() != Status.OK) {
                                        return failUnrecoverable(session, recorded.value(),
                                                Code.PERSISTENCE_ERROR,
                                                "生成响应暂存文件落盘失败");
                                    }
                                    return markTempReady(session, candidate, file)
                                            .thenCompose(marked -> {
                                                if (marked.status() != Status.OK) {
                                                    return completed(CandidateResults
                                                            .copyFailure(marked));
                                                }
                                                return reloadCandidate(session,
                                                        candidate.candidateId())
                                                        .thenCompose(reloaded -> {
                                                            if (reloaded.status() != Status.OK) {
                                                                return completed(CandidateResults
                                                                        .copyFailure(reloaded));
                                                            }
                                                            return prepareStored(session,
                                                                    reloaded.value());
                                                        });
                                            });
                                });
                            });
                });
    }

    private CompletionStage<Result<Unit>> publishFile(StagedResponse staged) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                store.publish(staged);
                return CandidateResults.ok(Unit.DONE);
            } catch (IOException failure) {
                return CandidateResults.failed(Code.PERSISTENCE_ERROR,
                        "生成响应暂存文件落盘失败");
            }
        });
    }

    private CompletionStage<Result<Unit>> markTempReady(Session session, CandidateRecord candidate,
                                                         StagedResponse staged) {
        return transactions.write(session, () -> {
                    if (!repository.hasSuccessfulResponseEvidence(session,
                            candidate.taskId(), candidate.attemptNo())) {
                        return CandidateResults.<Unit>failed(Code.STATE_CONFLICT,
                                "任务尝试或成功调用证据已变化");
                    }
                    if (!repository.markCandidateTempReady(session, candidate.candidateId(),
                            staged.tempRef(), staged.sha256(), staged.byteSize(),
                            "生成响应已完整保存")) {
                        return CandidateResults.<Unit>failed(Code.STATE_CONFLICT,
                                "候选暂存状态已变化");
                    }
                    return CandidateResults.<Unit>ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenCompose(result -> {
                    if (result.status() == Status.OK) {
                        return completed(CandidateResults.<Unit>ok(Unit.DONE));
                    }
                    return completed(CandidateResults.<Unit>copyFailure(result));
                });
    }

    private CompletionStage<Result<CandidateRecord>> prepareStored(Session session,
                                                                   CandidateRecord candidate) {
        return verifyStored(candidate).thenCompose(verified -> {
            if (verified.status() != Status.OK) {
                return failUnrecoverable(session, candidate, verified.problem().code(),
                        verified.problem().message());
            }
            return transactions.<Result<CandidateRecord>>write(session, () -> {
                        if (!repository.hasSuccessfulResponseEvidence(session,
                                candidate.taskId(), candidate.attemptNo())) {
                            return CandidateResults.failed(Code.STATE_CONFLICT,
                                    "任务尝试或成功调用证据已变化");
                        }
                        if (!repository.markCandidatePreparing(session, candidate)) {
                            return CandidateResults.failed(Code.STATE_CONFLICT,
                                    "候选准备状态已变化");
                        }
                        return CandidateResults.ok(repository.findCandidate(session, candidate.candidateId()));
                    }, result -> result.status() == Status.OK)
                    .thenCompose(preparing -> {
                        if (preparing.status() != Status.OK) {
                            return completed(CandidateResults.copyFailure(preparing));
                        }
                        return invokePrepare(session, preparing.value());
                    });
        });
    }

    private CompletionStage<Result<Unit>> verifyStored(CandidateRecord candidate) {
        String base = "response-" + candidate.candidateId().value();
        if (!List.of(base + ".png", base + ".jpg").contains(Objects.toString(candidate.tempRef(), ""))
                || candidate.downloadedSha256() == null || candidate.byteSize() == null
                || candidate.byteSize() <= 0 || candidate.byteSize() > store.maxBytes()) {
            return completed(CandidateResults.failed(Code.RESOURCE_UNREADABLE,
                    "响应原件索引不完整"));
        }
        return CompletableFuture.supplyAsync(() -> {
            try {
                Path file = store.path(candidate.tempRef());
                if (store.matches(file, candidate.downloadedSha256(), candidate.byteSize())) {
                    return CandidateResults.ok(Unit.DONE);
                }
                return CandidateResults.failed(Code.RESOURCE_UNREADABLE,
                        "响应原件完整性校验失败");
            } catch (IOException | IllegalArgumentException failure) {
                return CandidateResults.failed(Code.RESOURCE_UNREADABLE,
                        "响应原件读取失败");
            }
        });
    }

    private CompletionStage<Result<CandidateRecord>> invokePrepare(Session session,
                                                                   CandidateRecord candidate) {
        CompletionStage<Result<PreparedImage>> call;
        try {
            call = resources.prepare(session, store.path(candidate.tempRef()));
        } catch (RuntimeException failure) {
            call = CompletableFuture.failedFuture(failure);
        }
        if (call == null) return completed(CandidateResults.unknown("准备结果未送达"));
        return call.exceptionally(error -> null).thenCompose(result -> {
            if (result == null || result.status() != Status.OK && result.status() != Status.FAILED) {
                return completed(CandidateResults.unknown("准备结果不明，保留原暂存文件，不重复准备"));
            }
            var delivery = new Delivery(session, candidate, result);
            received.set(delivery);
            return applyDelivery(delivery);
        });
    }

    private CompletionStage<Result<CandidateRecord>> applyDelivery(Delivery delivery) {
        var result = delivery.result();
        var saved = result.status() == Status.OK
                ? applyPrepared(delivery.session(), delivery.claim(), result.value())
                : prepareFailed(delivery.session(), delivery.claim(), result);
        return saved.thenApply(reply -> {
            if (reply.status() == Status.OK
                    || result.status() == Status.FAILED && result.problem().equals(reply.problem())) {
                received.compareAndSet(delivery, null);
            }
            return reply;
        }).exceptionally(error -> CandidateResults.unknown("准备结果尚未确认写入，请核对原候选"));
    }

    private CompletionStage<Result<CandidateRecord>> applyPrepared(
            Session session, CandidateRecord candidate, PreparedImage prepared) {
        ImageInfo image = prepared.image();
        String message = prepared.extensionMismatch()
                ? "预检格式与暂存扩展名不一致，等待确认后登记"
                : "候选已准备，待登记";
        return transactions.write(session, () -> {
                    if (!repository.hasSuccessfulResponseEvidence(session,
                            candidate.taskId(), candidate.attemptNo())) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "任务尝试或成功调用证据已变化");
                    }
                    if (!repository.markCandidatePrepared(session, candidate,
                            prepared.preparation(), image.id(), image.format(), image.width(),
                            image.height(), image.access(), message)) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "候选准备登记状态已变化");
                    }
                    AttemptRecord attempt = repository.findAttempt(session,
                            candidate.taskId(), candidate.attemptNo());
                    TaskRecord task = repository.findTask(session, candidate.taskId());
                    if (attempt == null || task == null || task.state() != TaskState.RUNNING) {
                        throw new IllegalStateException("prepared candidate has no running task");
                    }
                    if (!repository.updateDelivery(session, candidate.taskId(),
                            candidate.attemptNo(), attempt.phase(),
                            AttemptRecord.Phase.DELIVERING,
                            AttemptRecord.DeliveryState.READY, null, null, message)) {
                        throw new IllegalStateException("prepared delivery not updated");
                    }
                    if (!repository.updateTaskStatus(session, candidate.taskId(),
                            TaskState.RUNNING, TaskState.RUNNING, clock.instant(), message)) {
                        throw new IllegalStateException("prepared task not updated");
                    }
                    return CandidateResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenCompose(saved -> {
                    if (saved.status() != Status.OK) {
                        return completed(CandidateResults.copyFailure(saved));
                    }
                    return reloadCandidate(session, candidate.candidateId());
                });
    }

    private CompletionStage<Result<CandidateRecord>> prepareFailed(
            Session session, CandidateRecord candidate, Result<?> failure) {
        Code code = failure.problem().code();
        boolean unreadable = code == Code.INVALID_ARGUMENT || code == Code.RESOURCE_UNREADABLE;
        String message = (unreadable ? "图片无法核实：" : "本地准备暂不可用：")
                + failure.problem().message();
        Instant now = clock.instant();
        return transactions.write(session, () -> {
                    if (!repository.hasSuccessfulResponseEvidence(session,
                            candidate.taskId(), candidate.attemptNo())) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "任务尝试或成功调用证据已变化");
                    }
                    if (!repository.markCandidatePrepareFailed(session, candidate,
                            unreadable, code.name(), message)) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "候选准备失败状态已变化");
                    }
                    AttemptRecord attempt = repository.findAttempt(session,
                            candidate.taskId(), candidate.attemptNo());
                    TaskRecord task = repository.findTask(session, candidate.taskId());
                    if (attempt == null || task == null) {
                        throw new IllegalStateException("prepare failure has no evidence");
                    }
                    if (!repository.updateDelivery(session, candidate.taskId(),
                            candidate.attemptNo(), attempt.phase(),
                            unreadable ? AttemptRecord.Phase.CLOSED
                                    : AttemptRecord.Phase.DELIVERING,
                            unreadable ? AttemptRecord.DeliveryState.UNRECOVERABLE
                                    : AttemptRecord.DeliveryState.FAILED_RETRYABLE,
                            unreadable ? now : null, code.name(), message)) {
                        throw new IllegalStateException("prepare failure delivery not updated");
                    }
                    if (!repository.updateTaskStatus(session, candidate.taskId(),
                            task.state(), unreadable ? TaskState.FAILED : TaskState.RUNNING,
                            now, message)) {
                        throw new IllegalStateException("prepare failure task not updated");
                    }
                    return CandidateResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenApply(saved -> CandidateResults.copyFailure(
                        saved.status() == Status.OK ? failure : saved));
    }

    private CompletionStage<Result<CandidateRecord>> failUnrecoverable(
            Session session, CandidateRecord candidate, Code code, String reason) {
        Instant now = clock.instant();
        return transactions.write(session, () -> {
                    if (!repository.hasSuccessfulResponseEvidence(session,
                            candidate.taskId(), candidate.attemptNo())) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "任务尝试或成功调用证据已变化");
                    }
                    if (!repository.markCandidateUnreadable(session, candidate,
                            code.name(), reason)) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "候选不可恢复状态已变化");
                    }
                    AttemptRecord attempt = repository.findAttempt(session,
                            candidate.taskId(), candidate.attemptNo());
                    TaskRecord task = repository.findTask(session, candidate.taskId());
                    if (attempt == null || task == null) {
                        throw new IllegalStateException("unusable response has no task");
                    }
                    if (attempt.phase() != AttemptRecord.Phase.CLOSED
                            && !repository.updateDelivery(session, candidate.taskId(),
                            candidate.attemptNo(), attempt.phase(),
                            AttemptRecord.Phase.CLOSED,
                            AttemptRecord.DeliveryState.UNRECOVERABLE, now,
                            code.name(), reason)) {
                        throw new IllegalStateException("unusable attempt not closed");
                    }
                    if (task.state() != TaskState.FAILED
                            && !repository.updateTaskStatus(session, candidate.taskId(),
                            task.state(), TaskState.FAILED, now, reason)) {
                        throw new IllegalStateException("unusable task not failed");
                    }
                    return CandidateResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenApply(saved -> saved.status() == Status.OK
                        ? CandidateResults.failed(code, reason)
                        : CandidateResults.copyFailure(saved));
    }

    private CompletionStage<Result<CandidateRecord>> recoverDownloading(
            Session session, LandingContext context) {
        CandidateRecord candidate = context.candidate();
        if (candidate.tempRef() == null || candidate.downloadedSha256() == null
                || candidate.byteSize() == null
                || !(candidate.tempRef().endsWith(".png")
                || candidate.tempRef().endsWith(".jpg"))) {
            return failUnrecoverable(session, candidate, Code.RESOURCE_UNREADABLE,
                    "暂存不完整或缺少可信目标，保留现场，不作为候选");
        }
        return CompletableFuture.supplyAsync(() -> {
                    try {
                        Path target = store.path(candidate.tempRef());
                        if (store.matches(target, candidate.downloadedSha256(),
                                candidate.byteSize())) {
                            return CandidateResults.<RecoveredFile>ok(
                                    new RecoveredFile(RecoveryKind.FINAL, null, null));
                        }
                        String partRef = store.partRefForFinal(candidate.tempRef());
                        Path part = store.path(partRef);
                        if (store.matches(part, candidate.downloadedSha256(),
                                candidate.byteSize())) {
                            return CandidateResults.<RecoveredFile>ok(
                                    new RecoveredFile(RecoveryKind.PART, partRef,
                                            candidate.tempRef()));
                        }
                        return CandidateResults.<RecoveredFile>failed(Code.RESOURCE_UNREADABLE,
                                "暂存原件缺失或校验失败");
                    } catch (IOException failure) {
                        return CandidateResults.<RecoveredFile>failed(Code.PERSISTENCE_ERROR,
                                "暂存原件读取失败");
                    }
                })
                .thenCompose(found -> {
                    if (found.status() != Status.OK) {
                        return failUnrecoverable(session, candidate,
                                found.problem().code(), found.problem().message());
                    }
                    RecoveredFile file = found.value();
                    if (file.kind() == RecoveryKind.PART) {
                        try {
                            store.publish(new StagedResponse(store.path(file.partRef()),
                                    store.path(file.finalRef()), file.finalRef(),
                                    candidate.downloadedSha256(), candidate.byteSize()));
                        } catch (IOException failure) {
                            return failUnrecoverable(session, candidate,
                                    Code.PERSISTENCE_ERROR, "暂存原件恢复改名失败");
                        }
                    }
                    return transactions.write(session, () -> {
                                if (!repository.hasSuccessfulResponseEvidence(session,
                                        candidate.taskId(), candidate.attemptNo())) {
                                    return CandidateResults.failed(Code.STATE_CONFLICT,
                                            "任务尝试或成功调用证据已变化");
                                }
                                if (!repository.markCandidateTempReady(session,
                                        candidate.candidateId(), candidate.tempRef(),
                                        candidate.downloadedSha256(), candidate.byteSize(),
                                        "已核实原图并从暂存恢复")) {
                                    return CandidateResults.failed(Code.STATE_CONFLICT,
                                            "候选恢复状态已变化");
                                }
                                return CandidateResults.ok(Unit.DONE);
                            }, result -> result.status() == Status.OK)
                            .thenCompose(marked -> {
                                if (marked.status() != Status.OK) {
                                    return completed(CandidateResults.copyFailure(marked));
                                }
                                return reloadCandidate(session, candidate.candidateId())
                                        .thenCompose(current -> current.status() == Status.OK
                                                ? prepareStored(session, current.value())
                                                : completed(CandidateResults.copyFailure(current)));
                            });
                });
    }

    private CompletionStage<Result<CandidateRecord>> reloadCandidate(Session session,
                                                                     CandidateId candidateId) {
        return transactions.read(session, () -> {
            CandidateRecord candidate = repository.findCandidate(session, candidateId);
            return candidate == null
                    ? CandidateResults.<CandidateRecord>failed(Code.PERSISTENCE_ERROR,
                    "候选记录缺失")
                    : CandidateResults.ok(candidate);
        }).exceptionally(failure -> CandidateResults.failed(Code.PERSISTENCE_ERROR,
                "候选读取失败"));
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }

    private record LandingContext(TaskRecord task, AttemptRecord attempt,
                                  CandidateRecord candidate) {}

    private record RecoveredFile(RecoveryKind kind, String partRef, String finalRef) {}

    private enum RecoveryKind { FINAL, PART }
}

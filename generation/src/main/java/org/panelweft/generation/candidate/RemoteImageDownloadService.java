package org.panelweft.generation.candidate;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;

import org.panelweft.api.Code;
import org.panelweft.api.CandidateId;
import org.panelweft.api.Result;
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
import org.panelweft.generation.store.RemoteImageRecord;
import org.panelweft.generation.store.TaskRecord;
import org.panelweft.generation.task.TaskResults;

/**
 * Downloads one provider reference without ever generating again. A failed GET leaves the remote
 * success untouched and the candidate waiting; the same persisted URL can be retried later.
 * Active download protection is shared by all service instances of the same Session. A new
 * Session (the old runtime is no longer bound) may take over a persisted claim left behind; a
 * still-running request in the same Session stays busy even through landing and preparation.
 */
public final class RemoteImageDownloadService {
    // There is no per-session bucket to detach while another candidate is registering.
    record ActiveKey(Session session, CandidateId candidateId) {
        private static final ConcurrentHashMap<ActiveKey, UUID> ACTIVE_CLAIMS = new ConcurrentHashMap<>();

        boolean activate(UUID token) {
            return ACTIVE_CLAIMS.putIfAbsent(this, token) == null;
        }

        void deactivate(UUID token) {
            ACTIVE_CLAIMS.remove(this, token);
        }
    }

    private final GenerationRepository repository;
    private final ProjectTxSupport transactions;
    private final RemoteImageFetcher fetcher;
    private final ResponseLandingService landing;
    private final Clock clock;

    public RemoteImageDownloadService(GenerationRepository repository,
                                      ProjectTxSupport transactions, RemoteImageFetcher fetcher,
                                      ResponseLandingService landing, Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
        this.landing = Objects.requireNonNull(landing, "landing");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public CompletionStage<Result<CandidateRecord>> download(Session session, TaskId taskId,
                                                             int attemptNo) {
        return download(session, taskId, attemptNo, () -> {});
    }

    public CompletionStage<Result<CandidateRecord>> download(Session session, TaskId taskId,
                                                            int attemptNo, Runnable started) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        return CompletableFuture.completedFuture(session)
                .thenCompose(current -> transactions.read(current, () -> load(current, taskId, attemptNo)))
                .thenCompose(loaded -> {
                    if (loaded.status() != Status.OK) {
                        return completed(CandidateResults.<CandidateRecord>copyFailure(loaded));
                    }
                    return downloadLoaded(session, loaded.value(), started);
                })
                .exceptionally(TaskResults::storageFailure)
                .minimalCompletionStage();
    }

    private CompletionStage<Result<CandidateRecord>> downloadLoaded(Session session,
                                                                     DownloadContext context, Runnable started) {
        var key = new ActiveKey(session, context.candidate().candidateId());
        // Every execution gets a fresh token, even when retrying the same durable claim.
        UUID token = UUID.randomUUID();
        if (!key.activate(token)) {
            return completed(CandidateResults.failed(Code.RESOURCE_BUSY,
                    "远程图片正在下载或恢复，不能重复进入"));
        }
        // Capture synchronous failures too. Only the internal operation owns cleanup.
        return CompletableFuture.completedFuture(context)
                .thenCompose(loaded -> loaded.candidate().state() == CandidateRecord.State.EXPECTED
                        ? startFetch(session, loaded, token, started) : recoverStored(session, loaded))
                .whenComplete((result, failure) -> key.deactivate(token));
    }

    private Result<DownloadContext> load(Session session, TaskId taskId, int attemptNo) {
        TaskRecord task = repository.findTask(session, taskId);
        if (task == null) {
            return CandidateResults.failed(Code.INVALID_ARGUMENT, "任务不存在");
        }
        AttemptRecord attempt = repository.findAttempt(session, taskId, attemptNo);
        if (attempt == null) {
            return CandidateResults.failed(Code.PERSISTENCE_ERROR, "任务尝试记录缺失");
        }
        CandidateRecord candidate = repository.findCandidate(session, taskId, attemptNo, 1);
        if (candidate == null) {
            return CandidateResults.failed(Code.PERSISTENCE_ERROR, "候选预登记缺失");
        }
        RemoteImageRecord remote = repository.findRemoteImage(session, candidate.candidateId());
        if (remote == null) {
            return CandidateResults.failed(Code.PERSISTENCE_ERROR, "远程图片引用缺失");
        }
        return CandidateResults.ok(new DownloadContext(task, attempt, candidate, remote));
    }

    private CompletionStage<Result<CandidateRecord>> startFetch(Session session,
                                                                DownloadContext context, UUID claim, Runnable onStarted) {
        String observed = context.remote().fetchClaim();
        UUID previousClaim;
        try {
            previousClaim = observed == null ? null : UUID.fromString(observed);
        } catch (IllegalArgumentException invalid) {
            return completed(CandidateResults.failed(Code.STATE_CONFLICT,
                    "远程图片领取身份无效，不能接管"));
        }
        return transactions.write(session, () -> {
                    if (repository.hasOtherOpenAttempt(session, context.task().taskId())) {
                        return CandidateResults.failed(Code.RESOURCE_BUSY, "请等待当前任务完成后再恢复下载");
                    }
                    if (!repository.hasSuccessfulResponseEvidence(session,
                            context.task().taskId(), context.attempt().attemptNo())) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "任务尝试或成功调用证据已变化");
                    }
                    boolean claimed = previousClaim == null
                            ? repository.beginRemoteFetch(session,
                            context.candidate().candidateId(), claim)
                            : repository.takeOverRemoteFetch(session,
                            context.candidate().candidateId(), previousClaim, claim);
                    if (!claimed) {
                        return CandidateResults.failed(Code.RESOURCE_BUSY,
                                "远程图片正在下载或领取状态已变化");
                    }
                    AttemptRecord attempt = repository.findAttempt(session,
                            context.task().taskId(), context.attempt().attemptNo());
                    TaskRecord task = repository.findTask(session, context.task().taskId());
                    if (attempt == null || task == null
                            || attempt.phase() == AttemptRecord.Phase.CLOSED
                            || task.currentAttemptNo() != context.attempt().attemptNo()
                            || task.state() != TaskState.RUNNING) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "任务尝试已结束或已不是当前运行尝试");
                    }
                    if (!repository.updateDelivery(session, context.task().taskId(),
                            context.attempt().attemptNo(), attempt.phase(),
                            AttemptRecord.Phase.DELIVERING,
                            AttemptRecord.DeliveryState.RETRIEVING, null, null,
                            "正在下载生成图片")) {
                        throw new IllegalStateException("download attempt not updated");
                    }
                    if (!repository.updateTaskStatus(session, context.task().taskId(),
                            task.state(), TaskState.RUNNING, clock.instant(),
                            "正在下载生成图片")) {
                        throw new IllegalStateException("download task not updated");
                    }
                    return CandidateResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenCompose(started -> {
                    if (started.status() != Status.OK) {
                        return completed(CandidateResults.copyFailure(started));
                    }
                    try {
                        onStarted.run();
                    } catch (RuntimeException ignored) {
                        // The durable claim already belongs to this GET. Notification is best effort.
                    }
                    return fetch(session, context, claim);
                });
    }

    private CompletionStage<Result<CandidateRecord>> fetch(Session session,
                                                           DownloadContext context, UUID claim) {
        // Only errors from the GET itself are download failures. Writes have their own outcome.
        var fetched = CompletableFuture.completedFuture(context.remote())
                .thenCompose(remote -> fetcher.fetch(remote.sourceUrl(), remote.media()))
                .exceptionally(failure -> CandidateResults.failed(Code.PROVIDER_UNAVAILABLE, "图片下载失败"));
        return fetched.thenCompose(result -> {
            if (result.status() != Status.OK) {
                return fetchFailed(session, context, claim, result);
            }
            RawImage image = result.value();
            return landing.land(session, context.task().taskId(),
                            context.attempt().attemptNo(), List.of(image), claim)
                    .thenCompose(landed -> finishAfterLanding(session,
                            context.candidate().candidateId(), claim, landed));
        });
    }

    private CompletionStage<Result<CandidateRecord>> fetchFailed(
            Session session, DownloadContext context, UUID claim, Result<?> failure) {
        String error = failure.problem().code().name();
        String message = switch (failure.problem().code()) {
            case FORBIDDEN -> "图片地址已过期或访问被拒，请核对原任务，不会重新生成";
            case RESOURCE_UNREADABLE -> "下载内容不是可用图片，请核对原任务，不会重新生成";
            default -> "图片下载失败，可恢复原图，不会重新生成";
        };
        return transactions.write(session, () -> {
                    if (!repository.markRemoteFetchFailed(session,
                            context.candidate().candidateId(), claim, error)) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "远程图片引用状态已变化");
                    }
                    AttemptRecord attempt = repository.findAttempt(session,
                            context.task().taskId(), context.attempt().attemptNo());
                    TaskRecord task = repository.findTask(session, context.task().taskId());
                    if (attempt == null || task == null) {
                        throw new IllegalStateException("download failure has no task");
                    }
                    if (task.currentAttemptNo() != context.attempt().attemptNo()
                            || task.state() != TaskState.RUNNING
                            || attempt.phase() == AttemptRecord.Phase.CLOSED) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "下载失败时任务尝试已结束或已切换");
                    }
                    if (!repository.updateAttemptAfterSend(session, context.task().taskId(),
                            attempt.attemptNo(), attempt.phase(), AttemptRecord.Phase.DELIVERING,
                            attempt.remoteOutcome(), AttemptRecord.DeliveryState.FAILED_RETRYABLE,
                            null, attempt.externalJobId(), error, message,
                            Math.incrementExact(attempt.fetchFailures()))) {
                        throw new IllegalStateException("download failure not updated");
                    }
                    if (!repository.updateTaskStatus(session, context.task().taskId(),
                            task.state(), TaskState.RUNNING, clock.instant(), message)) {
                        throw new IllegalStateException("download failure task not updated");
                    }
                    return CandidateResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenApply(saved -> CandidateResults.copyFailure(
                        saved.status() == Status.OK ? failure : saved));
    }

    private CompletionStage<Result<CandidateRecord>> recoverStored(
            Session session, DownloadContext context) {
        CandidateId candidateId = context.candidate().candidateId();
        String expectedClaim = context.remote().fetchClaim();
        return landing.recover(session, context.task().taskId(), context.attempt().attemptNo())
                .thenCompose(recovered -> {
                    if (recovered.status() != Status.OK) {
                        return completed(CandidateResults.copyFailure(recovered));
                    }
                    return finishRecovered(session, candidateId, expectedClaim, recovered);
                });
    }

    private CompletionStage<Result<CandidateRecord>> finishAfterLanding(
            Session session, CandidateId candidateId, UUID claim,
            Result<CandidateRecord> landed) {
        // An uncertain commit may already have stopped the writer. Reconcile before releasing.
        if (landed.status() == Status.UNKNOWN) return completed(landed);
        return transactions.write(session, () -> {
                    CandidateRecord candidate = repository.findCandidate(session, candidateId);
                    boolean stored = candidate != null && candidate.downloadedSha256() != null
                            && candidate.byteSize() != null;
                    boolean updated = stored
                            ? repository.markRemoteFetched(session, candidateId, claim,
                            clock.instant(), candidate.state())
                            : candidate != null
                            ? repository.releaseRemoteFetchClaim(session, candidateId, claim,
                            candidate.state())
                            : false;
                    if (!updated) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "下载领取身份已失效");
                    }
                    return CandidateResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenApply(saved -> saved.status() == Status.OK
                        ? landed : CandidateResults.<CandidateRecord>copyFailure(saved));
    }

    private CompletionStage<Result<CandidateRecord>> finishRecovered(
            Session session, CandidateId candidateId, String expectedClaim,
            Result<CandidateRecord> recovered) {
        CandidateRecord candidate = recovered.value();
        if (candidate == null || candidate.downloadedSha256() == null
                || candidate.byteSize() == null || expectedClaim == null) {
            return completed(recovered);
        }
        UUID claim;
        try {
            claim = UUID.fromString(expectedClaim);
        } catch (IllegalArgumentException invalid) {
            return completed(CandidateResults.failed(Code.STATE_CONFLICT,
                    "远程图片领取身份无效"));
        }
        return transactions.write(session, () -> {
                    if (!repository.markRemoteFetched(session, candidateId, claim,
                            clock.instant(), candidate.state())) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "下载领取身份或候选状态已变化");
                    }
                    return CandidateResults.ok(Unit.DONE);
                }, saved -> saved.status() == Status.OK)
                .thenApply(saved -> saved.status() == Status.OK
                        ? recovered : CandidateResults.<CandidateRecord>copyFailure(saved));
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }

    private record DownloadContext(TaskRecord task, AttemptRecord attempt,
                                   CandidateRecord candidate, RemoteImageRecord remote) {}
}

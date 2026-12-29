package org.panelweft.generation.candidate;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.Code;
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

/**
 * Downloads one provider reference without ever generating again. A failed GET leaves the remote
 * success untouched and the candidate waiting; the same persisted URL can be retried later.
 */
public final class RemoteImageDownloadService {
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
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        return transactions.read(session, () -> load(session, taskId, attemptNo))
                .thenCompose(loaded -> {
                    if (loaded.status() != Status.OK) {
                        return completed(CandidateResults.copyFailure(loaded));
                    }
                    DownloadContext context = loaded.value();
                    if (context.candidate().state() == CandidateRecord.State.EXPECTED) {
                        if (context.remote().fetchClaim() != null) {
                            return completed(CandidateResults.failed(Code.RESOURCE_BUSY,
                                    "远程图片正在下载，不能重复进入"));
                        }
                        return beginFetch(session, context);
                    }
                    return recoverStored(session, context);
                })
                .exceptionally(failure -> CandidateResults.failed(Code.PERSISTENCE_ERROR,
                        "图片下载失败"));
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

    private CompletionStage<Result<CandidateRecord>> beginFetch(Session session,
                                                                DownloadContext context) {
        UUID claim = UUID.randomUUID();
        return transactions.write(session, () -> {
                    if (!repository.hasSuccessfulResponseEvidence(session,
                            context.task().taskId(), context.attempt().attemptNo())) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "任务尝试或成功调用证据已变化");
                    }
                    if (!repository.beginRemoteFetch(session,
                            context.candidate().candidateId(), claim)) {
                        return CandidateResults.failed(Code.RESOURCE_BUSY,
                                "远程图片正在下载或领取状态已变化");
                    }
                    AttemptRecord attempt = repository.findAttempt(session,
                            context.task().taskId(), context.attempt().attemptNo());
                    TaskRecord task = repository.findTask(session, context.task().taskId());
                    if (attempt == null || task == null || attempt.phase() == AttemptRecord.Phase.CLOSED) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "任务尝试已结束，不能下载图片");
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
                    return fetch(session, context, claim);
                });
    }

    private CompletionStage<Result<CandidateRecord>> fetch(Session session,
                                                           DownloadContext context, UUID claim) {
        CompletionStage<Result<RawImage>> fetched;
        try {
            fetched = fetcher.fetch(context.remote().sourceUrl(), context.remote().media());
        } catch (RuntimeException failure) {
            fetched = java.util.concurrent.CompletableFuture.completedFuture(
                    CandidateResults.failed(Code.PROVIDER_UNAVAILABLE, "图片下载失败"));
        }
        return fetched.thenCompose(result -> {
            if (result.status() != Status.OK) {
                return fetchFailed(session, context, claim, result);
            }
            RawImage image = result.value();
            return landing.land(session, context.task().taskId(),
                            context.attempt().attemptNo(), List.of(image))
                    .thenCompose(landed -> finishAfterLanding(session,
                            context.candidate().candidateId(), claim, landed));
        });
    }

    private CompletionStage<Result<CandidateRecord>> fetchFailed(
            Session session, DownloadContext context, UUID claim, Result<?> failure) {
        String error = failure.problem().code().name();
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
                    if (attempt.phase() != AttemptRecord.Phase.CLOSED
                            && !repository.updateDelivery(session, context.task().taskId(),
                            context.attempt().attemptNo(), attempt.phase(),
                            AttemptRecord.Phase.DELIVERING,
                            AttemptRecord.DeliveryState.FAILED_RETRYABLE, null, error,
                            "图片下载失败，可重试；不会重新生成")) {
                        throw new IllegalStateException("download failure not updated");
                    }
                    if (!repository.updateTaskStatus(session, context.task().taskId(),
                            task.state(), TaskState.RUNNING, clock.instant(),
                            "图片下载失败，可重试；不会重新生成")) {
                        throw new IllegalStateException("download failure task not updated");
                    }
                    return CandidateResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenApply(saved -> CandidateResults.copyFailure(failure));
    }

    private CompletionStage<Result<CandidateRecord>> recoverStored(
            Session session, DownloadContext context) {
        return landing.recover(session, context.task().taskId(), context.attempt().attemptNo())
                .thenCompose(recovered -> markFetchedIfStored(session,
                        context.candidate().candidateId(), recovered));
    }

    private CompletionStage<Result<CandidateRecord>> finishAfterLanding(
            Session session, org.panelweft.api.CandidateId candidateId, UUID claim,
            Result<CandidateRecord> landed) {
        return transactions.write(session, () -> {
                    CandidateRecord candidate = repository.findCandidate(session, candidateId);
                    boolean stored = candidate != null && candidate.downloadedSha256() != null
                            && candidate.byteSize() != null;
                    boolean updated = stored
                            ? repository.markRemoteFetched(session, candidateId, claim,
                            clock.instant())
                            : repository.releaseRemoteFetchClaim(session, candidateId, claim);
                    if (!updated) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "下载领取身份已失效");
                    }
                    return CandidateResults.ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .thenApply(saved -> saved.status() == Status.OK
                        ? landed : CandidateResults.<CandidateRecord>copyFailure(saved));
    }

    private CompletionStage<Result<CandidateRecord>> markFetchedIfStored(
            Session session, org.panelweft.api.CandidateId candidateId,
            Result<CandidateRecord> result) {
        return transactions.write(session, () -> {
                    CandidateRecord candidate = repository.findCandidate(session, candidateId);
                    if (candidate != null && candidate.downloadedSha256() != null
                            && candidate.byteSize() != null) {
                        repository.clearRemoteFetchClaim(session, candidateId);
                        if (!repository.markRemoteFetched(session, candidateId, clock.instant())) {
                            throw new IllegalStateException("remote reference not marked fetched");
                        }
                    } else {
                        repository.clearRemoteFetchClaim(session, candidateId);
                    }
                    return CandidateResults.ok(Unit.DONE);
                }, ignored -> ignored.status() == Status.OK)
                .thenApply(saved -> result);
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return java.util.concurrent.CompletableFuture.completedFuture(result);
    }

    private record DownloadContext(TaskRecord task, AttemptRecord attempt,
                                   CandidateRecord candidate, RemoteImageRecord remote) {}
}

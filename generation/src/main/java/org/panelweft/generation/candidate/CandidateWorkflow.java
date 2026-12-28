package org.panelweft.generation.candidate;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.Access;
import org.panelweft.api.Action;
import org.panelweft.api.CandidateId;
import org.panelweft.api.CandidateService;
import org.panelweft.api.CandidateView;
import org.panelweft.api.Code;
import org.panelweft.api.Incoming;
import org.panelweft.api.OperationId;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TaskId;
import org.panelweft.api.Write;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.store.TaskRecord;

/**
 * B-side retain workflow. The retained operation id is persisted before Core sees the request
 * and is reused on retry; B marks the candidate AVAILABLE only after Core returns OK. Rejecting
 * a candidate is a B-only review mark and never touches Core or deletes the original.
 */
public final class CandidateWorkflow {
    private final GenerationRepository repository;
    private final ProjectTxSupport transactions;
    private final CandidateService candidates;
    private final CandidateViewAssembler views;
    private final Clock clock;

    public CandidateWorkflow(GenerationRepository repository, ProjectTxSupport transactions,
                             CandidateService candidates, Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.candidates = Objects.requireNonNull(candidates, "candidates");
        this.views = new CandidateViewAssembler(repository);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public CompletionStage<Result<CandidateView>> view(Session session, CandidateId candidateId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        return transactions.read(session, () -> {
                    CandidateRecord candidate = repository.findCandidate(session, candidateId);
                    return candidate == null
                            ? CandidateResults.<CandidateView>failed(Code.INVALID_ARGUMENT,
                            "候选不存在")
                            : views.assemble(session, candidate);
                })
                .exceptionally(failure -> CandidateResults.failed(Code.PERSISTENCE_ERROR,
                        "候选来源读取失败"));
    }

    public CompletionStage<Result<CandidateView>> view(Session session, TaskId taskId,
                                                       int attemptNo, int ordinal) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        return transactions.read(session, () -> {
                    CandidateRecord candidate = repository.findCandidate(session, taskId,
                            attemptNo, ordinal);
                    return candidate == null
                            ? CandidateResults.<CandidateView>failed(Code.INVALID_ARGUMENT,
                            "候选不存在")
                            : views.assemble(session, candidate);
                })
                .exceptionally(failure -> CandidateResults.failed(Code.PERSISTENCE_ERROR,
                        "候选来源读取失败"));
    }

    public CompletionStage<Result<CandidateView>> retain(Session session, CandidateId candidateId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        return transactions.write(session, () -> prepareRetain(session, candidateId),
                        result -> result.status() == Status.OK)
                .exceptionally(failure -> CandidateResults.failed(Code.PERSISTENCE_ERROR,
                        "候选登记准备失败"))
                .thenCompose(prepared -> {
                    if (prepared.status() != Status.OK) {
                        return completed(CandidateResults.copyFailure(prepared));
                    }
                    PreparedRetain ready = prepared.value();
                    if (ready.existingView() != null) {
                        return completed(CandidateResults.ok(ready.existingView()));
                    }
                    Write write = new Write(session, ready.operationId(), null, null, null);
                    Incoming image = new Incoming(ready.candidate().taskId(),
                            ready.candidate().attemptNo(), ready.candidate().ordinal(),
                            ready.candidate().candidateId(), ready.candidate().resourceId(),
                            ready.candidate().preparationId());
                    CompletionStage<Result<Receipt>> call;
                    try {
                        call = candidates.retain(write, image);
                        if (call == null) {
                            call = CompletableFuture.failedFuture(
                                    new IllegalStateException("retain returned no stage"));
                        }
                    } catch (RuntimeException failure) {
                        call = CompletableFuture.failedFuture(failure);
                    }
                    return call.handle((result, failure) -> new RetainCall(result, failure))
                            .thenCompose(callResult -> {
                                if (callResult.failure() != null) {
                                    return completed(CandidateResults.unknown(
                                            "候选登记结果无法确认，保留原操作号，不换号重提"));
                                }
                                Result<Receipt> result = callResult.result();
                                if (result == null) {
                                    return completed(CandidateResults.unknown(
                                            "候选登记结果缺失，保留原操作号"));
                                }
                                if (result.status() != Status.OK) {
                                    return completed(CandidateResults.copyFailure(result));
                                }
                                return finishRetain(session, candidateId, ready.operationId(),
                                        result.value())
                                        .handle((finished, failure) -> {
                                            if (failure != null) {
                                                return CandidateResults.unknown(
                                                        "候选登记已返回，但本地状态尚未确认，请用原操作号核对");
                                            }
                                            if (finished.status() != Status.OK) {
                                                return CandidateResults.unknown(
                                                        "候选登记已返回，但本地状态尚未确认，请用原操作号核对");
                                            }
                                            return finished;
                                        });
                            });
                });
    }

    public CompletionStage<Result<CandidateView>> reject(Session session, CandidateId candidateId,
                                                         long expectedRevision) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        CompletionStage<Result<CandidateView>> written = transactions.write(session, () -> {
                    CandidateRecord candidate = repository.findCandidate(session, candidateId);
                    if (candidate == null) {
                        return CandidateResults.failed(Code.INVALID_ARGUMENT, "候选不存在");
                    }
                    if (candidate.state() == CandidateRecord.State.REJECTED) {
                        return views.assemble(session, candidate);
                    }
                    if (candidate.state() != CandidateRecord.State.AVAILABLE) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "只有可用候选才能标记不采用");
                    }
                    if (candidate.revision() != expectedRevision) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "候选已变化，请重新读取后再确认");
                    }
                    if (!repository.markCandidateRejected(session, candidateId, expectedRevision,
                            "已标记不采用，候选、来源和历史保留")) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "候选状态已变化");
                    }
                    CandidateRecord updated = repository.findCandidate(session, candidateId);
                    return views.assemble(session, updated);
                }, result -> result.status() == Status.OK);
        return written.exceptionally(failure -> CandidateResults.<CandidateView>failed(
                        Code.PERSISTENCE_ERROR,
                        "候选审核状态保存失败"));
    }

    private Result<PreparedRetain> prepareRetain(Session session, CandidateId candidateId) {
        CandidateRecord candidate = repository.findCandidate(session, candidateId);
        if (candidate == null) {
            return CandidateResults.failed(Code.INVALID_ARGUMENT, "候选不存在");
        }
        if (candidate.state() == CandidateRecord.State.AVAILABLE
                || candidate.state() == CandidateRecord.State.ADOPTED) {
            Result<CandidateView> existing = views.assemble(session, candidate);
            if (existing.status() != Status.OK) {
                return CandidateResults.copyFailure(existing);
            }
            return CandidateResults.ok(new PreparedRetain(candidate, null, existing.value()));
        }
        if (candidate.state() != CandidateRecord.State.RETAIN_PENDING) {
            return CandidateResults.failed(Code.STATE_CONFLICT, "候选当前状态不能登记");
        }
        if (candidate.resourceId() == null || candidate.preparationId() == null
                || candidate.access() != Access.AVAILABLE) {
            return CandidateResults.failed(Code.STATE_CONFLICT, "候选原图尚未准备就绪");
        }
        Result<CandidateView> source = views.assemble(session, candidate);
        if (source.status() != Status.OK) {
            return CandidateResults.copyFailure(source);
        }
        OperationId operationId = candidate.retainOperationId();
        if (operationId == null) {
            OperationId created = new OperationId(UUID.randomUUID());
            if (!repository.setRetainOperation(session, candidateId, created)) {
                return CandidateResults.failed(Code.STATE_CONFLICT, "候选登记操作号写入冲突");
            }
            operationId = created;
        }
        return CandidateResults.ok(new PreparedRetain(candidate, operationId, null));
    }

    private CompletionStage<Result<CandidateView>> finishRetain(Session session,
                                                                CandidateId candidateId,
                                                                OperationId operationId,
                                                                Receipt receipt) {
        if (receipt == null || receipt.key() == null
                || receipt.key().action() != Action.RETAIN
                || !receipt.key().project().equals(session.project())
                || !receipt.key().id().equals(operationId)) {
            return completed(CandidateResults.failed(Code.PERSISTENCE_ERROR,
                    "候选登记回执与原操作不匹配"));
        }
        CompletionStage<Result<CandidateView>> written = transactions.write(session, () -> {
                    CandidateRecord candidate = repository.findCandidate(session, candidateId);
                    if (candidate == null) {
                        return CandidateResults.failed(Code.PERSISTENCE_ERROR, "候选记录缺失");
                    }
                    if (candidate.state() == CandidateRecord.State.AVAILABLE
                            || candidate.state() == CandidateRecord.State.ADOPTED) {
                        return views.assemble(session, candidate);
                    }
                    if (candidate.state() != CandidateRecord.State.RETAIN_PENDING
                            || !Objects.equals(candidate.retainOperationId(), operationId)) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "候选登记状态已变化");
                    }
                    AttemptRecord attempt = repository.findAttempt(session,
                            candidate.taskId(), candidate.attemptNo());
                    TaskRecord task = repository.findTask(session, candidate.taskId());
                    if (attempt == null || task == null
                            || attempt.remoteOutcome()
                            != AttemptRecord.RemoteOutcome.SUCCEEDED
                            || task.state() != TaskState.RUNNING
                            || attempt.phase() == AttemptRecord.Phase.CLOSED) {
                        return CandidateResults.failed(Code.STATE_CONFLICT,
                                "任务或尝试状态不允许登记成功");
                    }
                    Instant now = clock.instant();
                    if (!repository.markCandidateAvailable(session, candidateId, operationId, now,
                            "候选已登记，可预览与采用")) {
                        throw new IllegalStateException("candidate was not marked available");
                    }
                    if (!repository.updateDelivery(session, candidate.taskId(),
                            candidate.attemptNo(), attempt.phase(),
                            AttemptRecord.Phase.CLOSED, AttemptRecord.DeliveryState.READY,
                            now, null, "候选已登记")) {
                        throw new IllegalStateException("candidate attempt was not closed");
                    }
                    if (!repository.markTaskSucceeded(session, candidate.taskId(),
                            task.state(), now, 1, 100, "候选已登记")) {
                        throw new IllegalStateException("task was not marked succeeded");
                    }
                    CandidateRecord updated = repository.findCandidate(session, candidateId);
                    return views.assemble(session, updated);
                }, result -> result.status() == Status.OK);
        return written.exceptionally(failure -> CandidateResults.<CandidateView>failed(
                        Code.PERSISTENCE_ERROR,
                        "候选成功状态保存失败"));
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }

    private record PreparedRetain(CandidateRecord candidate, OperationId operationId,
                                  CandidateView existingView) {}

    private record RetainCall(Result<Receipt> result, Throwable failure) {}
}

package org.panelweft.generation.candidate;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.Access;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.CandidateId;
import org.panelweft.api.CandidateService;
import org.panelweft.api.CandidateView;
import org.panelweft.api.Code;
import org.panelweft.api.Incoming;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.PreparationId;
import org.panelweft.api.Problem;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TaskId;
import org.panelweft.api.Unit;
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
    private final AssetCommandService receipts;
    private final ResourceService resources;
    private final CandidateViewAssembler views;
    private final Clock clock;

    public CandidateWorkflow(GenerationRepository repository, ProjectTxSupport transactions,
                             CandidateService candidates, Clock clock) {
        this(repository, transactions, candidates, null, null, clock);
    }

    public CandidateWorkflow(GenerationRepository repository, ProjectTxSupport transactions,
                             CandidateService candidates, AssetCommandService receipts,
                             ResourceService resources, Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.candidates = Objects.requireNonNull(candidates, "candidates");
        this.receipts = receipts;
        this.resources = resources;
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
                                if (result.status() == Status.FAILED) {
                                    return terminateRetainFailure(session, candidateId,
                                            ready.operationId(), ready.candidate().preparationId(),
                                            result.problem()).thenCompose(cleaned -> {
                                                if (cleaned.status() != Status.OK) {
                                                    return completed(CandidateResults.unknown(
                                                            "核心已确定登记失败，但本地收尾或准备占用释放尚未确认"));
                                                }
                                                return completed(CandidateResults
                                                        .<CandidateView>copyFailure(result));
                                            });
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

    /**
     * App-facing recovery entry for a pending retain whose original callback was lost. The app
     * supplies the receipt query; B applies a found receipt idempotently or preserves the
     * original operation id while the result is still unknown or not found.
     */
    public CompletionStage<Result<CandidateView>> reconcileRetained(Session session,
                                                                      CandidateId candidateId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        return transactions.read(session, () -> repository.findCandidate(session, candidateId))
                .exceptionally(failure -> null)
                .thenCompose(candidate -> {
                    if (candidate == null) {
                        return completed(CandidateResults.failed(Code.INVALID_ARGUMENT,
                                "候选不存在"));
                    }
                    if (candidate.state() == CandidateRecord.State.AVAILABLE
                            || candidate.state() == CandidateRecord.State.ADOPTED) {
                        return view(session, candidateId);
                    }
                    if (candidate.state() != CandidateRecord.State.RETAIN_PENDING
                            || candidate.retainOperationId() == null) {
                        return completed(CandidateResults.failed(Code.STATE_CONFLICT,
                                "候选不在待登记核对状态"));
                    }
                    if (receipts == null) {
                        return completed(CandidateResults.unknown(
                                "回执查询未配置，保留原操作号"));
                    }
                    OperationId operationId = candidate.retainOperationId();
                    CompletionStage<Result<Lookup>> lookup;
                    try {
                        lookup = receipts.receipt(new Query(session, UUID.randomUUID()),
                                new OpKey(session.project(), Action.RETAIN, operationId));
                        if (lookup == null) {
                            lookup = CompletableFuture.failedFuture(
                                    new IllegalStateException("receipt query returned no stage"));
                        }
                    } catch (RuntimeException failure) {
                        lookup = CompletableFuture.failedFuture(failure);
                    }
                    return lookup.handle((value, failure) -> new LookupCall(value, failure))
                            .thenCompose(call -> {
                                if (call.failure() != null || call.value() == null
                                        || call.value().status() != Status.OK
                                        || call.value().value() == null) {
                                    return completed(CandidateResults.unknown(
                                            "回执查询失败或未完成，保留原操作号"));
                                }
                                Lookup found = call.value().value();
                                if (!found.key().equals(new OpKey(session.project(),
                                        Action.RETAIN, operationId))) {
                                    return completed(CandidateResults.unknown(
                                            "回执查询返回了其他操作，保留原操作号"));
                                }
                                return applyRetainLookup(session, candidateId, operationId,
                                        candidate.preparationId(), found.outcome());
                            });
                })
                .exceptionally(failure -> CandidateResults.failed(Code.PERSISTENCE_ERROR,
                        "候选登记核对失败"));
    }

    private CompletionStage<Result<CandidateView>> applyRetainLookup(
            Session session, CandidateId candidateId, OperationId operationId,
            PreparationId preparationId, Result<Receipt> outcome) {
        if (outcome.status() == Status.OK) {
            return finishRetain(session, candidateId, operationId, outcome.value());
        }
        if (outcome.status() == Status.UNKNOWN || outcome.status() == Status.CHECK
                || (outcome.status() == Status.FAILED
                && outcome.problem().code() == Code.PENDING)) {
            return completed(CandidateResults.unknown(
                    "候选登记结果未决，保留原操作号，不换号重提"));
        }
        return terminateRetainFailure(session, candidateId, operationId, preparationId,
                outcome.problem()).thenApply(cleaned -> cleaned.status() == Status.OK
                ? CandidateResults.<CandidateView>copyFailure(outcome)
                : CandidateResults.unknown("候选登记已失败，但本地收尾尚未确认"));
    }

    private CompletionStage<Result<Unit>> terminateRetainFailure(Session session,
                                                                 CandidateId candidateId,
                                                                 OperationId operationId,
                                                                 PreparationId preparationId,
                                                                 Problem problem) {
        CompletionStage<Result<Unit>> finalized = transactions.write(session, () -> {
                    CandidateRecord candidate = repository.findCandidate(session, candidateId);
                    if (candidate == null) {
                        return CandidateResults.<Unit>failed(Code.PERSISTENCE_ERROR,
                                "候选记录缺失");
                    }
                    if (candidate.state() == CandidateRecord.State.RETAIN_FAILED
                            && Objects.equals(candidate.retainOperationId(), operationId)) {
                        return CandidateResults.ok(Unit.DONE);
                    }
                    if (candidate.state() != CandidateRecord.State.RETAIN_PENDING
                            || !Objects.equals(candidate.retainOperationId(), operationId)) {
                        return CandidateResults.<Unit>failed(Code.STATE_CONFLICT,
                                "候选登记状态已变化");
                    }
                    AttemptRecord attempt = repository.findAttempt(session,
                            candidate.taskId(), candidate.attemptNo());
                    TaskRecord task = repository.findTask(session, candidate.taskId());
                    if (attempt == null || task == null) {
                        return CandidateResults.<Unit>failed(Code.PERSISTENCE_ERROR,
                                "候选失败收尾缺少任务或尝试");
                    }
                    if (task.state() != TaskState.RUNNING && task.state() != TaskState.FAILED) {
                        return CandidateResults.<Unit>failed(Code.STATE_CONFLICT,
                                "任务当前状态不允许登记失败收尾");
                    }
                    if (!repository.markCandidateRetainFailed(session, candidateId, operationId,
                            problem.code().name(), problem.message())) {
                        return CandidateResults.<Unit>failed(Code.STATE_CONFLICT,
                                "候选失败状态已变化");
                    }
                    Instant now = clock.instant();
                    if (attempt.phase() != AttemptRecord.Phase.CLOSED
                            && !repository.updateDelivery(session, candidate.taskId(),
                            candidate.attemptNo(), attempt.phase(),
                            AttemptRecord.Phase.CLOSED, AttemptRecord.DeliveryState.UNRECOVERABLE,
                            now, problem.code().name(),
                            "候选登记失败，已释放执行位，保留原件")) {
                        throw new IllegalStateException("failed retain attempt not closed");
                    }
                    if (task.state() != TaskState.FAILED
                            && !repository.updateTaskStatus(session, candidate.taskId(),
                            task.state(), TaskState.FAILED, now,
                            "候选登记失败，已释放执行位，保留原件")) {
                        throw new IllegalStateException("failed retain task not released");
                    }
                    return CandidateResults.<Unit>ok(Unit.DONE);
                }, result -> result.status() == Status.OK)
                .exceptionally(failure -> CandidateResults.<Unit>failed(
                        Code.PERSISTENCE_ERROR, "候选登记失败收尾未保存"));
        if (resources == null || preparationId == null) {
            return finalized;
        }
        return finalized.thenCompose(saved -> {
            if (saved.status() != Status.OK) {
                return completed(saved);
            }
            CompletionStage<Result<Unit>> released;
            try {
                released = resources.release(session, preparationId);
                if (released == null) {
                    released = CompletableFuture.failedFuture(
                            new IllegalStateException("release returned no stage"));
                }
            } catch (RuntimeException failure) {
                released = CompletableFuture.failedFuture(failure);
            }
            return released.handle((result, failure) -> {
                if (failure != null || result == null || result.status() != Status.OK) {
                    return CandidateResults.<Unit>failed(Code.PERSISTENCE_ERROR,
                            "候选登记失败后准备占用释放未确认");
                }
                return result;
            });
        });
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

    private record LookupCall(Result<Lookup> value, Throwable failure) {}
}

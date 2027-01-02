package org.panelweft.generation.candidate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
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
 * and is reused on retry. The participant marks AVAILABLE inside Core's commit. Rejecting
 * a candidate is a B-only review mark and never touches Core or deletes the original.
 */
public final class CandidateWorkflow {
    @FunctionalInterface
    public interface RetainCheck {
        CompletionStage<Boolean> matches(Write write, Incoming item);
    }

    private final RetainCheck check;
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
        this(repository, transactions, candidates, receipts, resources, clock, null);
    }

    public CandidateWorkflow(GenerationRepository repository, ProjectTxSupport transactions,
                             CandidateService candidates, AssetCommandService receipts,
                             ResourceService resources, Clock clock, RetainCheck check) {
        this.check = check;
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
                .exceptionally(failure -> CandidateResults.unknown("未核实登记操作号的保存结果，请核对原候选"))
                .thenCompose(prepared -> {
                    if (prepared.status() != Status.OK) {
                        return completed(CandidateResults.copyFailure(prepared));
                    }
                    PreparedRetain ready = prepared.value();
                    if (ready.existingView() != null) {
                        return completed(CandidateResults.ok(ready.existingView()));
                    }
                    // A previous caller may still be committing. A missing receipt is inconclusive.
                    if (ready.candidate().retainOperationId() != null && receipts != null) {
                        return reconcileRetained(session, candidateId);
                    }
                    Write write = new Write(session, ready.operationId(), null, null, null);
                    Incoming image = incoming(ready.candidate());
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
                                    // A pre-acceptance rejection (busy, mismatch, etc.) has no
                                    // durable failure. Never consume the preparation on that basis.
                                    if (receipts != null) {
                                        return lookupRetain(session, ready.candidate(), ready.operationId(), result);
                                    }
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
                                return verifyCommitted(session, candidateId, ready.operationId(),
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
    public CompletionStage<Result<CandidateView>> reconcileRetained(Session session, CandidateId candidateId) {
        return transactions.read(session, () -> repository.findCandidate(session, candidateId))
                .thenCompose(candidate -> {
                    if (candidate == null) {
                        return completed(CandidateResults.<CandidateView>failed(Code.INVALID_ARGUMENT, "候选不存在"));
                    }
                    if (committed(candidate)) return view(session, candidateId);
                    if ((candidate.state() != CandidateRecord.State.RETAIN_PENDING
                            && candidate.state() != CandidateRecord.State.RETAIN_FAILED)
                            || candidate.retainOperationId() == null) {
                        return completed(CandidateResults.<CandidateView>failed(Code.STATE_CONFLICT,
                                "候选不在待登记核对状态"));
                    }
                    return lookupRetain(session, candidate, candidate.retainOperationId(), null);
                })
                .exceptionally(failure -> CandidateResults.unknown("候选登记核对失败，保留原操作号"));
    }

    private static Incoming incoming(CandidateRecord row) {
        return new Incoming(row.taskId(), row.attemptNo(), row.ordinal(), row.candidateId(),
                row.resourceId(), row.preparationId());
    }

    /** Read-only proof for pre-V2 retained candidates. Never repairs, resubmits or acknowledges a receipt. */
    public CompletionStage<Result<CandidateView>> verifyLegacyReceipt(Session session, CandidateRecord row) {
        if (receipts == null || check == null || !committed(row) || row.resourceId() == null) {
            return completed(CandidateResults.failed(Code.PERSISTENCE_ERROR, "旧版模拟候选缺少登记依据"));
        }
        var operation = row.retainOperationId();
        var key = new OpKey(session.project(), Action.RETAIN, operation);
        return receipts.receipt(new Query(session, UUID.randomUUID()), key).thenCompose(result -> {
            if (result.status() != Status.OK || !key.equals(result.value().key())
                    || result.value().outcome().status() != Status.OK
                    || !matches(session, row.candidateId(), operation, result.value().outcome().value())) {
                return completed(CandidateResults.unknown("旧版模拟候选登记回执待核对"));
            }
            return check.matches(new Write(session, operation, null, null, null), incoming(row))
                    .thenCompose(valid -> valid ? view(session, row.candidateId())
                            : completed(CandidateResults.unknown("旧版模拟候选与原登记请求不一致")));
        });
    }

    private CompletionStage<Result<CandidateView>> lookupRetain(Session session, CandidateRecord candidate,
            OperationId operation, Result<Receipt> expectedFailure) {
        if (receipts == null) return completed(CandidateResults.unknown("回执查询未配置，保留原操作号"));
        var key = new OpKey(session.project(), Action.RETAIN, operation);
        return CompletableFuture.completedFuture(new Query(session, UUID.randomUUID()))
                .thenCompose(query -> receipts.receipt(query, key))
                .thenCompose(read -> {
                    if (read.status() != Status.OK || !key.equals(read.value().key())
                            || expectedFailure != null && !expectedFailure.equals(read.value().outcome())) {
                        return completed(CandidateResults.<CandidateView>unknown("尚未核实原操作的终态，保留原操作号"));
                    }
                    var outcome = read.value().outcome();
                    if (outcome.status() != Status.OK && outcome.status() != Status.FAILED) {
                        return completed(CandidateResults.<CandidateView>unknown("候选登记结果未决，保留原操作号"));
                    }
                    // In production also compare Core's full original request, including PreparationId.
                    var verified = check == null ? CompletableFuture.completedFuture(true)
                            : check.matches(new Write(session, operation, null, null, null), incoming(candidate));
                    return verified.thenCompose(matches -> matches
                            ? applyRetainLookup(session, candidate.candidateId(), operation,
                                    candidate.preparationId(), outcome)
                            : completed(CandidateResults.<CandidateView>unknown("原登记请求与候选身份不一致")));
                }).exceptionally(failure -> CandidateResults.unknown("回执查询失败，保留原操作号"));
    }

    private CompletionStage<Result<CandidateView>> applyRetainLookup(
            Session session, CandidateId candidateId, OperationId operationId,
            PreparationId preparationId, Result<Receipt> outcome) {
        if (outcome.status() == Status.OK) {
            return recoverSuccess(session, candidateId, operationId, outcome.value());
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
                    if (!Objects.equals(candidate.preparationId(), preparationId)) {
                        return CandidateResults.<Unit>failed(Code.STATE_CONFLICT, "候选准备身份已变化");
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
                    if (task.currentAttemptNo() != candidate.attemptNo()
                            || task.state() != TaskState.RUNNING && task.state() != TaskState.FAILED
                            && task.state() != TaskState.CANCELLED) {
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
                    if (task.state() == TaskState.RUNNING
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
            return transactions.read(session, () -> repository.preparedHere(session, candidateId, preparationId))
                    .thenCompose(here -> here ? release(session, preparationId) : completed(saved))
                    .exceptionally(error -> CandidateResults.failed(Code.PERSISTENCE_ERROR, "无法核实准备所属会话"));
        });
    }

    private CompletionStage<Result<Unit>> release(Session session, PreparationId preparationId) {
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
            if (!repository.preparedHere(session, candidateId, candidate.preparationId())) {
                return CandidateResults.failed(Code.SESSION_INVALID, "不能复用旧会话准备");
            }
            OperationId created = new OperationId(UUID.randomUUID());
            if (!repository.setRetainOperation(session, candidateId, created)) {
                return CandidateResults.failed(Code.STATE_CONFLICT, "候选登记操作号写入冲突");
            }
            operationId = created;
        }
        return CandidateResults.ok(new PreparedRetain(candidate, operationId, null));
    }

    private static boolean committed(CandidateRecord candidate) {
        return candidate.state() == CandidateRecord.State.AVAILABLE
                || candidate.state() == CandidateRecord.State.ADOPTED
                || candidate.state() == CandidateRecord.State.REJECTED;
    }

    private static boolean matches(Session session, CandidateId id, OperationId operation, Receipt receipt) {
        return receipt != null && new OpKey(session.project(), Action.RETAIN, operation).equals(receipt.key())
                && receipt.objects().equals(List.of(id.value()));
    }

    // A fresh OK must already have committed the participant. Never repair a broken joint write here.
    private CompletionStage<Result<CandidateView>> verifyCommitted(Session session, CandidateId id,
                                                                  OperationId operation, Receipt receipt) {
        return transactions.read(session, () -> {
            var candidate = repository.findCandidate(session, id);
            if (!matches(session, id, operation, receipt) || candidate == null || !committed(candidate)
                    || !operation.equals(candidate.retainOperationId())) {
                return CandidateResults.unknown("未核实候选登记结果");
            }
            return views.assemble(session, candidate);
        });
    }

    // Only explicit recovery of a historical, independently verified receipt may complete a legacy row.
    private CompletionStage<Result<CandidateView>> recoverSuccess(Session session, CandidateId id,
                                                                 OperationId operation, Receipt receipt) {
        if (!matches(session, id, operation, receipt)) {
            return completed(CandidateResults.unknown("候选登记回执与原操作或候选不匹配"));
        }
        return transactions.<Result<CandidateView>>write(session, () -> {
            var candidate = repository.findCandidate(session, id);
            if (candidate == null || !operation.equals(candidate.retainOperationId())) {
                return CandidateResults.unknown("候选登记身份已变化");
            }
            if (!committed(candidate)) {
                if (candidate.state() != CandidateRecord.State.RETAIN_PENDING
                        || !repository.legacyPreparation(session, id)) {
                    return CandidateResults.unknown("联合登记与原回执不一致，保留现场待核对");
                }
                var attached = new CandidateParticipantImpl(repository, clock).attach(
                        new Write(session, operation, null, null, null), incoming(candidate));
                if (attached.status() != Status.OK) return CandidateResults.unknown("历史候选登记状态待核对");
                candidate = repository.findCandidate(session, id);
            }
            return views.assemble(session, candidate);
        }, result -> result.status() == Status.OK);
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }

    private record PreparedRetain(CandidateRecord candidate, OperationId operationId,
                                  CandidateView existingView) {}

    private record RetainCall(Result<Receipt> result, Throwable failure) {}
}

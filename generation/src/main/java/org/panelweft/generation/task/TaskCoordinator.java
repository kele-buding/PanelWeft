package org.panelweft.generation.task;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.panelweft.api.Code;
import org.panelweft.api.OperationId;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TaskId;
import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.store.TaskRecord;

/**
 * Per-runtime command entry for B. Submission is idempotent in SubmissionService; dispatch is
 * serialized across all coordinators for the session. Persistent intent/attempt checks prevent a second send
 * after a crash or a new coordinator instance. No provider I/O runs on the JavaFX thread here.
 */
public final class TaskCoordinator {
    private final SubmissionService submissions;
    private final SendIntentCoordinator sends;
    private final GenerationRepository repository;
    private final ProjectTxSupport transactions;
    private final PlanReservation plans;
    // Project storage binds exactly one session. A callback from an abandoned session must
    // neither own nor release the new session's recovery slot.
    private static final ConcurrentMap<Session, TaskId> ACTIVE = new ConcurrentHashMap<>();

    public TaskCoordinator(SubmissionService submissions, SendIntentCoordinator sends,
                           GenerationRepository repository, ProjectTxSupport transactions) {
        this(submissions, sends, repository, transactions, sends::hasPendingResult);
    }

    public TaskCoordinator(SubmissionService submissions, SendIntentCoordinator sends,
                           GenerationRepository repository, ProjectTxSupport transactions,
                           BooleanSupplier pending) {
        this.plans = new PlanReservation(repository, transactions, pending);
        this.submissions = Objects.requireNonNull(submissions, "submissions");
        this.sends = Objects.requireNonNull(sends, "sends");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    public CompletionStage<Result<TaskView>> submit(GenerationPreview preview,
                                                    OperationId operationId) {
        return submissions.confirm(preview, operationId);
    }

    public CompletionStage<Result<DispatchOutcome>> dispatch(Session session, TaskId taskId) {
        return exclusive(session, taskId, () -> sends.dispatch(session, taskId));
    }

    /** Explicit startup/recovery entry. Normal dispatch never adopts an in-flight intent. */
    public CompletionStage<Result<DispatchOutcome>> recover(Session session, TaskId taskId) {
        return exclusive(session, taskId, () -> sends.recover(session, taskId));
    }

    /** Hold the same permit from reservation through preflight and the last possible send callback. */
    public CompletionStage<Result<DispatchOutcome>> dispatchPlan(Session session, AttemptRecord attempt) {
        return exclusive(session, attempt.taskId(), () -> plans.reserve(session, attempt).thenCompose(reserved -> {
            if (reserved.status() != Status.OK) {
                return CompletableFuture.completedFuture(TaskResults.copyFailure(reserved));
            }
            return CompletableFuture.completedFuture(attempt.taskId())
                    .thenCompose(id -> sends.dispatch(session, id))
                    .exceptionally(TaskResults::storageFailure)
                    .thenCompose(sent -> {
                        if (sent.status() == Status.OK || sends.hasPendingResult()) {
                            return CompletableFuture.completedFuture(sent);
                        }
                        // A stale plan or failed guard can exit before any intent exists. Once an
                        // intent has been committed its own recovery protocol takes precedence.
                        return plans.release(session, attempt).thenApply(released ->
                                released.status() == Status.OK || sent.status() == Status.UNKNOWN
                                        ? sent : TaskResults.copyFailure(released));
                    });
        }));
    }

    public CompletionStage<Result<TaskView>> releasePlan(Session session, AttemptRecord attempt) {
        return exclusive(session, attempt.taskId(), () -> plans.release(session, attempt));
    }

    private <T> CompletionStage<Result<T>> exclusive(Session session, TaskId taskId,
                                                      Supplier<CompletionStage<Result<T>>> work) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        TaskId active = ACTIVE.putIfAbsent(session, taskId);
        if (active != null) {
            return CompletableFuture.completedFuture(TaskResults.failed(Code.RESOURCE_BUSY,
                    active.equals(taskId) ? "该任务正在执行，不能重复派发"
                            : "该项目已有任务正在派发"));
        }
        CompletionStage<Result<T>> result;
        try {
            result = work.get();
        } catch (RuntimeException failure) {
            ACTIVE.remove(session, taskId);
            throw failure;
        }
        // A cancelled waiter must not release the slot while the callback can still run.
        return result.whenComplete((ignored, failure) -> ACTIVE.remove(session, taskId))
                .toCompletableFuture().minimalCompletionStage();
    }

    public boolean executing(Session session) {
        return ACTIVE.containsKey(session);
    }

    public CompletionStage<Result<TaskView>> status(Session session, TaskId taskId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        return transactions.read(session, () -> {
            TaskRecord task = repository.findTask(session, taskId);
            return task == null
                    ? TaskResults.<TaskView>failed(Code.INVALID_ARGUMENT, "任务不存在")
                    : TaskResults.ok(TaskViewMapper.view(task));
        }).exceptionally(TaskResults::storageFailure);
    }
}

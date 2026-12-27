package org.panelweft.generation.task;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;

import org.panelweft.api.Code;
import org.panelweft.api.OperationId;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.TaskId;
import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.store.TaskRecord;

/**
 * Per-runtime command entry for B. Submission is idempotent in SubmissionService; dispatch is
 * serialized per task in this runtime. Persistent intent/attempt checks prevent a second send
 * after a crash or a new coordinator instance. No provider I/O runs on the JavaFX thread here.
 */
public final class TaskCoordinator {
    private final SubmissionService submissions;
    private final SendIntentCoordinator sends;
    private final GenerationRepository repository;
    private final ProjectTxSupport transactions;
    private final Set<TaskId> dispatching = ConcurrentHashMap.newKeySet();

    public TaskCoordinator(SubmissionService submissions, SendIntentCoordinator sends,
                           GenerationRepository repository, ProjectTxSupport transactions) {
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
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        if (!dispatching.add(taskId)) {
            return CompletableFuture.completedFuture(TaskResults.failed(Code.RESOURCE_BUSY,
                    "该任务正在执行，不能重复派发"));
        }
        CompletionStage<Result<DispatchOutcome>> result = sends.dispatch(session, taskId);
        result.whenComplete((ignored, failure) -> dispatching.remove(taskId));
        return result;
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

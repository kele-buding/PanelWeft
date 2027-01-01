package org.panelweft.generation.task;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.Code;
import org.panelweft.api.Link;
import org.panelweft.api.OperationId;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TaskId;
import org.panelweft.api.Use;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.store.PlanAttempts;
import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.store.TaskInputRecord;
import org.panelweft.generation.store.TaskRecord;

/**
 * Accepts a frozen preview exactly once per operation id. It never calls a provider, never
 * mutates a Core asset and never creates a formal frame. A successful confirmation only creates
 * QUEUED task + inputs + PREPARED attempt 1 for the later send coordinator.
 */
public final class SubmissionService {
    private final GenerationRepository repository;
    private final ProjectTxSupport transactions;
    private final ContextDraftService contexts;
    private final PreviewRegistry previews;
    private final Clock clock;

    public SubmissionService(GenerationRepository repository, ProjectTxSupport transactions,
                             ContextDraftService contexts, PreviewRegistry previews, Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.previews = Objects.requireNonNull(previews, "previews");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public CompletionStage<Result<TaskView>> confirm(GenerationPreview preview,
                                                     OperationId operationId) {
        Objects.requireNonNull(preview, "preview");
        Objects.requireNonNull(operationId, "operationId");
        Session session = preview.session();
        return transactions.read(session, () -> {
                    TaskRecord existing = repository.findTaskByOperation(session, operationId);
                    return existing == null
                            ? Optional.<Result<TaskView>>empty()
                            : Optional.of(replay(session, existing, preview));
                })
                .thenCompose(existing -> {
                    if (existing.isPresent()) {
                        return CompletableFuture.completedFuture(existing.get());
                    }
                    if (!previews.isCurrent(preview)) {
                        return write(preview, operationId, TaskResults.failed(Code.STALE_QUERY,
                                "预览已失效，请重新核对后确认"));
                    }
                    return contexts.revalidate(preview)
                            .thenCompose(validated -> write(preview, operationId, validated));
                })
                .exceptionally(TaskResults::storageFailure);
    }

    private CompletionStage<Result<TaskView>> write(GenerationPreview preview,
                                                    OperationId operationId,
                                                    Result<ResolvedContext> validation) {
        return transactions.write(preview.session(),
                () -> previews.locked(() -> accept(preview, operationId, validation)),
                written -> written.status() == Status.OK)
                .thenApply(result -> {
                    if (result.status() == Status.OK) {
                        previews.invalidate(preview);
                    }
                    return result;
                });
    }

    private Result<TaskView> accept(GenerationPreview preview, OperationId operationId,
                                    Result<ResolvedContext> validation) {
        Session session = preview.session();
        // Another confirmation may have committed during revalidation. Replay its full
        // result inside this transaction, even when the original preview is now stale.
        TaskRecord existing = repository.findTaskByOperation(session, operationId);
        if (existing != null) {
            return replay(session, existing, preview);
        }
        if (validation.status() != Status.OK) {
            return TaskResults.copyFailure(validation);
        }
        if (!previews.isCurrent(preview)) {
            return TaskResults.failed(Code.STALE_QUERY, "预览已失效，请重新核对后确认");
        }
        ResolvedContext resolved = validation.value();
        if (repository.hasOpenAttempt(session)) {
            return TaskResults.failed(Code.RESOURCE_BUSY,
                    "已有生成任务在执行，请等待其结束或核对原任务");
        }
        if (repository.findTask(session, preview.taskId()) != null) {
            return TaskResults.failed(Code.STATE_CONFLICT, "任务编号已存在");
        }
        Instant now = clock.instant();
        var plan = preview.plan();
        TaskRecord task = new TaskRecord(
                preview.taskId(), session.project(), operationId, TaskState.QUEUED,
                plan == null ? null : plan.plan().id(), plan == null ? null : plan.step().spec().id(),
                preview.shot(), preview.originalFrame(), preview.endpoint(),
                preview.settingRevision(), preview.prompt(), preview.parameters(),
                preview.parameters().count(), 0, 0,
                resolved.capability().capabilities().query(),
                resolved.capability().capabilities().cancel(),
                1, now, now, now, "已受理，等待执行");
        AttemptRecord attempt = new AttemptRecord(preview.taskId(), 1,
                AttemptRecord.Phase.PREPARED, AttemptRecord.RemoteOutcome.NOT_SENT,
                AttemptRecord.DeliveryState.NOT_STARTED, operationId, now,
                null, null, null, null, null, "等待发送", 0,
                task.planId(), task.planStepId(), plan == null ? null : plan.plan().revision(),
                plan == null ? null : new OperationId(java.util.UUID.randomUUID()), null, "NONE");
        var conflict = repository.conflictingTask(session, task, expectedInputs(preview));
        if (conflict != null) {
            return TaskResults.failed(Code.STATE_CONFLICT, "相同请求仍待核对，请查看原任务", conflict.value().toString());
        }
        if (!repository.insertConfirmation(session, task, expectedInputs(preview), attempt)) {
            return TaskResults.failed(Code.STATE_CONFLICT, "确认写入发生并发冲突");
        }
        if (plan != null) PlanAttempts.queue(session, task);
        return TaskResults.ok(TaskViewMapper.view(task));
    }

    private Result<TaskView> replay(Session session, TaskRecord task, GenerationPreview preview) {
        if (!matches(session, task, preview)) {
            return TaskResults.failed(Code.OPERATION_MISMATCH,
                    "确认号已被不同内容的请求使用");
        }
        if (repository.findAttempt(session, task.taskId(), 1) == null) {
            return TaskResults.failed(Code.PERSISTENCE_ERROR, "任务尝试记录缺失");
        }
        return TaskResults.ok(TaskViewMapper.view(task));
    }

    private boolean matches(Session session, TaskRecord task, GenerationPreview preview) {
        return task.taskId().equals(preview.taskId())
                && Objects.equals(task.planId(), preview.plan() == null ? null : preview.plan().plan().id())
                && Objects.equals(task.planStepId(), preview.plan() == null ? null : preview.plan().step().spec().id())
                && task.shot().equals(preview.shot())
                && Objects.equals(task.originalFrame(), preview.originalFrame())
                && task.prompt().equals(preview.prompt())
                && task.endpoint().equals(preview.endpoint())
                && task.parameters().equals(preview.parameters())
                && task.configRevision() == preview.settingRevision()
                && repository.findInputs(session, task.taskId()).equals(expectedInputs(preview));
    }

    private static List<TaskInputRecord> expectedInputs(GenerationPreview preview) {
        List<TaskInputRecord> inputs = new ArrayList<>();
        inputs.add(new TaskInputRecord(preview.taskId(), 1, preview.shot(),
                Use.SOURCE, preview.plan() == null ? "shot" : preview.plan().source().position(),
                preview.plan() == null ? null : preview.plan().source().note()));
        int ordinal = 2;
        for (Link link : preview.selectedLinks()) {
            inputs.add(new TaskInputRecord(preview.taskId(), ordinal++, link.input(),
                    link.use(), link.position(), link.note()));
        }
        return List.copyOf(inputs);
    }
}

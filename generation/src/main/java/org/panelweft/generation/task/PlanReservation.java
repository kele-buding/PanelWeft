package org.panelweft.generation.task;

import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.*;
import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.PlanAttempts;
import org.panelweft.generation.store.ProjectTxSupport;

import static org.panelweft.generation.store.AttemptRecord.Phase.PLAN_STARTING;

/** Both operations run under TaskCoordinator's session lock. No network work inside a transaction. */
record PlanReservation(GenerationRepository repository, ProjectTxSupport transactions, BooleanSupplier pending) {
    CompletionStage<Result<Unit>> reserve(Session session, AttemptRecord expected) {
        return transactions.<Result<Unit>>write(session, () -> {
            var checked = TaskEvidence.read(repository, session, expected.taskId(), expected.attemptNo());
            if (checked.status() != Status.OK) return TaskResults.copyFailure(checked);
            var current = checked.value().attempt();
            if (current.phase() != PLAN_STARTING || checked.value().intent() != null
                    || !sameBinding(expected, current)) {
                return TaskResults.failed(Code.STATE_CONFLICT, "原计划任务或尝试已变化，请重新核对");
            }
            if (pending.getAsBoolean() || repository.hasOpenAttempt(session)) {
                return TaskResults.failed(Code.RESOURCE_BUSY, "请等待当前请求完成或核对已收到的响应");
            }
            return PlanAttempts.prepare(session, current) ? TaskResults.ok(Unit.DONE)
                    : TaskResults.failed(Code.STATE_CONFLICT, "无法确认原尝试的启动反馈，请重新核对");
        }, result -> result.status() == Status.OK).exceptionally(TaskResults::storageFailure);
    }

    /** Drop only the local reservation. Retain the original confirmation, plan feedback and intent protection. */
    CompletionStage<Result<TaskView>> release(Session session, AttemptRecord expected) {
        return transactions.<Result<TaskView>>write(session, () -> {
            var checked = TaskEvidence.read(repository, session, expected.taskId(), expected.attemptNo());
            if (checked.status() != Status.OK) return TaskResults.copyFailure(checked);
            var proof = checked.value();
            if (!sameBinding(expected, proof.attempt())) {
                return TaskResults.failed(Code.STATE_CONFLICT, "原计划任务绑定已变化，请重新核对");
            }
            if (!proof.reservedPlan()) return TaskResults.ok(TaskViewMapper.view(proof.task()));
            if (pending.getAsBoolean()) return TaskResults.failed(Code.RESOURCE_BUSY, "请先核对已收到的原响应");
            return repository.releasePlanReservation(session, proof.attempt())
                    ? TaskResults.ok(TaskViewMapper.view(proof.task()))
                    : TaskResults.failed(Code.STATE_CONFLICT, "未能核实未发送，请核对原任务");
        }, result -> result.status() == Status.OK).exceptionally(TaskResults::storageFailure);
    }

    private static boolean sameBinding(AttemptRecord expected, AttemptRecord current) {
        return current.planId() != null && current.planId().equals(expected.planId())
                && current.planStepId().equals(expected.planStepId())
                && current.operationId().equals(expected.operationId())
                && Objects.equals(current.planRevisionSeen(), expected.planRevisionSeen())
                && Objects.equals(current.startFeedbackOperationId(), expected.startFeedbackOperationId());
    }
}

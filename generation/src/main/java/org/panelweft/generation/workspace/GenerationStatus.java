package org.panelweft.generation.workspace;

import java.util.Objects;
import java.util.UUID;
import org.panelweft.api.*;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.store.*;

/** Read the current attempt and its candidate in the same transaction. A parked task has
 * no worker: QUEUED with an explicit action, never an invented terminal inference failure. */
record GenerationStatus(TaskId task, UUID step, CandidateRecord candidate, JobState state, String message) {
    record Evidence(TaskRecord task, AttemptRecord attempt, CandidateRecord image) {
        static Evidence read(GenerationRepository repository, Session session, TaskId id) {
            var task = repository.findTask(session, id);
            if (task == null) return null;
            int number = task.currentAttemptNo();
            return new Evidence(task, repository.findAttempt(session, id, number),
                    repository.findCandidate(session, id, number, 1));
        }

        boolean needsPlan() {
            return task.planId() != null && registered() && image.state() == CandidateRecord.State.AVAILABLE;
        }

        boolean registered() {
            return task.state() == TaskState.SUCCEEDED && attempt != null
                    && task.taskId().equals(attempt.taskId()) && task.currentAttemptNo() == attempt.attemptNo()
                    && attempt.phase() == AttemptRecord.Phase.CLOSED
                    && attempt.remoteOutcome() == AttemptRecord.RemoteOutcome.SUCCEEDED
                    && attempt.deliveryState() == AttemptRecord.DeliveryState.READY
                    && CandidateTab.registered(image) && task.taskId().equals(image.taskId())
                    && task.currentAttemptNo() == image.attemptNo();
        }

        GenerationStatus describe(boolean active, Plan plan) {
            if (registered()) {
                var text = switch (image.state()) {
                    case ADOPTED -> "候选已采用";
                    case REJECTED -> task.planId() == null ? "候选已拒绝" : "唯一候选已拒绝，如需重绘请重新规划";
                    default -> needsPlan() && !ready(plan)
                            ? "候选已登记，计划反馈待核对" : "候选已登记，等待审核";
                };
                return new GenerationStatus(task.taskId(), task.planStepId(), image, JobState.COMPLETED, text);
            }
            if (attempt == null || !task.taskId().equals(attempt.taskId())
                    || task.currentAttemptNo() != attempt.attemptNo())
                return pending("尝试记录待核对，请重新读取原任务");
            if (task.state() == TaskState.UNCERTAIN && attempt.remoteOutcome() != AttemptRecord.RemoteOutcome.ACCEPTED)
                return pending("请求结果未知，请核对原任务，可能已计费，请勿重发");
            if (task.state() == TaskState.CANCELLED) return status(JobState.CANCELLED, "已取消");
            if (task.state() == TaskState.CANCELLING) return status(JobState.CANCELLING, "正在取消");
            return switch (attempt.remoteOutcome()) {
                case UNKNOWN -> pending("请求结果未知，请核对原任务，可能已计费，请勿重发");
                case ACCEPTED -> pending("服务已受理，结果待核对，请勿重发");
                case FAILED -> status(JobState.FAILED, "生成失败 · 服务明确返回失败");
                case CANCELLED -> status(JobState.CANCELLED, "已取消");
                case NOT_SENT -> switch (attempt.phase()) {
                    case SENDING -> active ? running("正在等待模型响应") : pending("请求结果未知，请核对原任务，请勿重发");
                    case CLOSED -> status(JobState.FAILED, "请求确定未发送");
                    default -> active ? running("正在准备生成请求") : pending("尚未发送，请核对原任务");
                };
                case SUCCEEDED -> delivery(active);
            };
        }

        private boolean ready(Plan plan) {
            return plan != null && task.planId().equals(plan.id()) && plan.ordered().stream().anyMatch(step ->
                    task.planStepId().equals(step.spec().id()) && task.taskId().equals(step.task())
                    && Objects.equals(task.currentAttemptNo(), step.attempt())
                    && step.state() == StepState.AWAITING_ACCEPTANCE);
        }

        private GenerationStatus delivery(boolean active) {
            if (image != null && (image.state() == CandidateRecord.State.UNREADABLE
                    || image.state() == CandidateRecord.State.RETAIN_FAILED
                    || attempt.deliveryState() == AttemptRecord.DeliveryState.UNRECOVERABLE)) {
                return status(JobState.FAILED, "模型已返回结果，原件不可用或登记失败，请核对原任务");
            }
            if (task.state() == TaskState.SUCCEEDED || image == null)
                return pending("候选状态无法确认，请重新读取原任务");
            if (image.state() == CandidateRecord.State.EXPECTED && task.endpoint().mode() == Mode.REAL) {
                if (attempt.deliveryState() == AttemptRecord.DeliveryState.FAILED_RETRYABLE) {
                    String reason = switch (Objects.requireNonNullElse(attempt.errorCode(), "")) {
                        case "FORBIDDEN" -> "图片地址已过期或访问被拒";
                        case "RESOURCE_UNREADABLE" -> "下载内容不可用";
                        default -> "图片下载失败";
                    };
                    return pending("生成成功，" + reason + "，请在原任务中恢复下载，不会重新生成");
                }
                return active ? running("已获得生成结果，正在下载原图")
                        : pending("已获得生成结果，请核对原任务并恢复下载");
            }
            if (image.downloadedSha256() != null || attempt.deliveryState() == AttemptRecord.DeliveryState.READY)
                return active ? running("原图已保存，正在登记候选") : pending("原图已保存，候选登记待核对");
            return active ? running("正在保存生成原图") : pending("原图待核对，请查看原任务");
        }

        private GenerationStatus running(String text) { return status(JobState.RUNNING, text); }
        private GenerationStatus pending(String text) { return status(JobState.QUEUED, text); }
        private GenerationStatus status(JobState state, String text) {
            return new GenerationStatus(task.taskId(), task.planStepId(), null, state, text);
        }
    }
}

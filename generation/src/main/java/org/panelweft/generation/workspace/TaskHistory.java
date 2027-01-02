package org.panelweft.generation.workspace;

import java.util.*;
import org.panelweft.api.*;
import org.panelweft.generation.store.*;

/** One transaction, all original attempts. Never materialise a signed URL or conflate an intent with a call. */
record TaskHistory(TaskRecord task, List<TaskInputRecord> inputs, List<Attempt> attempts) {
    record Send(SendIntentRecord intent, CallRecord call) {}
    record Attempt(AttemptRecord attempt, List<Send> sends, CandidateRecord candidate, boolean remote) {}

    static TaskHistory read(GenerationRepository repo, Session session, TaskId id) {
        var task = repo.findTask(session, id);
        if (task == null) return null;
        var history = new ArrayList<Attempt>();
        for (var attempt : repo.listAttempts(session, id)) {
            int number = attempt.attemptNo();
            var image = repo.findCandidate(session, id, number, 1);
            var calls = repo.listIntents(session, id, number).stream()
                    .map(intent -> new Send(intent, repo.findCallByIntent(session, intent.intentId()))).toList();
            history.add(new Attempt(attempt, calls, image,
                    image != null && repo.findRemoteImage(session, image.candidateId()) != null));
        }
        return new TaskHistory(task, repo.findInputs(session, id), List.copyOf(history));
    }

    static String usage(CallRecord call) {
        if (call == null) return "无已核实调用 · 用量与费用未知";
        var cost = call.costAmount() == null ? "未提供" :
                call.costAmount().toPlainString() + " " + Objects.requireNonNullElse(call.currency(), "币种未提供");
        return (call.mode() == Mode.MOCK ? "模拟调用" : "真实调用") + " " + call.callNo()
                + " · 费用 " + cost + "\n输入 / 输出 / 总计 Token　" + number(call.inputTokens())
                + " / " + number(call.outputTokens()) + " / " + number(call.totalTokens())
                + "　图片 " + number(call.reportedImageCount());
    }

    private static String number(Integer value) { return value == null ? "未知" : value.toString(); }

    static String outcome(AttemptRecord attempt) {
        return switch (attempt.remoteOutcome()) {
            case NOT_SENT -> switch (attempt.phase()) {
                case SENDING -> "派发中 · 发送结果尚未确认";
                case CLOSED -> "未发送";
                default -> "等待发送";
            };
            case ACCEPTED -> "服务已受理，结果待核对";
            case UNKNOWN -> "远端结果未知，可能已执行或计费。直返服务无法查询原调用，请勿重发";
            case FAILED -> "服务明确返回失败";
            case CANCELLED -> "已取消";
            case SUCCEEDED -> switch (attempt.deliveryState()) {
                case READY -> attempt.phase() == AttemptRecord.Phase.CLOSED
                        ? "服务已返回，原图已登记" : "原图已准备，仍需核对登记";
                case RETRIEVING -> "已收到响应，正在下载生成图片";
                case FAILED_RETRYABLE -> "已收到响应，本地交付失败，请恢复原图";
                case UNRECOVERABLE -> "已收到响应，本地原图无法恢复";
                default -> "已收到响应，正在交付原图";
            };
        };
    }

    String trace() {
        var detail = new StringBuilder("任务 ").append(task.taskId().value())
                .append("\n确认号 ").append(task.submitOperationId().value());
        if (task.planId() != null)
            detail.append("\n计划 ").append(task.planId()).append("\n步骤 ").append(task.planStepId());
        for (var row : attempts) {
            var attempt = row.attempt();
            detail.append("\n尝试 ").append(attempt.attemptNo()).append(" · ").append(attempt.phase())
                    .append(" / ").append(attempt.remoteOutcome()).append(" / ").append(attempt.deliveryState())
                    .append(" · 下载失败 ").append(attempt.fetchFailures());
            if (attempt.errorCode() != null) detail.append(" · ").append(attempt.errorCode());
            if (row.candidate() != null) detail.append("\n候选 ").append(row.candidate().candidateId().value());
            for (var send : row.sends()) {
                detail.append("\n意图 ").append(send.intent().intentId()).append(" · ").append(send.intent().state())
                        .append(" / ").append(send.intent().sendEvidence());
                var call = send.call();
                if (call == null) continue;
                detail.append("\n调用 ").append(call.callId()).append(" · ").append(call.remoteOutcome())
                        .append(" · HTTP ").append(number(call.httpStatus())).append(" · ").append(call.usageSource());
                if (call.errorCode() != null) detail.append(" · ").append(call.errorCode());
                if (call.providerRequestId() != null) detail.append("\n服务请求 ").append(call.providerRequestId());
            }
        }
        return detail.toString();
    }
}

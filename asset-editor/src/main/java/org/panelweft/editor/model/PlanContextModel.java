package org.panelweft.editor.model;

import java.util.Objects;
import org.panelweft.api.Step;
import org.panelweft.api.StepState;
import org.panelweft.api.Work;
import org.panelweft.editor.service.PlanStepHandoff;

/**
 * Pure presentation state for the shared plan-step context bar. Keeping it free of JavaFX
 * makes the banner/exit/verify/ack rules testable without a display toolkit.
 */
public record PlanContextModel(
        String heading,
        String stateText,
        String stateStyle,
        String reason,
        String ackText,
        boolean showStart,
        boolean canStart,
        boolean showReload,
        boolean canReload,
        boolean showExit,
        boolean canExit,
        boolean showVerify,
        boolean canVerify,
        boolean showRetryAck,
        boolean canRetryAck,
        boolean exited) {

    public static PlanContextModel of(PlanStepHandoff handoff, boolean editorBusy,
                                      boolean verifying, boolean retryingAck, boolean reloading) {
        Objects.requireNonNull(handoff, "handoff");
        PlanMode mode = handoff.mode();
        boolean plan = handoff.planContext();
        boolean busy = handoff.busy();
        boolean exited = mode == PlanMode.EXITED;
        Step step = handoff.step();

        String heading = "计划步骤" + (step == null ? "" : " · " + work(step.spec().work()))
                + (plan ? " · 修订 " + handoff.expectedRevision() : "");
        String stateText;
        String stateStyle;
        switch (mode) {
            case LOCATED -> { stateText = "已定位，尚未开始"; stateStyle = "hint"; }
            case STARTING -> { stateText = "正在开始执行…"; stateStyle = "hint"; }
            case ACTIVE -> { stateText = "执行中，可保存"; stateStyle = "success"; }
            case RESTORING -> { stateText = "保存失败，正在核对"; stateStyle = "warning"; }
            case BLOCKED -> { stateText = "已阻断"; stateStyle = "warning"; }
            case FEEDBACK_UNKNOWN -> { stateText = "反馈结果待核对"; stateStyle = "error"; }
            case EXITED -> { stateText = "已退出计划编辑"; stateStyle = "muted"; }
            default -> { stateText = ""; stateStyle = "muted"; }
        }
        String reason = switch (mode) {
            case EXITED -> "已退出计划编辑：后续保存按独立编辑提交，不写入步骤（Write.step 为空）。";
            case BLOCKED -> firstText(handoff.blockReason(),
                    handoff.problem() == null ? null : handoff.problem().message(),
                    "计划步骤当前不可保存");
            case FEEDBACK_UNKNOWN -> firstText(handoff.blockReason(),
                    "计划反馈结果待核对，请只核对原操作");
            case LOCATED -> "步骤已定位，尚未开始；点击「开始执行」复验通过后才能保存。";
            case STARTING -> "正在复验计划并提交开始反馈…";
            case ACTIVE -> handoff.restricted()
                    ? "保存失败待核实：仅可重存受保护的同一原稿。"
                    : "步骤执行中，可保存；提交后自动核对步骤结果。";
            case RESTORING -> "保存失败，正在核对步骤与原稿…";
            default -> "";
        };
        boolean ackFailed = handoff.ackProblem() != null;
        boolean hasPendingAck = !handoff.pendingAcknowledgements().isEmpty();
        String ackText = ackFailed
                ? "计划反馈已处理，交付确认失败待重试；重试只确认原操作，不会重发反馈或增加计划修订。"
                : hasPendingAck ? "计划反馈已处理，正在确认交付…" : "";

        boolean showStart = plan && !exited && mode == PlanMode.LOCATED
                && step != null && step.state() == StepState.READY;
        boolean canStart = showStart && !busy && !reloading;
        boolean showReload = plan && !exited;
        boolean canReload = showReload && !busy && !reloading;
        boolean showExit = plan && !exited;
        boolean canExit = showExit && !busy && !editorBusy;
        boolean showVerify = plan && mode == PlanMode.FEEDBACK_UNKNOWN;
        boolean canVerify = showVerify && !verifying;
        boolean showRetryAck = plan && (ackFailed || hasPendingAck);
        boolean canRetryAck = showRetryAck && ackFailed && !handoff.acknowledging() && !retryingAck;

        return new PlanContextModel(heading, stateText, stateStyle, reason, ackText,
                showStart, canStart, showReload, canReload, showExit, canExit,
                showVerify, canVerify, showRetryAck, canRetryAck, exited);
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return "";
    }

    private static String work(Work work) {
        return switch (work) {
            case MANUAL -> "手动修改";
            case GENERATE -> "生成";
            case REPLACE -> "换图";
        };
    }
}

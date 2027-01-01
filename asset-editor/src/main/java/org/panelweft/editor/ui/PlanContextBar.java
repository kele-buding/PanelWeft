package org.panelweft.editor.ui;

import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.panelweft.api.Problem;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.model.PlanContextModel;
import org.panelweft.editor.model.PlanMode;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.PlanStepHandoff;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Location;
import org.panelweft.ui.Ui;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;

/**
 * Compact shared context bar above settings/novel/script/shot editor pages. Opening a
 * plan step only locates it; the user explicitly starts it here. Exit is explicit and
 * invalidates late reloads in PlanStepHandoff. Pending feedback acknowledgements keep
 * their original key and can be retried here without resending the feedback.
 */
final class PlanContextBar extends VBox {
    private final EditorServices services;
    private final Workbench workbench;
    private final UiScheduler ui;
    private final PlanStepHandoff handoff;
    private final BooleanSupplier editorBusy;
    private final Runnable changed;
    private final RequestToken targetToken = new RequestToken();

    private final Label heading = Ui.label("计划步骤", "section");
    private final Label target = Ui.label("", "muted");
    private final Label state = Ui.label("", "hint");
    private final Label reason = bannerLabel("muted");
    private final Label ack = bannerLabel("warning");
    private final Button start = Ui.button("开始执行", Icon.PLAY, this::start);
    private final Button reload = Ui.button("重读计划", Icon.REFRESH, this::reload);
    private final Button back = Ui.button("返回计划", Icon.PLAN, this::back);
    private final Button exit = Ui.button("退出计划编辑", Icon.CLOSE, this::exit);
    private final Button verify = Ui.button("核对原操作", Icon.CHECK, this::verify);
    private final Button retryAck = Ui.button("重试确认交付", Icon.REFRESH, this::retryAck);
    private final FlowPane actions;

    private Ref namedTarget;
    private boolean verifying;
    private boolean retryingAck;
    private boolean reloading;
    private boolean closed;

    PlanContextBar(EditorServices services, Workbench workbench, UiScheduler ui,
                   PlanStepHandoff handoff, BooleanSupplier editorBusy, Runnable changed) {
        this.services = services;
        this.workbench = workbench;
        this.ui = ui;
        this.handoff = handoff;
        this.editorBusy = editorBusy == null ? () -> false : editorBusy;
        this.changed = changed == null ? () -> { } : changed;
        getStyleClass().add("plan-context");
        setSpacing(4);
        start.getStyleClass().add("primary");
        actions = EditorLayout.actions(start, reload, back, exit, verify, retryAck);
        var top = Ui.row(8, heading, target, Ui.spacer(), state);
        top.setMinWidth(0);
        getChildren().addAll(top, reason, ack, actions);
        refresh();
    }

    void refresh() {
        if (closed) return;
        var model = PlanContextModel.of(handoff, editorBusy.getAsBoolean(), verifying, retryingAck, reloading);
        heading.setText(model.heading());
        state.setText(model.stateText().isBlank() ? "" : "状态：" + model.stateText());
        setStyle(state, model.stateStyle());
        reason.setText(model.reason());
        reason.setVisible(!model.reason().isBlank());
        reason.setManaged(!model.reason().isBlank());
        if (model.stateStyle().equals("error") || model.stateStyle().equals("warning")) {
            setStyle(reason, "error");
        } else {
            setStyle(reason, "muted");
        }
        ack.setText(model.ackText());
        ack.setVisible(!model.ackText().isBlank());
        ack.setManaged(!model.ackText().isBlank());
        show(start, model.showStart(), model.canStart());
        show(reload, model.showReload(), model.canReload());
        show(back, !model.exited() && handoff.planId() != null && handoff.stepId() != null, !handoff.busy());
        show(exit, model.showExit(), model.canExit());
        show(verify, model.showVerify(), model.canVerify());
        show(retryAck, model.showRetryAck(), model.canRetryAck());
        boolean any = back.isVisible() || model.showStart() || model.showReload() || model.showExit()
                || model.showVerify() || model.showRetryAck();
        actions.setVisible(any);
        actions.setManaged(any);
        updateTarget();
    }

    private static void show(Button button, boolean visible, boolean enabled) {
        button.setVisible(visible);
        button.setManaged(visible);
        button.setDisable(!enabled);
    }

    private static void setStyle(Label label, String style) {
        label.getStyleClass().removeAll("muted", "hint", "success", "warning", "error");
        if (style != null && !style.isBlank()) label.getStyleClass().add(style);
    }

    private void updateTarget() {
        Ref base = handoff.targetBase();
        if (base == null) {
            namedTarget = null;
            targetToken.invalidate();
            target.setText(handoff.targetBase() == null && handoff.step() == null ? "" : "目标待核对");
            return;
        }
        if (base.equals(namedTarget)) return;
        namedTarget = base;
        target.setText("目标 " + EditorText.shortId(base.asset().value())
                + " · " + EditorText.shortId(base.version().value()));
        long token = targetToken.next();
        try {
            services.queries().detail(new Query(handoff.session(), UUID.randomUUID()), base)
                    .whenComplete((result, error) -> ui.run(() -> {
                        if (closed || !targetToken.accepts(token) || !base.equals(namedTarget)) return;
                        if (error == null && result != null && result.status() == Status.OK) {
                            var detail = result.value();
                            if (!base.equals(detail.info().ref())) return;
                            target.setText("计划基准 " + detail.name() + " V" + detail.info().versionNumber());
                        }
                    }));
        } catch (RuntimeException ignored) {
            // Keep the short identifier shown above.
        }
    }

    private static Label bannerLabel(String style) {
        var label = Ui.label("", style);
        label.setWrapText(true);
        label.setMinHeight(Region.USE_PREF_SIZE);
        label.setMaxWidth(Double.MAX_VALUE);
        label.setVisible(false);
        label.setManaged(false);
        return label;
    }

    private void back() {
        var route = new Location(View.PLAN, handoff.session(), null, null, null, null, null, null,
                null, null, handoff.planId(), handoff.stepId());
        workbench.open(route).whenComplete((reply, failure) -> ui.run(() -> {
            if (!closed && (failure != null || reply == null || reply.status() != Status.OK)) {
                workbench.notifyUser("无法返回原计划，请核对计划及步骤", Optional.empty());
            }
        }));
    }

    private void start() {
        if (handoff.mode() != PlanMode.LOCATED || reloading) return;
        handoff.start().whenComplete((result, error) -> ui.run(() -> {
            if (closed) return;
            refresh();
            changed.run();
            if (result != null && result.status() == Status.OK) {
                workbench.notifyUser("步骤已开始，可编辑并保存", Optional.empty());
            } else {
                workbench.notifyUser("开始执行失败：" + describe(result, error), problem(result));
            }
        }));
    }

    private void reload() {
        reloading = true;
        refresh();
        handoff.reloadPlan().whenComplete((result, error) -> ui.run(() -> {
            reloading = false;
            if (closed) return;
            refresh();
            changed.run();
            if (result != null && result.status() == Status.OK) {
                workbench.notifyUser("已重读计划并核对上下文", Optional.empty());
            } else {
                workbench.notifyUser("重读计划未通过：" + describe(result, error), problem(result));
            }
        }));
    }

    private void exit() {
        var result = handoff.exitPlanContext(editorBusy.getAsBoolean());
        refresh();
        if (result.status() != Status.OK) {
            workbench.notifyUser("不能退出计划编辑：" + describe(result, null),
                    result.problem() == null ? Optional.empty() : Optional.of(result.problem()));
        } else {
            changed.run();
            workbench.notifyUser("已退出计划编辑，后续保存按独立编辑处理", Optional.empty());
        }
    }

    private void verify() {
        verifying = true;
        refresh();
        handoff.verifyFeedbackUnknown().whenComplete((result, error) -> ui.run(() -> {
            verifying = false;
            if (closed) return;
            refresh();
            changed.run();
            if (result == null || result.status() != Status.OK) {
                workbench.notifyUser("核对原操作失败：" + describe(result, error), problem(result));
            } else if (handoff.feedbackUnknown()) {
                workbench.notifyUser("原操作结果仍待核对，请稍后再试", Optional.empty());
            } else {
                workbench.notifyUser("已按原操作核对计划反馈", Optional.empty());
            }
        }));
    }

    private void retryAck() {
        retryingAck = true;
        refresh();
        handoff.retryAcknowledge().whenComplete((result, error) -> ui.run(() -> {
            retryingAck = false;
            if (closed) return;
            refresh();
            changed.run();
            if (result == null || result.status() != Status.OK) {
                workbench.notifyUser("交付确认仍失败：" + describe(result, error), problem(result));
            } else if (handoff.pendingAcknowledgements().isEmpty()) {
                workbench.notifyUser("计划反馈交付已确认", Optional.empty());
            }
        }));
    }

    private static String describe(Result<?> result, Throwable error) {
        if (result != null && result.problem() != null && result.problem().message() != null) {
            return result.problem().message();
        }
        return error == null ? "操作失败" : "操作异常";
    }

    private static Optional<Problem> problem(Result<?> result) {
        return result == null || result.problem() == null ? Optional.empty() : Optional.of(result.problem());
    }

    void close() {
        if (closed) return;
        closed = true;
        targetToken.invalidate();
    }
}

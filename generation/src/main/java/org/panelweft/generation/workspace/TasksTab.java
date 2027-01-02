package org.panelweft.generation.workspace;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.store.*;
import org.panelweft.ui.*;

final class TasksTab extends StudioTab {
    private TaskBrowser list;
    private SourcePicker picker;
    private int stamp;
    private String notice;
    private Runnable unsubscribe = () -> {};

    TasksTab(GenerationWorkspace studio, Location target) {
        super(studio, target);
        if (at.task() == null) {
            list = new TaskBrowser(studio);
            list.setPrefHeight(440);
            picker = new SourcePicker(studio, Kind.SHOT, "选择分镜并生成",
                    info -> studio.host.open(studio.at(View.GENERATE, info.ref())));
            body.getChildren().addAll(Ui.label("生成记录", "headline"), Ui.section("从分镜开始", picker), list);
            actions.getItems().addAll(Ui.button("刷新", Icon.REFRESH, list::refresh),
                    Ui.button("生成设置", Icon.SETTINGS, () -> studio.settings(root.getScene().getWindow())));
        } else {
            unsubscribe = studio.listen(() -> { if (!busy) load(); });
            load();
        }
    }

    private void refreshTask() {
        studio.jobs.reload(at.task());
        load();
    }

    private void load() {
        int token = ++stamp;
        studio.transactions.read(at.session(), () -> TaskHistory.read(studio.repository, at.session(), at.task()))
                .whenCompleteAsync((snapshot, error) -> {
                    if (closed || stamp != token || busy) return;
                    if (error != null || snapshot == null) {
                        message.setText("无法读取任务，已保留上次结果，请刷新");
                        actions.getItems().setAll(Ui.button("刷新", Icon.REFRESH, this::refreshTask));
                        return;
                    }
                    var task = snapshot.task();
                    if (at.plan() != null && (!at.plan().equals(task.planId()) || !java.util.Objects.equals(at.step(), task.planStepId()))) {
                        message.setText("任务与当前计划步骤不符");
                        return;
                    }
                    display(snapshot);
                }, studio::runLater);
    }

    private void display(TaskHistory history) {
        int token = stamp;
        var task = history.task();
        var sources = new VBox(6);
        actions.getItems().setAll(Ui.button("刷新", Icon.REFRESH, this::refreshTask),
                go("来源分镜", Icon.SHOT, studio.at(View.HISTORY, task.shot())));
        body.getChildren().setAll(wrap(service(task.endpoint()) + " · " + output(task.parameters())),
                wrap("创建 " + date(task.createdAt()) + "　更新 " + date(task.updatedAt())));
        var current = history.attempts().stream()
                .filter(row -> row.attempt().attemptNo() == task.currentAttemptNo()).findFirst().orElse(null);
        if (current == null) {
            message.setText("无法核实当前尝试，请刷新原任务");
            return;
        }
        var evidence = new GenerationStatus.Evidence(task, current.attempt(), current.candidate());
        boolean live = studio.jobs.running(task.taskId());
        var extra = notice == null ? "" : "\n" + notice;
        notice = null;
        message.setText(evidence.describe(live, null).message() + extra);
        if (task.planId() != null) {
            planHeader(task.planId(), task.planStepId(), "任务 " + shortId(task.taskId().value()));
            if (task.state() == TaskState.FAILED || task.state() == TaskState.CANCELLED
                    || task.state() == TaskState.UNCERTAIN) {
                body.getChildren().add(wrap("若步骤仍在执行，请打开关联计划，选择“核对原任务”同步步骤状态。"));
            }
            var candidate = current.candidate();
            var state = wrap("读取计划步骤…");
            state.setId("task-plan-status");
            body.getChildren().add(state);
            studio.plans.read(new Location(View.GENERATE, at.session(), task.shot().asset(), task.shot(), null,
                    null, null, null, null, null, task.planId(), task.planStepId()))
                    .whenCompleteAsync((reply, error) -> {
                        if (closed || token != stamp || busy) return;
                        if (error != null || reply == null) state.setText("无法核实步骤，请刷新或打开关联计划");
                        else if (reply.status() != Status.OK) state.setText(reply.problem().message());
                        else {
                            message.setText(evidence.describe(live, reply.value().plan()).message() + extra);
                            var step = reply.value().step();
                            if (!task.taskId().equals(step.task()) || !Objects.equals(task.currentAttemptNo(), step.attempt())) {
                                state.setText("任务或尝试已变化，请返回计划核对。");
                            } else if (candidate != null && candidate.state() == CandidateRecord.State.REJECTED) {
                                state.setText("唯一候选已拒绝。原计划未完成，后续步骤缺少正式前置成果。如需重绘，请重新规划。");
                            } else if (candidate != null && candidate.state() == CandidateRecord.State.AVAILABLE
                                    && step.state() == StepState.RUNNING) {
                                state.setText("原候选已生成，计划状态尚未同步。点击「核对步骤就绪」尝试恢复，"
                                        + "不会重新调用模型。恢复成功后可继续采用原候选。");
                            } else state.setText("计划步骤 · " + state(step.state()) + "　"
                                    + Objects.requireNonNullElse(step.message(), ""));
                        }
                    }, studio::runLater);
        }
        for (var row : history.attempts()) {
            var attempt = row.attempt();
            var image = row.candidate();
            String outcome = attempt.attemptNo() == task.currentAttemptNo() && !evidence.needsPlan()
                    ? evidence.describe(live, null).message() : TaskHistory.outcome(attempt);
            body.getChildren().add(wrap("尝试 " + attempt.attemptNo() + " · " + outcome));
            if (row.sends().isEmpty()) body.getChildren().add(wrap("暂无发送记录，费用未提供"));
            for (var send : row.sends()) body.getChildren().add(wrap(TaskHistory.usage(send.call())));
            if (CandidateTab.registered(image)) {
                body.getChildren().add(new Picture(this, CandidateTab.state(image)).load(image.resourceId()));
                boolean rejected = task.planId() != null && image.state() == CandidateRecord.State.REJECTED;
                var view = go(rejected ? "查看拒绝记录" : "查看候选", Icon.REVIEW, studio.task(task.taskId(), image.candidateId()));
                view.setId("task-review");
                actions.getItems().addFirst(view);
                if (rejected && attempt.attemptNo() == task.currentAttemptNo()) {
                    var replan = go("重新规划", Icon.PLAN, studio.at(View.IMPACT, task.originalFrame()));
                    replan.setId("task-replan");
                    actions.getItems().add(replan);
                }
                if (image.adoptedAssetId() != null) actions.getItems().add(go("正式成果", Icon.IMAGE,
                        studio.at(View.FRAME, new Ref(image.adoptedAssetId(), image.adoptedVersionId()))));
            }
            if (!live && attempt.attemptNo() == task.currentAttemptNo()) recovery(task, row);
        }
        for (var input : history.inputs()) source(sources, input.input(), switch (input.useKind()) {
            case SOURCE -> "分镜";
            case CHARACTER -> "角色";
            case SCENE -> "场景";
            case PROP -> "道具";
            default -> "输入";
        });
        if (task.originalFrame() != null) source(sources, task.originalFrame(), "重绘原稿");
        var trace = read(history.trace(), 6);
        trace.setId("task-trace");
        body.getChildren().addAll(Ui.section("实际输入与原稿", sources),
                Ui.section("实际提示词", read(task.prompt(), 5)), more("任务编号、尝试与调用明细", trace));
    }

    private void source(VBox sources, Ref ref, String role) {
        var item = go("读取中…", Icon.HISTORY, studio.at(View.HISTORY, ref));
        item.setWrapText(true);
        sources.getChildren().add(item);
        int token = stamp;
        studio.assets.detail(studio.query(), ref).whenCompleteAsync((reply, error) -> {
            if (closed || token != stamp) return;
            item.setText(role + " · " + (error != null || reply == null || reply.value() == null ?
                    "引用失效" : caption(reply.value())));
        }, studio::runLater);
    }

    private void recovery(TaskRecord task, TaskHistory.Attempt row) {
        var local = studio.local;
        var taskId = task.taskId();
        int number = task.currentAttemptNo();
        if (task.planId() != null && task.state() == TaskState.QUEUED && row.sends().isEmpty()) {
            if (row.attempt().phase() == AttemptRecord.Phase.PREPARED) {
                body.getChildren().add(wrap("可先核对原任务。确认未发出后将释放执行位，核对本身不会发送请求。"));
                actions.getItems().add(Ui.button("核对原任务", Icon.REVIEW, () ->
                        run(() -> local.reconcile(at.session(), taskId, number))));
            } else if ("STARTED".equals(row.attempt().feedbackState())) {
                body.getChildren().add(wrap("原请求未发送，执行位已释放。步骤仍有效时可继续，失效时请回到关联计划重新规划。"));
            }
            if (task.endpoint().mode() == Mode.REAL && !local.supportsReal()) {
                body.getChildren().add(wrap("当前仅支持本地模拟，不能继续真实请求。"));
                return;
            }
            actions.getItems().add(Ui.button("继续原任务", Icon.PLAY, () -> resume(task)));
        } else if (task.state() != TaskState.SUCCEEDED) {
            actions.getItems().add(Ui.button("核对原任务", Icon.REVIEW, () ->
                    run(() -> local.reconcile(at.session(), taskId, number))));
        }
        if (task.planId() != null && !row.sends().isEmpty()
                && (task.state() == TaskState.FAILED || task.state() == TaskState.CANCELLED)
                && row.attempt().phase() == AttemptRecord.Phase.CLOSED
                && Set.of(AttemptRecord.RemoteOutcome.NOT_SENT, AttemptRecord.RemoteOutcome.FAILED,
                        AttemptRecord.RemoteOutcome.CANCELLED).contains(row.attempt().remoteOutcome())) {
            actions.getItems().add(Ui.button("核对失败反馈", Icon.PLAN, () -> run(() -> studio.plans.reconcileFailed(taskId))));
        }
        if (local.supportsReal() && row.remote() && row.candidate().state() == CandidateRecord.State.EXPECTED
                && task.state() == TaskState.RUNNING) {
            body.getChildren().add(wrap("已获得远程结果，原图尚未登记。恢复下载仅访问原图片地址，不重新推理。"));
            var download = Ui.button("恢复下载", Icon.IMAGE, () ->
                    confirm("恢复原图", "将联网重新下载已返回的原图，不重新推理。", () -> {
                        background(() -> local.download(taskId, number).thenCompose(reply -> reply.status() == Status.OK
                                ? local.retain(reply.value().candidateId())
                                : CompletableFuture.completedFuture(new Result<CandidateView>(
                                        reply.status(), null, reply.problem()))));
                    }));
            download.setId("task-resume-download");
            actions.getItems().addFirst(download);
        }
        if (task.planId() != null && row.candidate() != null
                && row.candidate().state() == CandidateRecord.State.AVAILABLE) {
            actions.getItems().add(Ui.button("核对步骤就绪", Icon.PLAN, () -> run(() -> studio.plans.restoreReady(taskId, null))));
        }
    }

    private void resume(TaskRecord task) {
        boolean real = task.endpoint().mode() == Mode.REAL;
        var setting = studio.selected();
        var receipt = studio.connections().cached(setting);
        if (real && (!task.endpoint().equals(setting.endpoint()) || task.configRevision() != setting.revision()
                || !setting.enabled() || receipt.isEmpty())) {
            message.setText("请在服务设置中选用并测试原服务。配置已变化时请返回计划核对，不会发出旧请求。");
            return;
        }
        String notice = real ? "\n接收地址　" + setting.endpoint().address()
                + (receipt.orElseThrow().catalogVerified() ? "" : "\n此地址暂不支持模型查询，调用权限尚未核实。")
                : "仅本地模拟。";
        confirm("继续已确认的原请求", (real ? COST_NOTICE + "\n" : "") + service(task.endpoint())
                + (real ? "\n" : " · ") + output(task.parameters())
                + "\n将按本页原提示词和版本启动步骤。" + notice, () -> {
            if (real && (!studio.selected().equals(setting) || !studio.connections().cached(setting).equals(receipt))) {
                message.setText("服务配置或连接状态已变化，请重新核对。");
                return;
            }
            background(() -> studio.plans.resume(studio.local, task.taskId()));
        });
    }

    /** A continued request or explicit GET can outlive this read-only detail page. */
    private <T> void background(Supplier<CompletionStage<Result<T>>> command) {
        if (closed || busy) return;
        if (studio.jobs.running()) {
            message.setText("已有生成任务正在执行，请在生成记录中查看进度");
            return;
        }
        actions.getItems().clear();
        studio.jobs.execute(at.task(), null, command);
        studio.jobs.background(at.task());
        message.setText("已在后台处理，可关闭任务详情。");
        load();
    }

    private <T> void run(Supplier<CompletionStage<Result<T>>> command) {
        if (closed || busy) return;
        busy(true);
        message.setText("正在核对原任务…");
        studio.jobs.execute(at.task(), null, command).whenCompleteAsync((result, error) -> {
            if (closed) return;
            busy(false);
            notice = error != null || result == null ? "操作结果未确认，请核对原任务"
                    : result.status() == Status.OK ? null : result.problem().message();
            load();
        }, studio::runLater);
    }

    @Override public void close() {
        super.close();
        unsubscribe.run();
        if (list != null) list.close();
        if (picker != null) picker.close();
    }
}

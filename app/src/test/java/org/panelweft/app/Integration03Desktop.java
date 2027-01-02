package org.panelweft.app;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.control.*;
import javafx.stage.Stage;
import org.panelweft.api.JobState;
import org.panelweft.api.JobView;
import org.panelweft.api.Mode;
import org.panelweft.api.TaskId;
import org.panelweft.generation.api.TaskState;
import org.panelweft.ui.Location;
import org.panelweft.ui.Typography;
import org.panelweft.ui.View;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Production windows, temporary projects, an in-memory OS vault and controlled HTTP boundaries. */
public final class Integration03Desktop extends DesktopWalkthrough {
    private Integration03Desktop(LifecycleProbe windows, Path out) { super(windows, out); }

    private static Stage dialog(Stage parent) throws Exception {
        until(() -> owned(parent) != null && owned(parent).getScene().lookup("#service-close") != null);
        return fx(() -> owned(parent));
    }

    private static void selectReal(Stage dialog) throws Exception {
        change(() -> ((ComboBox<?>) node(dialog, "#service-mode")).getSelectionModel().select(1));
        until(() -> !node(dialog, "#service-save").isDisabled());
    }

    private static void connect(Stage dialog, ControlledImages wire) throws Exception {
        until(() -> !node(dialog, "#service-probe").isDisabled());
        click(dialog, "#service-probe");
        until(() -> ((Label) node(dialog, "#service-capability")).getText().contains("模型查询成功")
                && !node(dialog, "#service-close").isDisabled());
        check(wire.posts.get() == 0, "Connection test submitted inference");
    }

    static void configure(DesktopWalkthrough ui, ControlledImages wire) throws Exception {
        ui.press("generation-settings");
        var dialog = dialog(ui.stage);
        ui.captureDialog(dialog, "mock");
        selectReal(dialog);
        input(dialog, "service-address", ControlledImages.ROOT + "/");
        click(dialog, "#service-save");
        until(() -> !node(dialog, "#service-key").isDisabled());
        input(dialog, "service-key", wire.sampleSecret());
        click(dialog, "#service-set");
        connect(dialog, wire);
        check(fx(() -> ((PasswordField) node(dialog, "#service-key")).getText().isEmpty()
                && ui.host.imageServices().selected().endpoint().mode() == Mode.REAL), "Key or mode");
        ui.captureDialog(dialog, "service");
        click(dialog, "#service-close");
        until(() -> owned(ui.stage) == null);
    }

    static void observeSubmission(DesktopWalkthrough ui, ControlledImages wire) throws Exception {
        until(() -> owned(ui.stage) != null);
        var dialog = fx(() -> owned(ui.stage));
        check(fx(() -> dialog.getScene().getRoot().lookupAll(".label").stream().anyMatch(n ->
                n instanceof Label l && l.getText().contains("本次操作将调用外部 AI 服务，可能消耗服务额度或产生费用。")
                        && l.getText().contains(ControlledImages.ROOT))), "Missing fee or receiver");
        check(wire.posts.get() == 0, "Preview bypassed confirmation");
        ui.captureDialog(dialog, "confirm");
        check(fx(() -> {
            var pane = (DialogPane) dialog.getScene().getRoot();
            var rendered = ((javafx.scene.text.Text) pane.getContent().lookup(".text")).getText();
            return rendered.contains("本次操作将调用外部 AI 服务，可能消耗服务额度或产生费用。")
                    && rendered.contains(ControlledImages.ROOT) && rendered.contains("不上传图片。")
                    && !rendered.contains("...");
        }), "Rendered confirmation was clipped");
        wire.inference = new CompletableFuture<>();
        wire.download = new CompletableFuture<>();
        try {
            ui.answer(ButtonType.YES);
            until(() -> wire.posts.get() == 1 && ui.find("generation-track") != null);
            ui.capture("inference");
            wire.inference.complete(null);
            until(() -> wire.gets.get() == 1 && ui.find("generation-status") instanceof Label l
                    && l.getText().contains("正在下载"));
            ui.capture("download");
            if (fx(() -> ui.tab().location().plan() != null)) {
                transfer(ui);
                change(() -> {
                    var preview = (Button) ui.find("generation-preview");
                    check(preview.isDisabled(), "A bound plan step can still be previewed");
                    preview.fire();
                    ((Button) ui.find("generation-send")).fire();
                    check(owned(ui.stage) == null, "Another confirmation for an occupied plan step");
                });
                check(ui.count("gen_task WHERE plan_id IS NOT NULL") == 1 && wire.posts.get() == 1,
                        "Transferred plan created another generation task");
                ui.capture("plan-background");
            }
        } finally {
            wire.inference.complete(null);
            wire.download.complete(null);
        }
    }

    private static void transfer(DesktopWalkthrough ui) throws Exception {
        until(() -> ui.find("generation-cancel") instanceof Button b && !b.isDisabled());
        change(() -> {
            var button = (Button) ui.find("generation-cancel");
            check(button != null && !button.isDisabled() && ui.find("generation-addition").isDisabled(),
                    "Expected an active foreground wait");
            button.fire();
            button.fire();
            check(!ui.find("generation-addition").isDisabled() && !ui.find("generation-preview").getParent().isDisabled(),
                    "Generation body or action bar remained locked after transfer");
            check("转入后台".equals(button.getText()) && ui.find("generation-status") instanceof Label l
                    && l.getText().contains("后台"), "Missing background action or notice");
        });
        until(() -> ui.find("generation-cancel") == null && !ui.find("generation-addition").isDisabled());
        check(fx(() -> ui.find("generation-final") == null && ui.find("generation-send").isDisabled()
                && ui.selectedTab().isClosable() && !ui.tab().dirty()), "Waiting or stale preview after transfer");
    }

    private ListView<?> bottomList() {
        var parent = node(stage, "#bottom-jobs").getParent();
        while (!(parent instanceof BottomPanel)) parent = parent.getParent();
        return (ListView<?>) ((BottomPanel) parent).getCenter();
    }

    private List<JobView> rows() {
        return bottomList().getItems().stream().map(JobView.class::cast).toList();
    }

    private void job(TaskId task, String text, TaskState expected) throws Exception {
        try {
            until(() -> rows().stream().anyMatch(row -> task.value().equals(row.job())
                    && BottomPanel.describe(row).contains(text)));
        } catch (AssertionError timeout) {
            var shown = fx(() -> rows().stream().filter(row -> task.value().equals(row.job()))
                    .map(row -> row.state() + " " + BottomPanel.describe(row)).toList());
            throw new AssertionError("Expected " + expected + " / " + text + ", workbench shows " + shown, timeout);
        }
        change(() -> {
            var jobs = rows().stream().filter(row -> task.value().equals(row.job())).toList();
            check(jobs.size() == 1, "Duplicate workbench rows");
            var row = jobs.getFirst();
            check(row.session().equals(project.context().session()) && !row.cancellable(), "Unexpected job ownership");
            if (expected == TaskState.SUCCEEDED) {
                check(row.state() == JobState.COMPLETED && !BottomPanel.describe(row).contains("失败")
                        && !BottomPanel.describe(row).contains("恢复下载"), "Obsolete failure after registration");
            } else if (expected == TaskState.UNCERTAIN) {
                check(!BottomPanel.describe(row).contains("失败") && row.state() != JobState.RUNNING,
                        "Ambiguous response treated as a rejection or still waiting");
            }
        });
        var status = ok(project.runtime().generation().orElseThrow().status(query(project), task));
        check(task.equals(status.task()) && status.attempt() == 1 && status.state() == expected
                && count("gen_task WHERE task_id=? AND state=?", task.value().toString(), expected.name()) == 1,
                "Workbench, generation port and task row disagree");
    }

    private boolean status(String text) {
        return find("generation-status") instanceof Label label && label.getText().contains(text);
    }

    private boolean review(String action) {
        return find("generation-review") instanceof Button b && b.getText().equals(action) && !b.isDisabled();
    }

    private void recover(ControlledImages wire) throws Exception {
        until(() -> find("task-resume-download") instanceof Button b && !b.isDisabled());
        var task = fx(() -> tab().location().task());
        click(stage, "#nav-jobs");
        until(() -> rows().size() == 1 && rows().getFirst().state() != JobState.RUNNING);
        var before = fx(() -> rows().getFirst());
        boolean waiting = fx(() -> status("恢复下载"));
        check(count("gen_task WHERE state='RUNNING' AND task_id=?", task.value().toString()) == 1
                && count("gen_attempt WHERE remote_outcome='SUCCEEDED' AND delivery_state='FAILED_RETRYABLE'") == 1,
                "The first download did not leave a recoverable success");
        check(fx(() -> find("task-review") == null) && count("gen_candidate WHERE state='AVAILABLE'") == 0,
                "Review before registration");
        capture("recovery");
        wire.failDownload = false;
        change(() -> {
            var resume = (Button) find("task-resume-download");
            resume.fire();
            resume.fire();
        });
        answer(ButtonType.YES);
        until(() -> find("task-review") != null && find("task-resume-download") == null);
        job(task, "候选已登记", TaskState.SUCCEEDED);
        check(waiting && task.value().equals(before.job()) && before.session().equals(project.context().session())
                && BottomPanel.describe(before).contains("恢复下载") && before.state() == JobState.QUEUED
                && fx(() -> status("候选已登记")), "Recovery status or task identity diverged");
        check(fx(() -> rows().size() == 1) && wire.posts.get() == 1 && wire.gets.get() == 2
                && count("gen_call") == 1 && count("gen_task") == 1 && count("gen_candidate") == 1
                && count("gen_candidate WHERE state='AVAILABLE' AND task_id=?", task.value().toString()) == 1,
                "Recovery changed the task identity, repeated the request or duplicated the candidate");
        capture("synchronized");
    }

    private void notice(TaskId task, String progress) throws Exception {
        click(stage, "#bottom-notices");
        var id = task.value().toString().substring(0, 8);
        until(() -> bottomList().getItems().stream()
                .anyMatch(n -> n instanceof String s && s.contains(id) && s.contains(progress)));
        click(stage, "#bottom-jobs");
    }

    private void send(ControlledImages wire) throws Exception {
        int before = wire.posts.get();
        press("generation-preview");
        until(() -> find("generation-final") != null && !find("generation-send").isDisabled());
        press("generation-send");
        until(() -> owned(stage) != null);
        check(wire.posts.get() == before, "Inferred before confirmation");
        answer(ButtonType.YES);
        until(() -> wire.posts.get() == before + 1);
    }

    private void refuseClose() throws Exception {
        check(!fx(() -> desktop.requestClose(project)).toCompletableFuture().get(10, TimeUnit.SECONDS)
                && fx(() -> stage.isShowing() && host.acceptingWork()), "Released an in-flight project");
    }

    private void closedForm(ControlledImages wire) throws Exception {
        var form = fx(this::selectedTab);
        var late = new CompletableFuture<String>();
        wire.failDownload = true;
        wire.inference = new CompletableFuture<>();
        wire.download = new CompletableFuture<>();
        try {
            send(wire);
            transfer(this);
            click(stage, "#nav-jobs");
            until(() -> rows().size() == 1);
            var task = fx(() -> new TaskId(rows().getFirst().job()));
            job(task, "等待模型响应", TaskState.RUNNING);
            capture("background");
            change(() -> {
                var status = (Label) find("generation-status");
                status.textProperty().addListener((p, old, value) -> {
                    if (!host.tabs().getTabs().contains(form)) late.complete(value);
                });
                Event.fireEvent(form, new Event(Tab.TAB_CLOSE_REQUEST_EVENT));
            });
            until(() -> !host.tabs().getTabs().contains(form));
            refuseClose();
            until(() -> {
                var view = button(node(stage, "#bottom-job-list"), "查看任务");
                if (view == null) return false;
                view.fire();
                return true;
            });
            until(() -> task.equals(tab().location().task()) && status("等待模型响应"));
            check(fx(() -> find("task-review") == null), "A response is still outstanding");
            wire.inference.complete(null);
            until(() -> wire.gets.get() == 1 && status("正在下载"));
            job(task, "正在下载", TaskState.RUNNING);
            refuseClose();
            capture("background-detail");
            wire.download.complete(null);
            until(() -> status("恢复下载"));
            notice(task, "恢复下载");
            recover(wire);
            press("task-review");
            until(() -> task.equals(tab().location().task()) && find("candidate-adopt") != null);
            check(!late.isDone(), "A disposed generation tab received progress");
        } finally {
            wire.inference.complete(null);
            wire.download.complete(null);
        }
    }

    private void newerDraft(ControlledImages wire) throws Exception {
        var form = fx(this::selectedTab);
        var note = "下一张使用红色信封。";
        TaskId prior;
        wire.inference = new CompletableFuture<>();
        try {
            send(wire);
            transfer(this);
            change(() -> ((TextArea) find("generation-addition")).setText(note));
            until(() -> rows().stream().anyMatch(j -> j.state() == JobState.RUNNING));
            prior = fx(() -> new TaskId(rows().stream().filter(j -> j.state() == JobState.RUNNING)
                    .findFirst().orElseThrow().job()));
            check(!wire.submitted.contains(note), "The old request contains a later edit");
        } finally {
            wire.inference.complete(null);
        }
        job(prior, "候选已登记", TaskState.SUCCEEDED);
        notice(prior, "候选");
        check(fx(() -> tab().dirty() && note.equals(((TextArea) find("generation-addition")).getText())
                && find("generation-send").isDisabled()), "The previous result reset the new draft");
        send(wire);
        until(() -> review("核对并采用"));
        check(wire.submitted.contains(note), "Sent the old prompt");
        press("generation-review");
        until(() -> find("candidate-adopt") != null);
        var recent = fx(() -> tab().location());
        check(!prior.equals(recent.task()), "Reused a task for new input");
        job(recent.task(), "候选已登记", TaskState.SUCCEEDED);
        // Reject the second candidate only after the third is already on screen.
        ok(fx(() -> host.open(new Location(View.TASK, recent.session(), null, null, null, null,
                null, null, prior, null, null, null))));
        press("task-review");
        until(() -> prior.equals(tab().location().task()) && find("candidate-adopt") != null);
        command("不采用");
        answer(ButtonType.YES);
        until(() -> find("candidate-adopt") == null && button(tab().content(), "重新核对") != null);
        job(prior, "已拒绝", TaskState.SUCCEEDED);
        job(recent.task(), "候选已登记", TaskState.SUCCEEDED);
        select(form);
        until(() -> review("核对并采用"));
        var next = "下一幅换成橙色的信封。";
        change(() -> ((TextArea) find("generation-addition")).setText(next));
        press("generation-review");
        until(() -> recent.equals(tab().location()) && find("candidate-adopt") != null);
        change(() -> ((TextField) find("candidate-name")).setText("潮水来信"));
        press("candidate-adopt");
        answer(ButtonType.YES);
        until(() -> find("candidate-open") instanceof Button b && !b.isDisabled());
        // The hidden tab must receive the review event even before reactivation.
        until(() -> form.getContent().lookup("#generation-review") instanceof Button b
                && b.getText().equals("查看采用记录"));
        select(form);
        until(() -> review("查看采用记录") && button(tab().content(), "查看正式画格") != null);
        job(recent.task(), "已采用", TaskState.SUCCEEDED);
        capture("adopted");
        check(fx(() -> !status("等待审核") && !find("generation-preview").isDisabled() && tab().dirty()
                && next.equals(((TextArea) find("generation-addition")).getText())),
                "An ordinary adoption locked the form or discarded a draft");
        send(wire);
        until(() -> review("核对并采用"));
        check(wire.submitted.contains(next), "Reused the last adopted request");
        press("generation-review");
        until(() -> find("candidate-adopt") != null && !recent.task().equals(tab().location().task()));
        command("不采用");
        until(() -> owned(stage) != null);
        // Activate before the asynchronous decision can commit. No second activation
        // is available to mask a dropped CANDIDATE_CHANGED event.
        change(() -> {
            ((Button) ((DialogPane) owned(stage).getScene().getRoot()).lookupButton(ButtonType.YES)).fire();
            host.tabs().getSelectionModel().select(form);
        });
        until(() -> review("查看拒绝记录"));
        check(fx(() -> !find("generation-preview").isDisabled() && button(tab().content(), "重新规划") == null
                && button(tab().content(), "查看正式画格") == null), "An ordinary rejection offered plan actions");
        capture("rejected");
        check(count("gen_candidate WHERE state='ADOPTED'") == 1 && count("gen_candidate WHERE state='REJECTED'") == 2
                && count("gen_candidate WHERE state='AVAILABLE'") == 1 && wire.posts.get() == 4 && wire.gets.get() == 5,
                "Unexpected billing, duplicate adoption or mismatched candidate state");
    }

    private void background(ControlledImages wire) throws Exception {
        sample(true);
        size(stage, 1200, 740);
        asset("回声");
        press("shot-generate");
        until(() -> find("generation-addition") != null);
        var entry = fx(() -> tab().location());
        configure(this, wire);
        closedForm(wire);
        ok(fx(() -> host.open(entry)));
        until(() -> find("generation-addition") != null);
        newerDraft(wire);
        wire.inference = CompletableFuture.failedFuture(new TimeoutException());
        send(wire);
        until(() -> status("结果未知") && find("generation-review") == null);
        command("查看原任务");
        until(() -> status("结果未知") && button(tab().content(), "核对原任务") != null);
        var task = fx(() -> tab().location().task());
        for (int i = 0; i < 2; ++i) {
            var previous = fx(() -> button(tab().content(), "核对原任务"));
            command("核对原任务");
            until(() -> status("结果未知") && button(tab().content(), "核对原任务") != null
                    && button(tab().content(), "核对原任务") != previous);
            job(task, "结果未知", TaskState.UNCERTAIN);
        }
        check(fx(() -> rows().size() == 5 && find("task-review") == null && find("task-resume-download") == null
                && !status("失败")) && count("gen_task") == 5 && wire.posts.get() == 5 && wire.gets.get() == 5,
                "Unknown reconciliation created another request, row or misleading recovery");
        capture("unknown");
        var closing = fx(() -> desktop.requestClose(project));
        answer(ButtonType.YES);
        check(closing.toCompletableFuture().get(10, TimeUnit.SECONDS), "Unable to leave after confirming remote risk");
        System.out.println("PASS transfer, closed form, live jobs, recovery, newer input, reviews and unknown result");
    }

    private void registration(ControlledImages wire) throws Exception {
        sample(true);
        size(stage, 1200, 740);
        asset("回声");
        press("shot-generate");
        until(() -> find("generation-addition") != null);
        configure(this, wire);
        var form = fx(this::selectedTab);
        // Fail only the first RETAIN admission in this disposable sample. All recovery
        // and review actions go through the production window, with the same operation.
        var file = project.context().project().directory().resolve("panelweft.sqlite");
        try (var db = java.sql.DriverManager.getConnection("jdbc:sqlite:" + file.toUri());
             var fault = db.createStatement()) {
            fault.execute("""
                    CREATE TRIGGER stop_registration BEFORE INSERT ON operation
                    WHEN NEW.action='RETAIN' BEGIN SELECT RAISE(ABORT,'before acceptance'); END""");
            send(wire);
            until(() -> status("登记待核对") && find("generation-review") == null);
            fault.execute("DROP TRIGGER stop_registration");
        }
        command("查看原任务");
        until(() -> tab().location().task() != null && find("task-trace") != null && status("登记待核对")
                && find("task-review") == null && find("task-resume-download") == null);
        var task = fx(() -> tab().location().task());
        click(stage, "#nav-jobs");
        job(task, "登记待核对", TaskState.RUNNING);
        check(count("gen_candidate WHERE state='RETAIN_PENDING' AND retain_operation_id IS NOT NULL") == 1,
                "Expected a parked, prepared original");
        capture("registration");
        click(stage, ".pending-check");
        until(() -> status("候选已登记") && find("task-review") != null && host.acceptingWork()
                && form.getContent().lookup("#generation-review") instanceof Button b && b.getText().equals("核对并采用"));
        job(task, "候选已登记", TaskState.SUCCEEDED);
        check(fx(() -> rows().size() == 1) && wire.posts.get() == 1 && wire.gets.get() == 1
                && count("gen_task") == 1 && count("gen_candidate WHERE state='AVAILABLE'") == 1
                && count("operation WHERE action='RETAIN' AND status='OK'") == 1,
                "Writer recovery repeated inference, GET or registration");
        press("task-review");
        until(() -> find("candidate-adopt") != null);
        picture();
        check(close(desktop, project), "Close after original registration");
        System.out.println("PASS pending RETAIN, manual writer recovery, one job, 1 POST / 1 GET");
    }

    private void run(ControlledImages wire) throws Exception {
        var welcome = windows.launcher();
        click(welcome, "#welcome-settings");
        until(() -> owned(welcome) != null);
        var preferences = fx(() -> owned(welcome));
        click(preferences, "#settings-ai");
        var initial = dialog(preferences);
        selectReal(initial);
        input(initial, "service-address", "http://localhost/");
        click(initial, "#service-save");
        check(fx(() -> node(initial, "#service-key").isDisabled()), "Invalid host accepted");
        input(initial, "service-address", "https://dashscope.aliyuncs.com");
        click(initial, "#service-close");
        change(preferences::close);
        sample(true);
        asset("回声");
        press("shot-generate");
        until(() -> find("generation-addition") != null);
        change(() -> ((TextArea) find("generation-addition")).setText("潮水退去，信封边缘沾着细沙。"));
        size(stage, 880, 640);
        click(stage, "#nav-theme");
        configure(this, wire);
        press("generation-preview");
        until(() -> find("generation-final") instanceof TextArea text && text.getText().contains("信封边缘"));
        capture("dark-preview");
        press("generation-settings");
        var config = dialog(stage);
        until(() -> !node(config, "#service-model").isDisabled());
        change(() -> {
            var menu = (ComboBox<?>) node(config, "#service-model");
            menu.getSelectionModel().select(menu.getItems().indexOf("qwen-image-3.0-pro"));
        });
        click(config, "#service-save");
        connect(config, wire);
        click(config, "#service-close");
        until(() -> find("generation-final") == null && find("generation-send").isDisabled());
        click(stage, "#nav-theme");
        size(stage, 1024, 768);
        press("generation-preview");
        until(() -> find("generation-final") instanceof TextArea text && text.getText().contains("信封边缘"));
        capture("preview-1024");
        large("preview-1440", 1440, 900);
        large("preview-1920", 1920, 1080);
        wire.failDownload = true;
        var form = fx(this::selectedTab);
        press("generation-send");
        observeSubmission(this, wire);
        command("查看原任务");
        until(() -> find("task-resume-download") != null);
        check(wire.submitted.contains("qwen-image-3.0-pro") && wire.submitted.contains("信封边缘")
                && fx(() -> find("task-review") == null), "Wrong request or early candidate");
        recover(wire);
        var taskTab = fx(this::selectedTab);
        select(form);
        until(() -> review("核对并采用"));
        change(() -> ((TextArea) find("generation-addition")).appendText(" 继续编辑下一份草稿。"));
        select(taskTab);
        press("task-review");
        until(() -> find("candidate-adopt") != null);
        picture();
        capture("recovered");
        check(wire.posts.get() == 1 && wire.gets.get() == 2, "Download repeated inference");
        ok(fx(() -> host.open(StartViews.SETTINGS)));
        press("settings-ai");
        var saved = dialog(stage);
        until(() -> !node(saved, "#service-remove").isDisabled());
        Platform.runLater(() -> ((Button) node(saved, "#service-remove")).fire());
        until(() -> owned(saved) != null);
        change(() -> ((Button) ((DialogPane) owned(saved).getScene().getRoot()).lookupButton(ButtonType.YES)).fire());
        until(() -> ((Label) node(saved, "#service-status")).getText().contains("已删除凭据"));
        check(fx(() -> node(saved, "#service-probe").isDisabled()), "Probe after removal");
        change(() -> ((ComboBox<?>) node(saved, "#service-mode")).getSelectionModel().selectFirst());
        click(saved, "#service-save");
        check(fx(() -> host.imageServices().selected().endpoint().mode() == Mode.MOCK), "Return offline");
        click(saved, "#service-close");
        check(wire.posts.get() == 1 && wire.gets.get() == 2, "Service settings repeated a call");
        // A new, unsubmitted edit must still require confirmation before leaving.
        var closing = fx(() -> desktop.requestClose(project));
        answer(ButtonType.YES);
        check(closing.toCompletableFuture().get(10, TimeUnit.SECONDS), "Discard the local draft and close the project");
        System.out.println("PASS controlled service, change model, preview, recovery without resubmission");
    }

    public static void main(String[] args) throws Exception {
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        var out = Path.of(args[0]);
        var windows = new LifecycleProbe(out);
        var wire = new ControlledImages();
        windows.start(wire.services());
        var test = new Integration03Desktop(windows, out);
        try {
            if (args.length > 1 && args[1].equals("--background")) test.background(wire);
            else if (args.length > 1 && args[1].equals("--registration")) test.registration(wire);
            else test.run(wire);
        } catch (Throwable failure) {
            failure.printStackTrace();
            if (test.stage != null && fx(test.stage::isShowing)) test.capture("failure");
            throw failure;
        } finally {
            try { windows.stop(); }
            finally { Platform.exit(); }
        }
    }
}

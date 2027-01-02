package org.panelweft.app;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.stage.Stage;
import org.panelweft.api.Mode;
import org.panelweft.ui.Typography;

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
        } finally {
            wire.inference.complete(null);
            wire.download.complete(null);
        }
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
        press("generation-send");
        observeSubmission(this, wire);
        command("查看原任务");
        until(() -> find("task-resume-download") != null);
        check(wire.submitted.contains("qwen-image-3.0-pro") && wire.submitted.contains("信封边缘")
                && fx(() -> find("task-review") == null), "Wrong request or early candidate");
        capture("recovery");
        wire.failDownload = false;
        press("task-resume-download");
        answer(ButtonType.YES);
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
        // The generation tab keeps the editable draft after a failed first download.
        var closing = fx(() -> desktop.requestClose(project));
        answer(ButtonType.YES);
        check(closing.toCompletableFuture().get(10, java.util.concurrent.TimeUnit.SECONDS), "Discard the local draft and close the project");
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
            test.run(wire);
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

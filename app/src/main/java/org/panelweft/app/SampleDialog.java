package org.panelweft.app;

import java.io.IOException;
import java.nio.file.*;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import javafx.stage.Modality;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.panelweft.api.*;
import org.panelweft.ui.Icon;
import org.panelweft.ui.ReceiptDelivery;
import org.panelweft.ui.Ui;

/** Confirm a private copy, resolve its original creation and seed only on its first open. */
final class SampleDialog {
    private static final PseudoClass INVALID = PseudoClass.getPseudoClass("invalid");
    private final Stage window = new Stage();
    private final Desktop desktop;
    private final ProjectRuntime catalog;
    private final TextField parent = new TextField();
    private final CheckBox beforeChange = new CheckBox("从林遥换装前开始，练习增量更新");
    private final Button browse = Ui.button("浏览…", Icon.FOLDER, this::browse);
    private final Label directory = Ui.label("", "muted");
    private final Label status = Ui.label("", "create-message");
    private final Button submit = Ui.button("创建并打开", Icon.PLUS, this::proceed);
    private final Button cancel = new Button("取消");
    private final PauseTransition debounce = new PauseTransition(Duration.millis(130));
    private long generation;
    private boolean busy;
    private Path target;
    private CreateProject request;
    private CreateDialog.Attempt attempt;
    private Result<?> displayed;
    private boolean created;
    private boolean inspectOnly;

    SampleDialog(Stage owner, Desktop desktop, ProjectRuntime catalog) {
        this.desktop = desktop;
        this.catalog = catalog;
        window.initOwner(owner);
        window.initModality(Modality.WINDOW_MODAL);
        window.setTitle("体验示例项目");
        window.setOnCloseRequest(e -> { if (busy) e.consume(); });

        var title = Ui.label("《" + SampleProject.NAME + "》", "headline");
        title.setGraphic(Icon.BOOK.node(20));
        var summary = new Label("一个包含角色、场景、分镜、画格与漫画页面的示例项目。");
        var details = Ui.label("你可以自由修改示例内容，所有修改都会保存在独立副本中。", "muted");
        summary.setWrapText(true);
        details.setWrapText(true);
        parent.setId("sample-parent");
        parent.setPromptText("输入或选择保存示例副本的文件夹");
        parent.setMinWidth(0);
        HBox.setHgrow(parent, Priority.ALWAYS);
        var caption = Ui.label("保存位置", "create-caption");
        caption.setLabelFor(parent);
        parent.setAccessibleText("示例副本保存位置");
        browse.setId("sample-browse");
        browse.setMinWidth(Region.USE_PREF_SIZE);
        directory.setId("sample-directory");
        directory.setMinWidth(0);
        directory.setMaxWidth(Double.MAX_VALUE);
        directory.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        var tooltip = new Tooltip();
        tooltip.textProperty().bind(directory.textProperty());
        directory.setTooltip(tooltip);
        status.setId("sample-status");
        status.setWrapText(true);
        status.setMinWidth(0);
        status.setMaxWidth(Double.MAX_VALUE);
        beforeChange.setId("sample-before-change");
        beforeChange.setWrapText(true);
        var form = new VBox(14, new VBox(5, title, summary, details), beforeChange,
                new VBox(5, caption, Ui.row(8, parent, browse)),
                new VBox(4, Ui.label("最终项目目录", "create-caption"), directory), status);
        form.getStyleClass().add("create-form");
        var scroll = new ScrollPane(form);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

        submit.setId("sample-submit");
        submit.getStyleClass().add("primary");
        submit.setDefaultButton(true);
        submit.setDisable(true);
        cancel.setId("sample-cancel");
        cancel.setCancelButton(true);
        cancel.setOnAction(e -> close());
        var footer = Ui.row(10, cancel, submit);
        footer.setAlignment(Pos.CENTER_RIGHT);
        footer.getStyleClass().add("create-footer");
        var root = new BorderPane(scroll, null, null, footer, null);
        root.getStyleClass().add("create-dialog");
        root.getStylesheets().add(SampleDialog.class.getResource("projects.css").toExternalForm());
        window.setScene(new Scene(root));

        debounce.setOnFinished(e -> preview());
        parent.textProperty().addListener((p, old, next) -> {
            generation++;
            target = null;
            directory.setText("");
            submit.setDisable(true);
            message("", false);
            debounce.playFromStart();
        });
    }

    void show() {
        var owner = window.getOwner();
        var screens = Screen.getScreensForRectangle(owner.getX(), owner.getY(), owner.getWidth(), owner.getHeight());
        var bounds = (screens.isEmpty() ? Screen.getPrimary() : screens.getFirst()).getVisualBounds();
        window.setWidth(Math.min(540, bounds.getWidth()));
        window.setHeight(Math.min(406, bounds.getHeight()));
        window.setMinWidth(Math.min(380, bounds.getWidth()));
        window.setMinHeight(Math.min(290, bounds.getHeight()));
        window.setX(Math.clamp(owner.getX() + (owner.getWidth() - window.getWidth()) / 2,
                bounds.getMinX(), bounds.getMaxX() - window.getWidth()));
        window.setY(Math.clamp(owner.getY() + (owner.getHeight() - window.getHeight()) / 2,
                bounds.getMinY(), bounds.getMaxY() - window.getHeight()));
        window.show();
        var home = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();
        CompletableFuture.supplyAsync(() -> SamplePaths.defaultParent(home)).whenCompleteAsync((path, error) -> {
            if (generation != 0 || !window.isShowing()) return;
            parent.setText((error == null ? path : home).toString());
            parent.end();
            preview();
        }, Platform::runLater);
    }

    void onHidden(Runnable action) {
        window.setOnHidden(e -> {
            generation++;
            debounce.stop();
            action.run();
        });
    }

    void focus() { window.toFront(); window.requestFocus(); }
    boolean busy() { return busy; }
    void close() { if (!busy) window.hide(); }

    private void browse() {
        var picker = new DirectoryChooser();
        picker.setTitle("选择示例副本的保存位置");
        var folder = picker.showDialog(window);
        if (folder != null) {
            parent.setText(folder.getAbsolutePath());
            parent.end();
            preview();
        }
    }

    private void message(String text, boolean error) {
        status.setText(text);
        status.getStyleClass().remove("error");
        if (error) status.getStyleClass().add("error");
        status.setGraphic(error ? Icon.WARNING.node() : null);
        parent.pseudoClassStateChanged(INVALID, error && request == null);
    }

    private void busy(boolean value) {
        busy = value;
        parent.setDisable(value || request != null);
        browse.setDisable(value || request != null);
        beforeChange.setDisable(value || request != null);
        submit.setDisable(value);
        cancel.setDisable(value);
    }

    private void preview() {
        debounce.stop();
        long ticket = ++generation;
        Path base;
        try {
            base = Path.of(parent.getText().strip());
            if (!base.isAbsolute()) throw new IllegalArgumentException();
        } catch (IllegalArgumentException invalid) {
            message("请输入完整路径，或通过「浏览」选择保存位置。", true);
            return;
        }
        submit.setDisable(true);
        directory.setText("正在检查保存位置…");
        CompletableFuture.supplyAsync(() -> {
            try { return SamplePaths.next(base); }
            catch (IOException failure) { throw new CompletionException(failure); }
        }).whenCompleteAsync((path, error) -> {
            if (ticket != generation || !window.isShowing()) return;
            target = path;
            directory.setText(path == null ? "" : path.toString());
            if (error != null) message(error.getCause() instanceof NotDirectoryException
                    ? "保存位置是文件，请选择文件夹。"
                    : "无法读取保存位置，请检查路径和权限后重试。", true);
            submit.setText(error == null ? "创建并打开" : "重新检查");
            submit.setDisable(false);
        }, Platform::runLater);
    }

    private void proceed() {
        if (busy) return;
        if (created) { open(); return; }
        if (displayed != null) { acknowledge(); return; }
        if (attempt != null) { resolve(false); return; }
        if (target == null) {
            message("", false);
            preview();
            return;
        }
        busy(true);
        message("正在准备保存位置…", false);
        var confirmed = target;
        CompletableFuture.supplyAsync(() -> {
            try { return SamplePaths.reserve(confirmed); }
            catch (IOException failure) { throw new CompletionException(failure); }
        }).whenCompleteAsync((path, error) -> {
            if (error != null) {
                busy(false);
                if (error.getCause() instanceof FileAlreadyExistsException) {
                    message("原目录已被占用，请确认新的保存路径。", true);
                    preview();
                } else {
                    message("无法新建文件夹，请检查写入权限和磁盘空间，或更换位置后重试。", true);
                }
                return;
            }
            request = SampleProject.request(path);
            attempt = new CreateDialog.Attempt(catalog.projects(), request);
            resolve(true);
        }, Platform::runLater);
    }

    private void resolve(boolean initial) {
        busy(true);
        message(initial ? "正在创建项目…" : "正在检查创建结果…", false);
        attempt.resolve().whenCompleteAsync((result, error) -> {
            if (error != null || result == null || result.status() == Status.UNKNOWN
                    || result.value() instanceof Receipt receipt && !key().equals(receipt.key())) {
                retry("检查创建结果", "创建结果尚未确定，请检查后继续。");
                return;
            }
            displayed = result;
            message(result.status() == Status.OK ? "副本已创建，正在确认结果…"
                    : "创建失败。" + Feedback.describe(result.problem().code()), result.status() != Status.OK);
            acknowledge();
        }, Platform::runLater);
    }

    private OpKey key() {
        return new OpKey(request.id(), Action.CREATE_PROJECT, request.operation());
    }

    private void acknowledge() {
        busy(true);
        ReceiptDelivery.confirmDisplayed(catalog.projects(), catalog.commands(), Optional.empty(), key(), displayed)
                .whenCompleteAsync((ok, error) -> {
                    if (error != null || !Boolean.TRUE.equals(ok)) {
                        retry("重试确认", displayed.status() == Status.OK
                                ? "副本已创建，请重试确认结果。" : "创建失败，请重试确认结果。");
                    } else if (displayed.status() == Status.OK) {
                        created = true;
                        open();
                    } else {
                        message("创建失败。" + Feedback.describe(displayed.problem().code()), true);
                        request = null;
                        attempt = null;
                        displayed = null;
                        cancel.setText("取消");
                        submit.setGraphic(Icon.PLUS.node());
                        busy(false);
                        preview();
                    }
                }, Platform::runLater);
    }

    private void retry(String title, String problem) {
        message(problem, true);
        submit.setText(title);
        submit.setGraphic(Icon.REFRESH.node());
        cancel.setText("稍后核对");
        busy(false);
    }

    private void open() {
        busy(true);
        message(inspectOnly ? "正在打开已有副本…" : "正在准备示例内容…", false);
        var call = inspectOnly ? desktop.open(request.id(), request.directory())
                : desktop.openSample(request.id(), request.directory(), beforeChange.isSelected());
        call.whenCompleteAsync((result, error) -> {
            busy(false);
            if (error == null && result.status() == Status.OK) {
                close();
                return;
            }
            // An interrupted sample import may contain committed writes. Never seed it again.
            if (error != null || result.problem().code() == Code.PENDING || result.problem().code() == Code.INTERNAL) {
                inspectOnly = true;
            }
            message(inspectOnly ? "副本已创建，示例内容可能不完整。请打开副本检查。"
                    : "副本已创建，未能打开。" + Feedback.describe(result.problem().code()), true);
            submit.setText(inspectOnly ? "打开已有副本" : "重新打开");
            submit.setGraphic(Icon.FOLDER.node());
            cancel.setText("关闭");
        }, Platform::runLater);
    }
}

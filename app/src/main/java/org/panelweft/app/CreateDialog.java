package org.panelweft.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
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
import org.panelweft.api.*;
import org.panelweft.ui.Icon;
import org.panelweft.ui.ReceiptDelivery;
import org.panelweft.ui.Ui;

/** A create confirmation and its subsequent open are two distinct operations. */
final class CreateDialog {
    private static final PseudoClass INVALID = PseudoClass.getPseudoClass("invalid");
    private final Desktop desktop;
    private final ProjectRuntime runtime;
    private final Stage window = new Stage();
    private final TextField name = new TextField();
    private final TextField parent = new TextField();
    private final TextField directory = new TextField();
    private final TextArea description = new TextArea();
    private final Label parentCaption = Ui.label("项目位置（父目录）", "create-caption");
    private final Label destinationCaption = Ui.label("最终项目目录", "create-caption");
    private final Label required = Ui.label("必填", "error");
    private final Label status = Ui.label("", "create-message");
    private final Button submit = Ui.button("创建并打开", Icon.PLUS, this::proceed);
    private final Button cancel = new Button("取消");
    private final VBox form;
    private boolean syncing;
    private boolean custom;
    private boolean busy;
    private Attempt attempt;
    private Result<?> displayed;
    private boolean created;

    CreateDialog(Stage owner, Desktop desktop, ProjectRuntime runtime) {
        this.desktop = desktop;
        this.runtime = runtime;
        window.initOwner(owner);
        window.initModality(Modality.WINDOW_MODAL);
        window.setTitle("新建项目 · PanelWeft");
        window.setOnCloseRequest(e -> { if (busy) e.consume(); });

        name.setId("project-name");
        name.setPromptText("输入项目名称");
        parent.setId("project-parent");
        parent.setText(Path.of(System.getProperty("user.home"), "PanelWeft").toString());
        parent.setPromptText("输入或选择父目录");
        var browse = Ui.button("浏览…", Icon.FOLDER, this::browse);
        directory.setId("project-directory");
        directory.setPromptText("根据项目名称生成，也可以直接修改");
        var reset = Ui.icon(Icon.REFRESH, "按项目名称重新生成目录", this::suggest);
        for (var field : new TextField[]{parent, directory}) {
            field.setMinWidth(0);
            HBox.setHgrow(field, Priority.ALWAYS);
        }
        description.setId("project-description");
        description.setPromptText("记录故事梗概或创作构想");
        description.setWrapText(true);
        description.setPrefRowCount(3);
        name.textProperty().addListener((p, old, next) -> {
            if (custom) clearError();
            else suggest();
        });
        parent.textProperty().addListener((p, old, next) -> suggest());
        directory.textProperty().addListener((p, old, next) -> {
            if (syncing) return;
            clearError();
            custom = true;
            destinationCaption.setText("最终项目目录（自定义）");
            parentCaption.setText("项目位置（父目录）");
            // An explicitly edited destination is authoritative. Reflect its parent without appending again.
            try {
                var path = Path.of(next.strip()).normalize();
                if (path.isAbsolute() && path.getParent() != null) {
                    syncing = true;
                    parent.setText(path.getParent().toString());
                }
            } catch (InvalidPathException invalid) {
                // Validate after the user finishes typing.
            } finally {
                syncing = false;
            }
        });

        var nameCaption = Ui.label("项目名称", "create-caption");
        nameCaption.setLabelFor(name);
        name.setAccessibleText("项目名称");
        required.setVisible(false);
        form = new VBox(12, new VBox(5, Ui.row(8, nameCaption, required), name),
                group(parentCaption, parent, browse), group(destinationCaption, directory, reset),
                group(Ui.label("项目简介（选填）", "create-caption"), description));
        form.getStyleClass().add("create-form");
        var scroll = new ScrollPane(form);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

        status.setId("create-status");
        status.setMinWidth(0);
        status.setWrapText(true);
        status.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(status, Priority.ALWAYS);
        submit.setId("create-submit");
        submit.getStyleClass().add("primary");
        submit.setDefaultButton(true);
        submit.setMinWidth(Region.USE_PREF_SIZE);
        cancel.setId("create-cancel");
        cancel.setCancelButton(true);
        cancel.setOnAction(e -> close());
        cancel.setMinWidth(Region.USE_PREF_SIZE);
        var footer = Ui.row(10, status, cancel, submit);
        footer.setAlignment(Pos.CENTER_RIGHT);
        footer.getStyleClass().add("create-footer");
        var root = new BorderPane(scroll, null, null, footer, null);
        root.getStyleClass().add("create-dialog");
        root.getStylesheets().add(CreateDialog.class.getResource("projects.css").toExternalForm());
        window.setScene(new Scene(root));
    }

    private static VBox group(Label label, TextInputControl input, Button... buttons) {
        label.setLabelFor(input);
        input.accessibleTextProperty().bind(label.textProperty());
        if (buttons.length == 0) return new VBox(5, label, input);
        var row = Ui.row(8, input);
        row.getChildren().addAll(buttons);
        return new VBox(5, label, row);
    }

    void show() {
        var owner = window.getOwner();
        var screens = Screen.getScreensForRectangle(owner.getX(), owner.getY(), owner.getWidth(), owner.getHeight());
        var bounds = (screens.isEmpty() ? Screen.getPrimary() : screens.getFirst()).getVisualBounds();
        window.setWidth(Math.min(570, bounds.getWidth()));
        window.setHeight(Math.min(452, bounds.getHeight()));
        window.setMinWidth(Math.min(400, bounds.getWidth()));
        window.setMinHeight(Math.min(320, bounds.getHeight()));
        window.setX(Math.clamp(owner.getX() + (owner.getWidth() - window.getWidth()) / 2,
                bounds.getMinX(), bounds.getMaxX() - window.getWidth()));
        window.setY(Math.clamp(owner.getY() + (owner.getHeight() - window.getHeight()) / 2,
                bounds.getMinY(), bounds.getMaxY() - window.getHeight()));
        window.show();
        name.requestFocus();
    }

    void onHidden(Runnable action) { window.setOnHidden(e -> action.run()); }
    void focus() { window.toFront(); window.requestFocus(); }
    boolean busy() { return busy; }
    void close() { if (!busy) window.hide(); }

    private void browse() {
        var picker = new DirectoryChooser();
        picker.setTitle("选择项目所在的父目录");
        var folder = picker.showDialog(window);
        if (folder != null) {
            parent.setText(folder.getAbsolutePath());
            suggest();
        }
    }

    static String suggested(String base, String title) {
        String child = title.strip();
        if (base.isBlank() || child.isEmpty() || child.equals(".") || child.equals("..")
                || child.contains("/") || child.contains("\\")) return "";
        try {
            var folder = Path.of(base.strip()).normalize();
            var leaf = Path.of(child);
            if (!folder.isAbsolute() || leaf.getRoot() != null || leaf.getNameCount() != 1) return "";
            return leaf.equals(folder.getFileName()) ? folder.toString() : folder.resolve(leaf).toString();
        } catch (InvalidPathException invalid) {
            return "";
        }
    }

    private void suggest() {
        if (syncing) return;
        clearError();
        custom = false;
        destinationCaption.setText("最终项目目录");
        syncing = true;
        try {
            String target = suggested(parent.getText(), name.getText());
            boolean same = !target.isBlank() && target.equals(Path.of(parent.getText().strip()).normalize().toString());
            parentCaption.setText(same ? "项目位置（直接使用所选同名目录）" : "项目位置（父目录）");
            directory.setText(target);
            directory.end();
        } finally {
            syncing = false;
        }
    }

    private void clearError() {
        if (attempt != null) return;
        required.setVisible(false);
        name.pseudoClassStateChanged(INVALID, false);
        parent.pseudoClassStateChanged(INVALID, false);
        directory.pseudoClassStateChanged(INVALID, false);
        message("", false);
    }

    private void invalid(TextField field, String hint) {
        field.pseudoClassStateChanged(INVALID, true);
        field.requestFocus();
        message(hint, true);
    }

    private void message(String text, boolean error) {
        status.setText(text);
        status.getStyleClass().remove("error");
        if (error) status.getStyleClass().add("error");
        status.setGraphic(error ? Icon.WARNING.node() : null);
    }

    private void busy(boolean value) {
        busy = value;
        form.setDisable(value || attempt != null);
        submit.setDisable(value);
        cancel.setDisable(value);
    }

    private void proceed() {
        if (busy) return;
        if (created) open();
        else if (displayed != null) acknowledge();
        else if (attempt != null) resolve();
        else prepare();
    }

    private void prepare() {
        clearError();
        if (name.getText().isBlank()) {
            required.setVisible(true);
            invalid(name, "请输入项目名称。");
            return;
        }
        if (parent.getText().isBlank()) {
            invalid(parent, "请输入或选择父目录。");
            return;
        }
        Path target;
        try {
            target = Path.of(directory.getText().strip()).normalize();
            if (!target.isAbsolute() || target.getParent() == null) {
                invalid(directory, "请为项目指定完整的目录路径。");
                return;
            }
        } catch (InvalidPathException invalid) {
            invalid(directory, "项目目录无效，请检查路径。");
            return;
        }
        directory.setText(target.toString());
        var request = new CreateProject(new ProjectId(UUID.randomUUID()), new OperationId(UUID.randomUUID()),
                target, name.getText().strip(), description.getText().isBlank() ? null : description.getText());
        busy(true);
        message("正在检查项目目录…", false);
        CompletableFuture.supplyAsync(() -> checkDirectory(target)).whenCompleteAsync((problem, error) -> {
            if (problem != null || error != null) {
                busy(false);
                invalid(directory, error == null ? problem : "请检查项目目录及读写权限。");
                return;
            }
            attempt = new Attempt(runtime.projects(), request);
            resolve();
        }, Platform::runLater);
    }

    /** Preflight only. The project service owns the final directory, exclusive lock and emptiness check. */
    static String checkDirectory(Path target) {
        try {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) return "请选择普通文件夹或新的目录。";
                if (!Files.isWritable(target)) return "项目目录不可写，请选择其他位置。";
                try (var entries = Files.list(target)) {
                    if (entries.findAny().isPresent()) return "项目目录非空，请换用空目录或新目录。";
                }
            } else {
                var base = Files.createDirectories(target.getParent());
                if (!Files.isWritable(base)) return "父目录不可写，请选择其他位置。";
            }
            return null;
        } catch (IOException | SecurityException unavailable) {
            return "无法访问项目位置，请检查路径及权限。";
        }
    }

    /** One immutable request per confirmation. Once sent, even lost replies can only trigger lookup. */
    static final class Attempt {
        private final ProjectService projects;
        private final CreateProject request;
        private final OpKey key;
        private boolean submitted;

        Attempt(ProjectService projects, CreateProject request) {
            this.projects = projects;
            this.request = request;
            key = new OpKey(request.id(), Action.CREATE_PROJECT, request.operation());
        }

        CompletionStage<Result<?>> resolve() {
            if (submitted) return projects.creation(key).thenApply(read ->
                    read.status() == Status.OK && key.equals(read.value().key()) ? read.value().outcome() : null);
            submitted = true;
            return projects.create(request).thenApply(result -> result.status() != Status.OK
                    || request.id().equals(result.value().id()) && request.directory().equals(result.value().directory())
                    ? result : null);
        }
    }

    private void resolve() {
        busy(true);
        message(attempt.submitted ? "正在核对原创建结果…" : "正在创建项目…", false);
        attempt.resolve().whenCompleteAsync((result, error) -> {
            if (error != null || result == null || result.status() == Status.UNKNOWN) {
                submit.setText("核对创建结果");
                submit.setGraphic(Icon.REFRESH.node());
                cancel.setText("稍后核对");
                message("创建结果尚未确定，请核对后继续。", true);
                busy(false);
                return;
            }
            displayed = result;
            message(result.status() == Status.OK ? "项目已创建，正在确认结果…"
                    : "创建失败。" + Feedback.describe(result.problem().code()), result.status() != Status.OK);
            acknowledge();
        }, Platform::runLater);
    }

    private void acknowledge() {
        busy(true);
        ReceiptDelivery.confirmDisplayed(runtime.projects(), runtime.commands(), Optional.empty(), attempt.key, displayed)
                .whenCompleteAsync((ok, error) -> {
                    if (error != null || !Boolean.TRUE.equals(ok)) {
                        message(displayed.status() == Status.OK ? "项目已创建，请重试确认结果。"
                                : "创建失败，请重试确认结果。", true);
                        submit.setText("重试确认");
                        submit.setGraphic(Icon.REFRESH.node());
                        cancel.setText("稍后核对");
                        busy(false);
                    } else if (displayed.status() == Status.OK) {
                        created = true;
                        open();
                    } else {
                        message("创建失败。" + Feedback.describe(displayed.problem().code()), true);
                        attempt = null;
                        displayed = null;
                        submit.setText("创建并打开");
                        submit.setGraphic(Icon.PLUS.node());
                        cancel.setText("取消");
                        busy(false);
                    }
                }, Platform::runLater);
    }

    private void open() {
        busy(true);
        message("项目已创建，正在打开…", false);
        desktop.open(attempt.request.id(), attempt.request.directory()).whenCompleteAsync((result, error) -> {
            busy(false);
            if (error == null && result.status() == Status.OK) {
                close();
                return;
            }
            message("已创建，但未能打开。" + (error == null
                    ? Feedback.describe(result.problem().code()) : "请稍后重试。"), true);
            submit.setText("重新打开");
            submit.setGraphic(Icon.FOLDER.node());
            cancel.setText("关闭");
        }, Platform::runLater);
    }
}

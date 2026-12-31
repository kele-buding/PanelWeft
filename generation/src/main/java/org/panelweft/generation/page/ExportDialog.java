package org.panelweft.generation.page;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;

import org.panelweft.api.Code;
import org.panelweft.api.PageRange;
import org.panelweft.api.Problem;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.ui.Ui;

/** Project-wide PNG export, using only the saved page order and exact versions from Core. */
final class ExportDialog {
    private final Dialog<Void> dialog = new Dialog<>();
    private final Session session;
    private final ExportPreflightService preflight;
    private final ExportService exporter;
    private final PageRenderProfile profile;
    private final CheckBox all = new CheckBox("全部页面");
    private final TextField first = pageField("起始页");
    private final TextField last = pageField("结束页");
    private final CheckBox sample = new CheckBox("我确认本次导出的是样稿");
    private final Label status = Ui.label("", "section");
    private final VBox details = new VBox(8);
    private final ScrollPane scroll = new ScrollPane(details);
    private final Button next;
    private final Button close;
    private final Set<UUID> overwrite = new HashSet<>();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private ExportFingerprint preview;
    private ExportPlan pending;
    private boolean busy;
    private boolean finished;

    static void show(Node owner, Session session, ExportPreflightService preflight,
                     ExportService exporter, PageRenderProfile profile) {
        new ExportDialog(owner, session, preflight, exporter, profile).dialog.showAndWait();
    }

    private ExportDialog(Node owner, Session session, ExportPreflightService preflight,
                         ExportService exporter, PageRenderProfile profile) {
        this.session = session;
        this.preflight = preflight;
        this.exporter = exporter;
        this.profile = profile;
        dialog.initOwner(owner.getScene().getWindow());
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("导出 PNG");
        dialog.setResizable(true);
        dialog.setResultConverter(button -> null);
        var pane = dialog.getDialogPane();
        var proceed = new ButtonType("预检", ButtonBar.ButtonData.OTHER);
        pane.getButtonTypes().addAll(proceed, ButtonType.CANCEL);
        next = (Button) pane.lookupButton(proceed);
        next.setId("export-next");
        ButtonBar.setButtonUniformSize(next, false);
        next.setPrefWidth(112);
        next.getStyleClass().add("primary");
        next.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            if (pending != null) publish();
            else if (preview != null) confirm();
            else preview();
        });
        close = (Button) pane.lookupButton(ButtonType.CANCEL);
        close.setId("export-close");
        ButtonBar.setButtonUniformSize(close, false);
        close.setPrefWidth(96);
        close.addEventFilter(ActionEvent.ACTION, event -> {
            if (stopBeforeClose()) event.consume();
        });
        dialog.setOnCloseRequest(event -> {
            if (stopBeforeClose()) event.consume();
        });
        dialog.setOnHidden(event -> {
            stopped.set(true);
            if (pending != null) exporter.cancel(session, takePlan()).thenAccept(ExportDialog::report);
        });

        all.setId("export-all");
        first.setId("export-first");
        last.setId("export-last");
        status.setId("export-status");
        sample.setId("export-sample");
        all.setSelected(true);
        all.selectedProperty().addListener((p, old, selected) -> reset());
        first.textProperty().addListener((p, old, value) -> reset());
        last.textProperty().addListener((p, old, value) -> reset());
        sample.selectedProperty().addListener((p, old, selected) -> next.setDisable(!selected));
        status.setWrapText(true);
        status.setMinHeight(Region.USE_PREF_SIZE);
        details.setPadding(new Insets(4, 8, 4, 0));
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setPrefViewportHeight(154);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        var format = Ui.label(Math.round(profile.width()) + " × " + Math.round(profile.height())
                + " px  ·  " + profile.dpi() + " dpi  ·  项目 exports 文件夹", "muted");
        format.setWrapText(true);
        var body = new VBox(12, Ui.row(8, all, new Label("从"), first, new Label("至"), last),
                format, status, scroll, sample);
        body.setMinWidth(0);
        body.setPrefWidth(400);
        pane.setContent(body);
        reset();
    }

    private static TextField pageField(String title) {
        var field = new TextField();
        field.setPromptText(title);
        field.setAccessibleText(title);
        field.setPrefColumnCount(5);
        return field;
    }

    private void reset() {
        preview = null;
        sample.setSelected(false);
        sample.setVisible(false);
        sample.setManaged(false);
        details.getChildren().clear();
        progress(false, "选择导出范围");
        line("按已保存的页序和画格导出。未保存的修改不会写入图片。");
        next.setText("预检");
    }

    private void progress(boolean working, String message) {
        busy = working;
        status.setText(message);
        status.getStyleClass().remove("error");
        boolean lock = busy || finished || pending != null;
        first.setDisable(lock || all.isSelected());
        last.setDisable(lock || all.isSelected());
        all.setDisable(lock);
        sample.setDisable(lock);
        details.setDisable(busy);
        next.setDisable(busy || finished);
        next.setVisible(!finished);
        next.setManaged(!finished);
        close.setDisable(false);
        close.setText(busy ? "取消导出" : pending == null ? "关闭" : "放弃导出");
        scroll.setVvalue(0);
    }

    private void line(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(Region.USE_PREF_SIZE);
        details.getChildren().add(label);
    }

    private void preview() {
        PageRange range;
        try {
            range = all.isSelected() ? new PageRange(null, null)
                    : new PageRange(Integer.valueOf(first.getText().strip()), Integer.valueOf(last.getText().strip()));
        } catch (IllegalArgumentException invalid) {
            fail("请填写有效的起止页码，结束页不能早于起始页。");
            return;
        }
        progress(true, "正在检查页面和原图…");
        receive(preflight.preview(session, range), value -> {
            preview = value;
            boolean draft = value.sampleRequired();
            progress(false, "共 " + value.pages().size() + " 页" + (draft ? "，有待处理的影响，只能导出样稿" : "，可导出成品"));
            details.getChildren().clear();
            for (var page : value.pages()) {
                String layout = page.layout().slots().size() == 1 ? "单格" : "上下双格";
                line("第 " + page.number() + " 页  ·  " + layout + (page.unresolved().isEmpty()
                        ? "" : "  ·  " + page.unresolved().size() + " 项待处理"));
            }
            sample.setVisible(draft);
            sample.setManaged(draft);
            next.setText(draft ? "导出样稿" : "导出成品");
            next.setDisable(draft);
        }, null);
    }

    private void confirm() {
        progress(true, "正在复核页面和输出目录…");
        receive(preflight.confirm(session, preview.range(), preview, sample.isSelected()),
                confirmation -> receive(exporter.inspectDefault(session, confirmation, profile),
                        this::inspect, plan -> exporter.cancel(session, plan)),
                confirmation -> preflight.releaseConfirmation(session, confirmation));
    }

    private void inspect(ExportPlan plan) {
        pending = plan;
        var existing = plan.targets().stream().filter(target -> target.seen().exists()).toList();
        if (existing.isEmpty()) {
            publish();
            return;
        }
        progress(false, "以下文件已存在，请逐项确认覆盖");
        next.setText("覆盖并导出");
        next.setDisable(true);
        details.getChildren().clear();
        for (var target : existing) {
            var consent = new CheckBox(target.path().getFileName().toString());
            consent.setId("export-overwrite-" + target.page().number());
            consent.selectedProperty().addListener((p, old, selected) -> {
                if (selected) overwrite.add(target.seen().stamp());
                else overwrite.remove(target.seen().stamp());
                next.setDisable(overwrite.size() != existing.size());
            });
            details.getChildren().add(consent);
        }
    }

    private ExportPlan takePlan() {
        var plan = pending;
        pending = null;
        return plan;
    }

    private void publish() {
        progress(true, "正在渲染并逐页发布…");
        details.getChildren().clear();
        exporter.publish(session, takePlan(), Set.copyOf(overwrite), stopped::get)
                .whenComplete((batch, failure) -> Platform.runLater(() -> {
                    if (!dialog.isShowing()) {
                        if (batch != null) ExportCleanup.reportUndelivered(batch.failure());
                        return;
                    }
                    finished = true;
                    sample.setVisible(false);
                    sample.setManaged(false);
                    if (failure != null) {
                        progress(false, "导出结果待核实，请先检查输出文件。");
                        return;
                    }
                    progress(false, "已发布 " + batch.published().size() + " / " + batch.files().size() + " 页");
                    if (batch.failure() != null) line(problem(batch.failure()));
                    for (var file : batch.files()) {
                        String state = switch (file.state()) {
                            case PUBLISHED -> "已发布";
                            case FAILED -> "失败";
                            case NOT_PUBLISHED -> "未发布";
                            case UNKNOWN -> "结果待核实，请勿重复发布";
                        };
                        line(file.path().getFileName() + "  ·  " + state);
                    }
                }));
    }

    private boolean stopBeforeClose() {
        if (!busy && pending == null) return false;
        stopped.set(true);
        progress(true, "正在停止，已发布的文件会保留…");
        close.setDisable(true);
        if (pending != null) release(exporter.cancel(session, takePlan()));
        return true;
    }

    /** Keep the modal alive through cleanup. A forced owner close still returns any late grant. */
    private <T> void receive(CompletionStage<Result<T>> stage, Consumer<T> accept,
                             Function<T, CompletionStage<Result<Unit>>> discard) {
        stage.whenComplete((result, failure) -> {
            if (stopped.get() && failure == null && result.status() == Status.OK && discard != null) {
                // Do not depend on another FX pulse to release after the owner has closed.
                release(discard.apply(result.value()));
                return;
            }
            Platform.runLater(() -> {
                if (failure != null || result.status() != Status.OK) {
                    fail(failure != null ? "导出未完成，请重新预检。" : problem(result.problem()));
                } else if (stopped.get()) {
                    if (discard == null) cancelled();
                    else release(discard.apply(result.value()));
                } else {
                    accept.accept(result.value());
                }
            });
        });
    }

    private void release(CompletionStage<Result<Unit>> stage) {
        stage.whenComplete((result, failure) -> Platform.runLater(() -> {
            if (failure != null) fail("清理未完成，请检查导出目录。");
            else if (result.status() != Status.OK) fail(problem(result.problem()));
            else cancelled();
        }));
    }

    private void cancelled() {
        busy = false;
        dialog.close();
    }

    private void fail(String message) {
        finished = stopped.get();
        reset();
        status.setText("导出未完成");
        status.getStyleClass().add("error");
        details.getChildren().clear();
        line(message);
        next.setText("重新预检");
    }

    private static String problem(Problem problem) {
        if (problem.code() == Code.INVALID_ARGUMENT) {
            return "请检查已保存的页数和导出范围。" + problem.message();
        }
        if (problem.location() != null && problem.location().matches("page\\[\\d+](\\.(TOP|BOTTOM|FULL))?")) {
            String location = problem.location().replace("page[", "第 ").replace("]", " 页")
                    .replace(".TOP", "上格").replace(".BOTTOM", "下格").replace(".FULL", "整页");
            return location + "无法读取。" + problem.message();
        }
        return problem.message();
    }

    private static void report(Result<Unit> result) {
        ExportCleanup.reportUndelivered(result.problem());
    }
}

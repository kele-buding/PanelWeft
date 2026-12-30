package org.panelweft.app;

import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.panelweft.api.Action;
import org.panelweft.api.Binding;
import org.panelweft.api.Code;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;
import org.panelweft.ui.LatestRequest;
import org.panelweft.ui.ReceiptDelivery;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

/** Rebuild the inbox from persisted keys. Never call a business command while recovering. */
final class PendingPanel extends ScrollPane {
    private final ProjectRuntime runtime;
    private final Predicate<PendingOperation> hasEditor;
    private final Runnable delivered;
    private final VBox rows = new VBox(4);
    private long generation;

    private final Consumer<Location> recover;
    private final javafx.animation.PauseTransition recheck =
            new javafx.animation.PauseTransition(javafx.util.Duration.millis(180));
    private final java.util.Set<PendingOperation> claimed = new java.util.HashSet<>();

    PendingPanel(ProjectRuntime runtime, Predicate<PendingOperation> hasEditor,
                 Consumer<Location> recover, Runnable delivered) {
        this.recover = recover;
        recheck.setOnFinished(e -> {
            if (claimed.stream().anyMatch(op -> !hasEditor.test(op))) {
                refresh();
                delivered.run();
            }
        });
        this.runtime = runtime;
        this.hasEditor = hasEditor;
        this.delivered = delivered;
        var heading = Ui.label("待核对操作", "tool-title");
        heading.setGraphic(Icon.HISTORY.node());
        var body = new VBox(4, heading, rows);
        body.setMinWidth(0);
        body.getStyleClass().add("pending-inbox");
        setContent(body);
        setFitToWidth(true);
        setHbarPolicy(ScrollBarPolicy.NEVER);
        setMaxHeight(152);
        setMinHeight(76);
        setVisible(false);
        managedProperty().bind(visibleProperty());
        rows.setMinWidth(0);
        rows.getStyleClass().add("pending");
    }

    void editorChanged() {
        if (!claimed.isEmpty()) recheck.playFromStart();
    }

    void clear() {
        recheck.stop();
        claimed.clear();
        generation++;
        rows.getChildren().clear();
        setVisible(false);
    }

    void refresh() {
        refresh(ignored -> {}, () -> {});
    }

    void refresh(Consumer<Session> unresolved, Runnable empty) {
        clear();
        long ticket = generation;
        var session = runtime.session();
        // Creation receipts belong to the launcher. A project can only deliver its own results.
        load(session, ticket, unresolved).thenRun(() -> {
            if (valid(session, ticket) && rows.getChildren().isEmpty()) empty.run();
        });
    }

    private boolean valid(Optional<Session> scope, long ticket) {
        return generation == ticket && (scope.isEmpty() || scope.equals(runtime.session()));
    }

    private CompletionStage<Void> load(Optional<Session> scope, long ticket, Consumer<Session> unresolved) {
        return runtime.projects().pending(scope).handleAsync((pending, error) -> {
            if (!valid(scope, ticket)) return null;
            boolean failed = error != null || pending.status() != Status.OK;
            if (failed) {
                var message = Ui.label("无法读取操作记录，请稍后重新核对。", "error");
                message.setGraphic(Icon.WARNING.node());
                message.setWrapText(true);
                rows.getChildren().add(message);
            } else {
                for (var operation : pending.value()) show(scope, operation, ticket);
            }
            setVisible(!rows.getChildren().isEmpty());
            if (error != null || !LeaveChecks.settled(pending)) {
                scope.ifPresent(unresolved);
            }
            return null;
        }, Platform::runLater);
    }

    private void show(Optional<Session> scope, PendingOperation operation, long ticket) {
        var key = operation.key();
        String label = switch (key.action()) {
            case CREATE_PROJECT -> "创建项目";
            case SAVE_ASSET -> "保存资产";
            case SAVE_PAGE -> "保存页面";
            case SET_ACTIVE -> "调整启停";
            case SWITCH_VERSION -> "切换版本";
            case RESTORE_VERSION -> "恢复版本";
            case IMPORT_IMAGE -> "导入图片";
            case SAVE_NOVEL -> "保存原文";
            case SAVE_SHOTS -> "保存分镜";
            case ORDER_PAGES -> "调整页序";
            case REPLACE_SLOTS -> "替换格图";
            case CORRECT -> "更正引用";
            case REVIEW -> "处理影响";
            case RECHECK -> "复查问题";
            case CREATE_PLAN -> "新建计划";
            case FEEDBACK -> "反馈执行结果";
            case RETAIN -> "保留候选";
            case ADOPT -> "采纳候选";
            case CLEAN -> "清理候选";
        };
        label += " · " + java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm")
                .withZone(java.time.ZoneId.systemDefault()).format(operation.recorded());
        var title = new Label(label);
        title.setMinWidth(0);
        title.setTooltip(new Tooltip(label + "  /  " + key.id().value()));
        var detail = Ui.label("正在核对原操作…", "muted");
        detail.setMinWidth(0);
        detail.setMaxWidth(Double.MAX_VALUE);
        var description = new Tooltip();
        description.textProperty().bind(detail.textProperty());
        detail.setTooltip(description);
        HBox.setHgrow(detail, Priority.ALWAYS);
        var button = new Button("我已核对", Icon.CHECK.node());
        button.setMinWidth(Button.USE_PREF_SIZE);
        button.setDisable(true);
        var row = Ui.row(12, title, detail, button);
        row.getStyleClass().add("pending-row");
        row.setMinWidth(0);
        rows.getChildren().add(row);

        var delivery = new ReceiptDelivery(scope, key, runtime.projects(), runtime.commands(),
                Platform::runLater, () -> valid(scope, ticket));
        delivery.lookup().thenAccept(outcome -> {
            if (!valid(scope, ticket)) return;
            if (outcome.isEmpty()) {
                detail.getStyleClass().add("warning");
                detail.setGraphic(Icon.WARNING.node());
                detail.setText(Feedback.describe(Code.PENDING));
                return;
            }
            var result = outcome.get();
            if (claimedByEditor(operation, detail)) return;
            if (key.action() == Action.RETAIN) {
                var generation = runtime.localGeneration();
                if (generation.isEmpty() || scope.isEmpty()) {
                    detail.setText("候选服务未就绪，请重新核对。");
                    return;
                }
                generation.get().applyRetain(scope.get(), operation, result).thenAcceptAsync(applied -> {
                    if (!valid(scope, ticket)) return;
                    if (!applied) {
                        detail.setText("候选登记或准备占用尚未核实，请重新核对。");
                        return;
                    }
                    display(result, scope, ticket, detail, button);
                    if (result.status() == Status.FAILED) {
                        detail.setText("候选未登记，已保留原图和调用记录，可继续生成");
                    }
                }, Platform::runLater);
                return;
            }
            var mark = operation.submitted();
            if (mark == null || scope.isEmpty()
                    || key.action() != Action.SAVE_ASSET && key.action() != Action.SAVE_NOVEL) {
                display(result, scope, ticket, detail, button);
                return;
            }
            // On reopen a newer draft may still need the original receipt's binding. Let the
            // responsible editor validate and apply it before acknowledging the operation.
            var session = scope.orElseThrow();
            var query = new org.panelweft.api.Query(session, java.util.UUID.randomUUID());
            runtime.drafts().read(query, mark.draft()).whenCompleteAsync((stored, failure) -> {
                if (!valid(scope, ticket) || claimedByEditor(operation, detail)) return;
                if (failure != null || stored.status() != Status.OK) {
                    detail.setText("无法检查草稿，请重新核对。");
                    return;
                }
                var head = stored.value().map(org.panelweft.api.Draft::head).orElse(null);
                if (head == null || !EditorRoutes.editable(head.kind()) || head.sequence() < mark.sequence()) {
                    display(result, scope, ticket, detail, button);
                    return;
                }
                detail.setText("尚有对应草稿，请在编辑器中核对结果。");
                button.setText("打开草稿");
                button.setOnAction(e -> {
                    if (valid(scope, ticket)) recover.accept(new Location(View.EDIT, session,
                            head.base() == null ? null : head.base().asset(), null, null, head.id(),
                            null, null, null, null, null, null));
                });
                claimed.add(operation);
                button.setDisable(false);
            }, Platform::runLater);
        });
        button.setOnAction(event -> {
            if (!valid(scope, ticket) || hasEditor.test(operation)) {
                refresh();
                return;
            }
            button.setDisable(true);
            // The exact version or terminal problem is already visible. The click confirms the display.
            delivery.deliver(result -> button.setText("确认中…")).thenAccept(ok -> {
                if (!valid(scope, ticket)) return;
                if (ok) {
                    rows.getChildren().remove(row);
                    setVisible(!rows.getChildren().isEmpty());
                    delivered.run();
                } else {
                    button.setText("重试确认");
                    button.setGraphic(Icon.REFRESH.node());
                    button.setDisable(false);
                }
            });
        });
    }

    private boolean claimedByEditor(PendingOperation operation, Label detail) {
        if (!hasEditor.test(operation)) return false;
        claimed.add(operation);
        detail.setText("请在对应编辑页核对并应用结果");
        return true;
    }

    private void display(Result<Receipt> result, Optional<Session> scope, long ticket, Label detail, Button button) {
        if (result.status() == Status.OK && !result.value().versions().isEmpty()) {
            showSavedVersion(result.value().versions().getFirst(), scope.orElseThrow(), ticket, detail, button);
        } else {
            if (result.status() != Status.OK) {
                detail.getStyleClass().add("warning");
                detail.setGraphic(Icon.WARNING.node());
            }
            detail.setText(description(result));
            button.setDisable(false);
        }
    }

    private void showSavedVersion(Binding binding, Session session, long ticket, Label detail, Button button) {
        var requests = new LatestRequest(runtime::session, Platform::runLater);
        var query = requests.start(session);
        runtime.queries().detail(query, binding.saved()).whenComplete((result, failure) ->
                requests.deliver(query, result, found -> {
                    if (!valid(Optional.of(session), ticket)) return;
                    if (failure != null || found.status() != Status.OK
                            || !found.value().info().ref().equals(binding.saved())
                            || found.value().info().versionNumber() != binding.versionNumber()) {
                        detail.setText("未能核实原版本，请稍后重新核对");
                        return;
                    }
                    detail.setText(found.value().name() + " · 已保存第 " + binding.versionNumber()
                            + " 版，当前第 " + found.value().info().currentVersionNumber() + " 版");
                    button.setDisable(false);
                }, ignored -> {}));
    }

    private static String description(Result<Receipt> result) {
        if (result.status() != Status.OK) return Feedback.describe(result.problem().code());
        if (result.value().key().action() == Action.RETAIN) {
            return "候选已登记 · " + result.value().objects().getFirst();
        }
        if (result.value().key().action() == Action.CREATE_PROJECT) {
            return "已创建项目 · " + result.value().key().project().value();
        }
        return result.value().changed() ? "操作已完成" : "已核实，无变更";
    }
}

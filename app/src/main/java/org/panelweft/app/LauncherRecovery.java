package org.panelweft.app;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.panelweft.api.OpKey;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Status;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;

/** Launcher only. Session writes remain in the owning workbench's PendingPanel. */
final class LauncherRecovery extends VBox {
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private final ProjectService projects;
    private final Runnable refreshLauncher;
    private final Consumer<PendingOperation> openProject;
    private final Label message = Ui.label("", "warning");
    private final Button details = new Button("查看详情");
    private final Button check = new Button("检查结果");
    private final VBox rows = new VBox(6);
    private final ScrollPane scroll = new ScrollPane(rows);
    private final LinkedHashMap<OpKey, Entry> entries = new LinkedHashMap<>();
    private List<ProjectRuntime.Recent> recent = List.of();
    private long revision;
    private boolean unreadable;

    LauncherRecovery(ProjectRuntime runtime, Runnable refreshLauncher, Consumer<PendingOperation> openProject) {
        super(5);
        projects = runtime.projects();
        this.refreshLauncher = refreshLauncher;
        this.openProject = openProject;
        setId("launcher-recovery");
        setMinWidth(0);
        getStyleClass().add("pending-inbox");
        setVisible(false);
        managedProperty().bind(visibleProperty());
        message.setId("recovery-message");
        message.setGraphic(Icon.HISTORY.node(16));
        message.setMinWidth(0);
        message.setMaxWidth(Double.MAX_VALUE);
        message.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        HBox.setHgrow(message, Priority.ALWAYS);
        details.setId("recovery-details");
        details.getStyleClass().add("flat");
        details.setOnAction(e -> expanded(!scroll.isVisible()));
        check.setId("recovery-check");
        check.setOnAction(e -> {
            if (unreadable) {
                check.setDisable(true);
                refreshLauncher.run();
            } else {
                expanded(true);
                entries.values().forEach(Entry::lookup);
            }
        });
        for (var button : List.of(details, check)) {
            button.setMinWidth(USE_PREF_SIZE);
            button.managedProperty().bind(button.visibleProperty());
        }
        scroll.setMinWidth(0);
        scroll.setMinHeight(74);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setFitToWidth(true);
        scroll.setVisible(false);
        scroll.managedProperty().bind(scroll.visibleProperty());
        rows.setMinWidth(0);
        rows.setPadding(new Insets(4, 8, 4, 8));
        getChildren().setAll(Ui.row(4, message, details, check), scroll);
    }

    void clear() {
        revision++;
        unreadable = false;
        recent = List.of();
        entries.clear();
        rows.getChildren().clear();
        scroll.setVisible(false);
        setVisible(false);
    }

    void refresh() {
        long ticket = ++revision;
        CreationCheck.pending(projects).thenAcceptAsync(result -> {
            if (ticket != revision) return;
            unreadable = result.isEmpty();
            if (unreadable) {
                expanded(false);
                return;
            }
            var keep = new LinkedHashMap<OpKey, Entry>();
            for (var pending : result.get()) {
                var row = entries.get(pending.key());
                keep.put(pending.key(), row != null && row.pending.directory().equals(pending.directory())
                        ? row : new Entry(pending));
            }
            entries.clear();
            entries.putAll(keep);
            rows.getChildren().setAll(entries.values());
            scroll.setPrefHeight(entries.size() > 1 ? 148 : 88);
            if (entries.isEmpty()) scroll.setVisible(false);
            names(recent);
        }, Platform::runLater);
    }

    /** Only use names that the existing recent list verified for this identity and directory. */
    void names(List<ProjectRuntime.Recent> recent) {
        this.recent = recent;
        for (var row : entries.values()) {
            row.name = recent.stream().filter(item -> item.problem() == null
                            && item.id().equals(row.pending.key().project())
                            && item.directory().equals(row.pending.directory()))
                    .map(ProjectRuntime.Recent::name).findFirst().orElse(null);
            String text = row.name == null ? "创建项目" : row.name;
            row.title.setText(text);
            row.title.setTooltip(new Tooltip(text));
        }
        summary();
    }

    private void expanded(boolean show) {
        scroll.setVisible(show);
        summary();
    }

    private void summary() {
        setVisible(unreadable || !entries.isEmpty());
        if (!isVisible()) return;
        details.setVisible(!unreadable);
        details.setText(scroll.isVisible() ? "收起详情" : "查看详情");
        boolean single = entries.size() == 1;
        long remaining = entries.values().stream().filter(entry -> entry.answer == null).count();
        long created = entries.values().stream().filter(Entry::created).count();
        long failed = entries.size() - remaining - created;
        boolean checked = remaining == 0;
        boolean retry = entries.values().stream().anyMatch(entry -> entry.confirmationFailed);
        boolean complete = !unreadable && checked && failed == 0 && !retry;
        message.getStyleClass().removeAll("warning", "creation-success");
        message.getStyleClass().add(complete ? "creation-success" : "warning");
        message.setGraphic((complete ? Icon.CHECK : Icon.HISTORY).node(16));
        if (unreadable) {
            message.setText("无法读取创建记录，请重试。");
        } else if (retry) {
            message.setText("有创建结果未能确认，请查看详情后重试。");
        } else if (checked) {
            message.setText(failed == 0 ? "已找到 " + created + " 个成功创建的项目"
                    : created == 0 ? "有 " + failed + " 个项目创建失败"
                    : "已创建 " + created + " 个项目，另有 " + failed + " 个创建失败");
        } else if (single && entries.firstEntry().getValue().name != null) {
            message.setText("请检查“" + entries.firstEntry().getValue().name + "”是否已创建。");
        } else {
            message.setText("有 " + remaining + " 项创建结果待检查。");
        }
        message.setTooltip(new Tooltip(message.getText()));
        check.setVisible(unreadable || !checked && (!single || !scroll.isVisible()));
        check.setText(unreadable ? "重试" : single ? "检查创建结果" : scroll.isVisible() ? "全部检查" : "检查结果");
        check.setDisable(!unreadable && entries.values().stream().allMatch(e -> e.answer != null || e.busy));
    }

    private final class Entry extends HBox {
        final PendingOperation pending;
        final Label title = new Label();
        final Label result = Ui.label("创建结果尚未确认。", "muted");
        final Button action = new Button("检查结果");
        final VBox actions = new VBox(3, action);
        String name;
        CreationCheck answer;
        boolean busy;
        boolean confirmationFailed;

        Entry(PendingOperation pending) {
            super(6);
            this.pending = pending;
            getStyleClass().add("creation-entry");
            setMinWidth(0);
            setAlignment(javafx.geometry.Pos.CENTER_LEFT);
            title.setMinWidth(0);
            title.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(title, Priority.ALWAYS);
            var time = Ui.label(TIME.format(pending.recorded()), "muted");
            time.setMinWidth(USE_PREF_SIZE);
            var path = Ui.label(pending.directory().toString(), "muted");
            path.setMinWidth(0);
            path.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
            path.setTooltip(new Tooltip(path.getText()));
            result.setWrapText(true);
            result.getStyleClass().add("creation-result");
            var info = new VBox(2, Ui.row(6, title, time), path, result);
            info.setMinWidth(0);
            HBox.setHgrow(info, Priority.ALWAYS);
            action.setMinWidth(USE_PREF_SIZE);
            action.getStyleClass().add("creation-check");
            action.setOnAction(e -> {
                if (answer == null) lookup();
                else acknowledge(false);
            });
            actions.setAlignment(javafx.geometry.Pos.CENTER_RIGHT);
            actions.setMinWidth(USE_PREF_SIZE);
            getChildren().setAll(info, actions);
        }

        private boolean created() { return answer != null && answer.seen() == Status.OK; }

        private void busy(boolean value) {
            busy = value;
            actions.setDisable(value);
            summary();
        }

        private void lookup() {
            if (answer != null || busy) return;
            busy(true);
            result.setText("正在检查创建结果…");
            CreationCheck.lookup(projects, pending.key()).thenAcceptAsync(reply -> {
                if (entries.get(pending.key()) != this) return;
                result.setText(reply.message());
                if (reply.confirmedResult()) {
                    answer = reply;
                    action.getStyleClass().remove("creation-check");
                    action.getStyleClass().add("creation-confirm");
                    action.setText("确认结果");
                    if (created()) {
                        var open = new Button("确认并打开");
                        open.getStyleClass().addAll("primary", "creation-open");
                        open.setMinWidth(USE_PREF_SIZE);
                        open.setOnAction(e -> acknowledge(true));
                        action.getStyleClass().add("flat");
                        actions.getChildren().addFirst(open);
                    }
                } else {
                    action.setText("重新检查");
                }
                busy(false);
            }, Platform::runLater);
        }

        private void acknowledge(boolean open) {
            if (busy || answer == null || open && !created() || entries.get(pending.key()) != this) return;
            busy(true);
            action.setText("确认中…");
            answer.acknowledge(projects).thenAcceptAsync(ok -> {
                if (entries.get(pending.key()) != this) return;
                if (ok) {
                    entries.remove(pending.key());
                    rows.getChildren().remove(this);
                    if (entries.isEmpty()) scroll.setVisible(false);
                    summary();
                    // Confirmation rechecks the original receipt. Opening still goes through
                    // Desktop's project identity, exclusive session and window checks.
                    if (open) openProject.accept(pending);
                    else refreshLauncher.run();
                } else {
                    confirmationFailed = true;
                    result.setText("确认未完成，请检查原文件夹后重试。");
                    action.setText("重试确认");
                    busy(false);
                }
            }, Platform::runLater);
        }
    }
}

package org.panelweft.app;

import java.util.*;
import java.util.stream.Collectors;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

final class ImpactTab extends EvidenceTab {
    private final TableView<Issue> table = new TableView<>();
    private final List<Issue> loaded = new ArrayList<>();
    private final ComboBox<String> filter = new ComboBox<>();
    private final Label basis = StartViews.label("请选择一个原因", "subtitle");
    private final ListView<String> paths = new ListView<>();
    private final Label history = StartViews.label("", "muted");
    private final TextField reason = new TextField();
    private final ComboBox<String> decision = new ComboBox<>();
    private final Button more = button("更多成稿", () -> read(false));
    private final Button nextPath = button("更多路径", () -> loadPaths(false));
    private final Button submit = button("确认本项", this::decide);
    private final Button recheck = button("重新核实", this::recheck);
    private final Button trace = button("追溯成稿", () -> open(View.TRACE, selected().output()));
    private final Button source = button("实际输入", () -> open(View.TRACE, selected().actual()));
    private final HBox controls = new HBox(8, trace, source, button("高亮路径", () -> host.graph(selected().output(), selected())),
            nextPath, recheck);
    private final HBox choices = new HBox(8, decision, reason, submit);
    private final Map<UUID, String> notes = new HashMap<>();
    private final EvidencePages<Impact> list = new EvidencePages<>(this, more::setDisable);
    private final EvidencePages<Trace> pathPages = new EvidencePages<>(this, nextPath::setDisable);
    private Issue detail;
    private boolean displaying;
    private String listStatus = "";
    private String pathStatus = "";
    private UUID focused;

    ImpactTab(ProjectRuntime runtime, FxWorkbench host, Location target) {
        super(runtime, host, target);
        heading.setText("变更影响");
        filter.getItems().addAll("全部原因", "版本变化", "停用引用", "引用断点");
        filter.getSelectionModel().selectFirst();
        filter.setOnAction(e -> display());
        more.setDisable(true);
        var bar = new FlowPane(8, 6, filter, button("刷新", this::refresh), more);
        if (exact != null) bar.getChildren().add(button("全部在用待办", () -> open(View.IMPACT, null)));
        root.setTop(new VBox(10, heading, bar));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.getColumns().add(column("成稿", 150, i -> name(i.output())));
        table.getColumns().add(column("类型", 106, i -> kind(i.kind())));
        table.getColumns().add(column("实际输入  →  当前目标", 224, i -> name(i.actual())
                + (i.kind() == IssueKind.CHANGED ? "  →  " + name(i.target()) : "")));
        table.getColumns().add(column("位置", 124, i -> i.positions().stream()
                .map(EvidenceViews::position).collect(Collectors.joining("、"))));
        table.getColumns().add(column("状态", 100, i -> state(i.state())));
        table.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2 && selected() != null) open(View.TRACE, selected().output());
        });
        table.getSelectionModel().selectedItemProperty().addListener((p, old, next) -> {
            if (!displaying) show(next);
        });
        reason.setPromptText("填写本次复核的理由");
        HBox.setHgrow(reason, Priority.ALWAYS);
        paths.setId("issue-paths");
        paths.setPlaceholder(new Label("没有可展开的传播路径"));
        decision.setPromptText("选择决定");
        decision.setPrefWidth(132);
        choices.managedProperty().bind(choices.visibleProperty());
        history.setWrapText(true);
        var detail = new VBox(9, basis, paths, controls, history, choices);
        detail.setPadding(new javafx.geometry.Insets(10, 0, 0, 0));
        VBox.setVgrow(paths, Priority.ALWAYS);
        detail.setMinHeight(184);
        var split = new SplitPane(table, detail);
        split.setOrientation(javafx.geometry.Orientation.VERTICAL);
        split.setDividerPositions(0.53);
        root.setCenter(split);
        show(null);
    }

    static String state(IssueState state) {
        return switch (state) {
            case OPEN -> "待复核";
            case KEPT -> "已保留";
            case DEFERRED -> "已暂缓";
            case TO_UPDATE -> "待更新";
            case RESOLVED -> "已解决";
        };
    }

    static String kind(IssueKind kind) {
        return switch (kind) {
            case CHANGED -> "版本变化";
            case DISABLED -> "停用引用";
            case BROKEN -> "引用断点";
        };
    }

    private Issue selected() { return table.getSelectionModel().getSelectedItem(); }
    @Override void refresh() { read(true); }

    private void status() {
        if (!deliveryBusy()) status.setText(listStatus.isEmpty() ? pathStatus : listStatus);
    }

    private void read(boolean reset) {
        reset |= list.stale();
        if (reset) {
            show(null);
            loaded.clear();
            table.getItems().clear();
            table.setPlaceholder(new Label("正在查询…"));
        }
        listStatus = "正在读取清单…";
        status();
        list.read(reset, window -> runtime.dependencies().impacts(window, exact), items -> {
            var refs = new HashSet<Ref>();
            if (exact != null) refs.add(exact);
            for (var impact : items) for (var row : impact.causes()) {
                refs.add(row.output());
                refs.add(row.actual());
                if (row.target() != null) refs.add(row.target());
            }
            return refs;
        }, (batch, names) -> {
            labels.putAll(names);
            more.setText("更多成稿");
            listStatus = "";
            batch.items().forEach(i -> loaded.addAll(i.causes()));
            display();
            status();
        }, code -> {
            more.setText(list.stale() ? "重新加载清单" : "重试清单");
            listStatus = "清单读取失败。" + Feedback.describe(code);
            table.setPlaceholder(new Label(listStatus));
            status();
        });
    }

    private void display() {
        int index = filter.getSelectionModel().getSelectedIndex();
        var items = loaded.stream().filter(i -> index == 0 || kind(i.kind()).equals(filter.getValue())).toList();
        var count = items.stream().map(Issue::output).distinct().count();
        if (exact != null) host.title(this, name(exact) + " · 复核");
        heading.setText((exact == null ? "在用待办" : name(exact) + "   ·   复核记录")
                + "     " + count + " 份成稿  /  " + items.size() + " 个原因" + (list.more() ? "（已载入）" : ""));
        table.setPlaceholder(new Label("当前范围内没有匹配的问题"));
        // Replacing TableView items can emit transient null/first-item selections. Preserve a still
        // visible detail and its paths, including the user's in-progress decision and path cursor.
        var row = items.stream().filter(i -> i.id().equals(focused)).findFirst()
                .orElse(items.isEmpty() ? null : items.getFirst());
        displaying = true;
        try {
            table.getItems().setAll(items);
            if (row == null) table.getSelectionModel().clearSelection();
            else table.getSelectionModel().select(row);
        } finally {
            displaying = false;
        }
        show(row);
        if (row == null) {
            pathStatus = "清单已更新";
            status();
        }
    }

    private void show(Issue issue) {
        if (issue != null && issue == detail) return;
        if (detail != null) notes.put(detail.id(), reason.getText());
        // The immutable row already contains the complete issue history. Only its paths need a query.
        detail = issue;
        pathPages.clear();
        pathStatus = "";
        controls.setDisable(issue == null);
        paths.getItems().clear();
        choices.setVisible(false);
        history.setText("");
        history.setTooltip(null);
        if (issue == null) {
            basis.setText("请选择一个原因");
            return;
        }
        focused = issue.id();
        reason.setText(notes.getOrDefault(focused, ""));
        var caption = labels.get(issue.output());
        decision.getItems().setAll("保留实际用版", "暂缓处理", "手动改稿");
        if (caption != null && caption.kind() == Kind.FRAME) decision.getItems().add("重新生成");
        decision.getSelectionModel().clearSelection();
        choices.setVisible(issue.kind() == IssueKind.CHANGED && issue.state() != IssueState.RESOLVED
                && issue.state() != IssueState.KEPT);
        deliveryChanged(deliveryBusy());
        basis.setText(name(issue.output()) + "   ·   " + kind(issue.kind()) + "   ·   修订 " + issue.revision());
        history.setText(issue.history().isEmpty() ? "" : "最近处理   " + issue.history().getLast().reason());
        history.setTooltip(new Tooltip(issue.history().stream().map(r -> r.time() + "   " + state(r.state())
                + "   " + r.reason()).collect(Collectors.joining("\n"))));
        loadPaths(true);
    }

    private void loadPaths(boolean reset) {
        Issue issue = detail;
        if (issue == null) return;
        reset |= pathPages.stale();
        if (reset) paths.getItems().clear();
        pathStatus = "正在读取传播路径…";
        paths.setPlaceholder(new Label(pathStatus));
        status();
        pathPages.read(reset, window -> runtime.dependencies().paths(window, issue.id()), EvidenceTab::references,
                (batch, names) -> {
                    if (detail != issue) return;
                    labels.putAll(names);
                    nextPath.setText("更多路径");
                    paths.setPlaceholder(new Label("没有可展开的传播路径"));
                    for (var trace : batch.items()) paths.getItems().add(
                            (trace.path().size() > 1 ? "间接    " : "直接    ") + path(trace, Direction.INPUTS));
                    pathStatus = switch (issue.kind()) {
                        case DISABLED -> "请重新启用来源或通过改稿解除引用，再重新核实";
                        case BROKEN -> "请恢复原件或修正错误引用，再重新核实";
                        case CHANGED -> "决定仅适用于所选原因，保留旧版不会替换原有引用";
                    };
                    status();
                }, code -> {
                    nextPath.setText(pathPages.stale() ? "重新加载路径" : "重试路径");
                    pathStatus = "路径读取失败。" + Feedback.describe(code);
                    paths.setPlaceholder(new Label(pathStatus));
                    status();
                });
    }

    @Override void deliveryChanged(boolean busy) {
        submit.setDisable(busy || detail == null);
        recheck.setDisable(busy || detail == null || detail.state() == IssueState.RESOLVED);
    }

    @Override public void close() {
        list.clear();
        pathPages.clear();
        super.close();
    }

    private void decide() {
        var issue = selected();
        if (issue == null || deliveryBusy()) return;
        int index = decision.getSelectionModel().getSelectedIndex();
        if (index < 0 || reason.getText().isBlank()) {
            status.setText("请选择决定并填写理由");
            return;
        }
        var choice = List.of(Choice.KEEP, Choice.DEFER, Choice.MANUAL, Choice.GENERATE).get(index);
        var request = new Decision(issue.id(), issue.revision(), issue.output(), issue.actual(),
                issue.target(), choice, reason.getText().strip());
        commit(Action.REVIEW, w -> runtime.dependencies().review(w, request), this::finished);
    }

    private void recheck() {
        var issue = selected();
        if (issue == null || deliveryBusy()) return;
        commit(Action.RECHECK, w -> runtime.dependencies().recheck(w, issue.id(), issue.revision()), this::finished);
    }

    private void finished(Result<Receipt> result) {
        if (result.status() == Status.OK) {
            host.notifyUser("已核实所选原因", Optional.empty());
            refresh();
        } else {
            host.notifyUser("请刷新清单后重新核对", Optional.of(result.problem()));
        }
    }
}

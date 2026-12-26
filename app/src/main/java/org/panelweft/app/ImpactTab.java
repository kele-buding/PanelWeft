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
    private final Button nextPath = button("更多路径", () -> loadPaths(pathCursor()));
    private final Button submit = button("确认本项", this::decide);
    private final Button recheck = button("重新核实", this::recheck);
    private final Button trace = button("追溯成稿", () -> open(View.TRACE, selected().output()));
    private final Button source = button("实际输入", () -> open(View.TRACE, selected().actual()));
    private final HBox controls = new HBox(8, trace, source, button("高亮路径", () -> host.graph(selected().output(), selected())),
            nextPath, recheck);
    private final HBox choices = new HBox(8, decision, reason, submit);
    private final Map<UUID, String> notes = new HashMap<>();
    private Window cursor;
    private Window pathCursor;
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
            if (old != null) notes.put(old.id(), reason.getText());
            show(next);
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

    private Window pathCursor() { return pathCursor; }
    private Issue selected() { return table.getSelectionModel().getSelectedItem(); }
    @Override void refresh() { read(true); }

    private void read(boolean reset) {
        if (reset) {
            cursor = first();
            loaded.clear();
            table.getItems().clear();
            table.setPlaceholder(new Label("正在查询…"));
        }
        if (cursor == null) return;
        long request = begin();
        more.setDisable(true);
        load(request, runtime.dependencies().impacts(cursor, exact), batch -> {
            var refs = new HashSet<Ref>();
            if (exact != null) refs.add(exact);
            for (var impact : batch.items()) for (var row : impact.causes()) {
                refs.add(row.output());
                refs.add(row.actual());
                if (row.target() != null) refs.add(row.target());
            }
            captions(request, refs, () -> {
                cursor = next(batch);
                more.setDisable(cursor == null);
                batch.items().forEach(i -> loaded.addAll(i.causes()));
                display();
            });
        });
    }

    private void display() {
        int index = filter.getSelectionModel().getSelectedIndex();
        var items = loaded.stream().filter(i -> index == 0 || kind(i.kind()).equals(filter.getValue())).toList();
        var count = items.stream().map(Issue::output).distinct().count();
        if (exact != null) host.title(this, name(exact) + " · 复核");
        heading.setText((exact == null ? "在用待办" : name(exact) + "   ·   复核记录")
                + "     " + count + " 份成稿  /  " + items.size() + " 个原因" + (cursor == null ? "" : "（已载入）"));
        table.setPlaceholder(new Label("当前范围内没有匹配的问题"));
        table.getItems().setAll(items);
        var selection = table.getSelectionModel();
        if (items.isEmpty()) {
            show(null);
            status.setText("清单已更新");
        } else {
            var row = items.stream().filter(i -> i.id().equals(focused)).findFirst().orElse(items.getFirst());
            if (selection.getSelectedItem() == row) show(row);
            else selection.select(row);
        }
    }

    private void show(Issue issue) {
        controls.setDisable(issue == null);
        paths.getItems().clear();
        choices.setVisible(false);
        history.setText("");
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
        recheck.setDisable(issue.state() == IssueState.RESOLVED);
        basis.setText(name(issue.output()) + "   ·   " + kind(issue.kind()) + "   ·   修订 " + issue.revision());
        history.setText(issue.history().isEmpty() ? "" : "最近处理   " + issue.history().getLast().reason());
        history.setTooltip(new Tooltip(issue.history().stream().map(r -> r.time() + "   " + state(r.state())
                + "   " + r.reason()).collect(Collectors.joining("\n"))));
        loadPaths(first());
    }

    private void loadPaths(Window window) {
        Issue issue = selected();
        if (issue == null || window == null) return;
        nextPath.setDisable(true);
        long request = begin();
        load(request, runtime.dependencies().paths(window, issue.id()), batch ->
                captions(request, references(batch.items()), () -> {
                    if (selected() != issue) return;
                    pathCursor = next(batch);
                    nextPath.setDisable(pathCursor == null);
                    for (var trace : batch.items()) paths.getItems().add(
                            (trace.path().size() > 1 ? "间接    " : "直接    ") + path(trace, Direction.INPUTS));
                    status.setText(switch (issue.kind()) {
                        case DISABLED -> "请重新启用来源或通过改稿解除引用，再重新核实";
                        case BROKEN -> "请恢复原件或修正错误引用，再重新核实";
                        case CHANGED -> "决定仅适用于所选原因，保留旧版不会替换原有引用";
                    });
                }));
    }

    private void decide() {
        var issue = selected();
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

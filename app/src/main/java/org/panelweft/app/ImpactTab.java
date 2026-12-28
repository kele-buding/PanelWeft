package org.panelweft.app;

import java.util.*;
import java.util.stream.Collectors;
import javafx.geometry.Orientation;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

final class ImpactTab extends EvidenceTab {
    private final TableView<Issue> table = new TableView<>();
    private final List<Issue> loaded = new ArrayList<>();
    private final ComboBox<String> filter = new ComboBox<>();
    private final Label totals = text("", "muted");
    private final Label basis = text("选择一条记录查看影响", "tool-title");
    private final Label summary = text("", "muted", "issue-summary");
    private final ListView<Trace> paths = new ListView<>();
    private final Label history = text("", "muted", "issue-history");
    private final TextField reason = new TextField();
    private final ComboBox<String> decision = new ComboBox<>();
    private final Button more = flat("加载更多", Icon.MORE, () -> read(false));
    private final Button nextPath = flat("更多路径", Icon.MORE, () -> loadPaths(false));
    private final Button submit = Ui.button("确认本项", Icon.CHECK, this::decide);
    private final Button recheck = flat("重新核实", Icon.REFRESH, this::recheck);
    private final Button trace = flat("查看依赖", Icon.LOCATE, () -> open(View.TRACE, selected().output()));
    private final Button source = flat("引用版本", Icon.FILE, () -> open(View.TRACE, selected().actual()));
    private final Button highlight = flat("高亮路径", Icon.GRAPH, () -> host.graph(selected().output(), selected()));
    private final HBox controls = line(trace, source, highlight, nextPath, recheck);
    private final HBox choices = line(decision, reason, submit);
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
        heading.setText(exact == null ? "待处理变更" : "复核记录");
        heading.setMinWidth(0);
        filter.getItems().addAll("全部原因", "版本变化", "停用引用", "引用断点");
        filter.setAccessibleText("按原因筛选影响");
        filter.setPrefWidth(120);
        filter.getSelectionModel().selectFirst();
        filter.setOnAction(e -> display());
        var bar = Ui.toolbar(heading, totals, Ui.spacer(), Icon.FILTER.node(), filter, more,
                Ui.icon(Icon.REFRESH, "刷新清单", this::refresh));
        if (exact != null) {
            var all = flat("全部待处理", Icon.HISTORY, () -> open(View.IMPACT, null));
            compact(820, all);
            bar.getChildren().add(all);
        }
        compact(680, more);
        root.setTop(bar);
        table.getStyleClass().add("evidence-table");
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        table.getColumns().add(column("受影响资产", 210, 102, i -> asset(i.output()), i -> name(i.output())));
        table.getColumns().add(column("原因", 138, 100, ImpactTab::cause, i -> kind(i.kind())));
        var reference = column("引用版本与变更", 245, 105, this::reference, this::description);
        var position = column("位置", 136, 76, i -> text(positions(i)), ImpactTab::positions);
        reference.visibleProperty().bind(root.widthProperty().greaterThanOrEqualTo(460));
        position.visibleProperty().bind(root.widthProperty().greaterThanOrEqualTo(570));
        table.getColumns().add(reference);
        table.getColumns().add(position);
        table.getColumns().add(column("处理状态", 127, 84, ImpactTab::badge, i -> state(i.state())));
        table.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2 && selected() != null) open(View.TRACE, selected().output());
        });
        table.getSelectionModel().selectedItemProperty().addListener((p, old, next) -> {
            if (!displaying) show(next);
        });
        reason.setPromptText("填写本次复核的理由");
        reason.setAccessibleText("复核理由");
        reason.setMinWidth(70);
        HBox.setHgrow(reason, Priority.ALWAYS);
        submit.getStyleClass().add("primary");
        paths.setId("issue-paths");
        paths.getStyleClass().add("evidence-paths");
        paths.setPlaceholder(text("没有可展开的传播路径", "muted"));
        paths.setCellFactory(view -> new ListCell<>() {
            @Override protected void updateItem(Trace trace, boolean empty) {
                super.updateItem(trace, empty);
                setText(null);
                setGraphic(empty || trace == null ? null : fitRow(paths, pathRow(trace)));
                setTooltip(empty || trace == null ? null : new Tooltip(path(trace, Direction.INPUTS)));
            }
        });
        decision.setPromptText("选择处理方式");
        decision.setAccessibleText("复核决定");
        decision.setPrefWidth(160);
        decision.setOnAction(event -> {
            if (decision.getSelectionModel().getSelectedIndex() < 0) return;
            pathStatus = switch (decision.getSelectionModel().getSelectedIndex()) {
                case 0 -> "仅保留这次变更的引用版本，其他问题仍需分别处理";
                case 1 -> "暂缓后，该项仍会出现在待处理变更中";
                case 2 -> "标记为待更新，稍后手动修改资产";
                default -> "标记为待更新，确认本项不会直接发起生成";
            };
            status();
        });
        history.setMaxWidth(Double.MAX_VALUE);
        choices.getStyleClass().add("issue-review");
        controls.setSpacing(4);
        controls.setMinWidth(Region.USE_PREF_SIZE);
        compact(950, trace, source, nextPath);
        compact(710, recheck, highlight);
        Ui.describe(submit, "确认本项");
        compact(410, submit);
        summary.visibleProperty().bind(position.visibleProperty().not().and(controls.visibleProperty()));
        for (var node : List.of(controls, choices, history, nextPath, recheck, highlight, summary)) {
            node.managedProperty().bind(node.visibleProperty());
        }
        var title = line(basis, Ui.spacer(), controls);
        title.getStyleClass().add("evidence-detail-bar");
        var details = new VBox(title, summary, paths, history, choices);
        VBox.setVgrow(paths, Priority.ALWAYS);
        details.setMinHeight(188);
        table.setMinHeight(100);
        var split = new SplitPane(table, details);
        split.getStyleClass().add("evidence-split");
        split.setOrientation(Orientation.VERTICAL);
        split.setDividerPositions(.55);
        root.setCenter(split);
        show(null);
    }

    private static Label cause(Issue issue) {
        var label = text(kind(issue.kind()), issue.kind() == IssueKind.CHANGED ? "issue-change" : "issue-danger");
        label.setGraphic(switch (issue.kind()) {
            case CHANGED -> Icon.HISTORY.node();
            case DISABLED -> Icon.CLOSE.node();
            case BROKEN -> Icon.WARNING.node();
        });
        return label;
    }

    private static String positions(Issue issue) {
        return issue.positions().stream().map(EvidenceViews::position).collect(Collectors.joining("、"));
    }

    private String description(Issue issue) {
        return switch (issue.kind()) {
            case CHANGED -> name(issue.actual()) + "  已更新至  " + name(issue.target());
            case DISABLED -> name(issue.actual()) + "  已停用";
            case BROKEN -> name(issue.actual()) + "  无法读取";
        };
    }

    private Node reference(Issue issue) {
        var from = asset(issue.actual());
        if (issue.target() == null) return from;
        var target = labels.get(issue.target());
        var after = text(target == null ? "缺失" : "V" + target.number(), "issue-change");
        after.setMinWidth(Region.USE_PREF_SIZE);
        return line(from, Icon.ARROW.node(14), after);
    }

    private static Label badge(Issue issue) {
        var label = text(state(issue.state()), switch (issue.state()) {
            case OPEN -> "issue-open";
            case KEPT, RESOLVED -> "issue-done";
            case DEFERRED -> "muted";
            case TO_UPDATE -> "issue-change";
        });
        label.setGraphic(switch (issue.state()) {
            case OPEN -> Icon.EYE.node();
            case KEPT, RESOLVED -> Icon.CHECK.node();
            case DEFERRED -> Icon.CLOCK.node();
            case TO_UPDATE -> Icon.EDIT.node();
        });
        return label;
    }

    private HBox pathRow(Trace trace) {
        var edges = trace.path();
        var label = text(edges.size() == 1 ? "直接" : "间接", "edge-number");
        if (edges.isEmpty()) return line(label, text("原件", "muted"));
        var row = line(label, assetLink(edges.getFirst().output()));
        if (edges.size() > 2) {
            var inspect = Ui.describe(new Button(edges.size() + " 层引用", Icon.MORE.node()), "查看各层引用位置");
            inspect.getStyleClass().add("flat");
            inspect.setOnAction(e -> {
                var menu = new ContextMenu();
                for (var edge : edges) {
                    var step = new MenuItem(EvidenceViews.position(edge.link().position()) + "  /  " + name(edge.link().input()),
                            icon(edge.link().input()).node());
                    step.setOnAction(event -> open(View.TRACE, edge.link().input()));
                    menu.getItems().add(step);
                }
                menu.show(inspect, Side.BOTTOM, 0, 0);
            });
            row.getChildren().addAll(inspect, Icon.ARROW.node(), assetLink(edges.getLast().link().input()));
        } else {
            for (var edge : edges) {
                var position = text(EvidenceViews.position(edge.link().position()), "edge-position");
                row.getChildren().addAll(position, Icon.ARROW.node(14), assetLink(edge.link().input()));
            }
        }
        return row;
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
            table.setPlaceholder(text("正在查询…", "muted"));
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
            more.setText("加载更多");
            listStatus = "";
            batch.items().forEach(i -> loaded.addAll(i.causes()));
            display();
            status();
        }, code -> {
            more.setText(list.stale() ? "重新加载清单" : "重试清单");
            listStatus = "清单读取失败。" + Feedback.describe(code);
            table.setPlaceholder(text(listStatus, "issue-danger"));
            status();
        });
    }

    private void display() {
        int index = filter.getSelectionModel().getSelectedIndex();
        var items = loaded.stream().filter(i -> index == 0 || kind(i.kind()).equals(filter.getValue())).toList();
        var count = items.stream().map(Issue::output).distinct().count();
        if (exact != null) {
            host.title(this, name(exact) + " · 复核");
            heading.setText(name(exact));
            heading.setGraphic(icon(exact).node());
            heading.setTooltip(new Tooltip(name(exact) + "  ·  复核记录"));
        }
        totals.setText((list.more() ? "已加载 " : "") + count + " 份成稿  /  " + items.size() + " 个原因");
        table.setPlaceholder(text("当前范围内没有匹配的问题", "muted"));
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
        controls.setVisible(issue != null);
        paths.getItems().clear();
        choices.setVisible(false);
        history.setVisible(false);
        history.setText("");
        history.setTooltip(null);
        if (issue == null) {
            basis.setGraphic(null);
            basis.setTooltip(null);
            basis.setText("选择一条记录查看影响");
            paths.setPlaceholder(text("未选择问题", "muted"));
            return;
        }
        focused = issue.id();
        reason.setText(notes.getOrDefault(focused, ""));
        var caption = labels.get(issue.output());
        decision.getItems().setAll("保留实际用版", "暂缓处理", "标记手动改稿");
        if (caption != null && caption.kind() == Kind.FRAME) decision.getItems().add("标记重新生成");
        decision.getSelectionModel().clearSelection();
        choices.setVisible(issue.kind() == IssueKind.CHANGED && issue.state() != IssueState.RESOLVED
                && issue.state() != IssueState.KEPT);
        deliveryChanged(deliveryBusy());
        highlight.setVisible(issue.state() != IssueState.RESOLVED);
        recheck.setVisible(issue.state() != IssueState.RESOLVED);
        basis.setText(name(issue.output()) + "   /   " + kind(issue.kind()));
        basis.setGraphic(icon(issue.output()).node());
        summary.setText(description(issue) + "  ·  " + positions(issue));
        basis.setTooltip(new Tooltip(summary.getText() + "  /  修订 " + issue.revision()));
        summary.setTooltip(new Tooltip(summary.getText()));
        if (!issue.history().isEmpty()) {
            history.setVisible(true);
            history.setGraphic(Icon.HISTORY.node(14));
            history.setText("最近记录    " + issue.history().getLast().reason());
            history.setTooltip(new Tooltip(issue.history().stream().map(r -> r.time() + "   " + state(r.state())
                    + "   " + r.reason()).collect(Collectors.joining("\n"))));
        }
        loadPaths(true);
    }

    private void loadPaths(boolean reset) {
        Issue issue = detail;
        if (issue == null) return;
        reset |= pathPages.stale();
        if (reset) paths.getItems().clear();
        nextPath.setVisible(true);
        pathStatus = "正在读取传播路径…";
        paths.setPlaceholder(new Label(pathStatus));
        status();
        pathPages.read(reset, window -> runtime.dependencies().paths(window, issue.id()), EvidenceTab::references,
                (batch, names) -> {
                    if (detail != issue) return;
                    labels.putAll(names);
                    nextPath.setText("更多路径");
                    nextPath.setVisible(pathPages.more());
                    paths.setPlaceholder(text("没有可展开的传播路径", "muted"));
                    paths.getItems().addAll(batch.items());
                    pathStatus = switch (issue.kind()) {
                        case DISABLED -> "请重新启用来源或通过改稿解除引用，再重新核实";
                        case BROKEN -> "请恢复原件或修正错误引用，再重新核实";
                        case CHANGED -> "仅处理选中的变更，引用版本保持不变";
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

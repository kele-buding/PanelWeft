package org.panelweft.app;

import java.util.*;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

final class TraceTab extends EvidenceTab {
    private final ObservableList<Trace> loaded = FXCollections.observableArrayList();
    private final FilteredList<Trace> visible = new FilteredList<>(loaded);
    private final TableView<Trace> paths = new TableView<>(visible);
    private final ComboBox<TraceScope> scope = new ComboBox<>();
    private final ListView<Edge> steps = new ListView<>();
    private final Label facts = text("", "muted");
    private final Label version = text("", "badge");
    private final Label count = text("", "muted");
    private final Label selected = text("路径详情", "tool-title");
    private final Button more = flat("加载更多", Icon.MORE, () -> read(false));
    private final Button correct = flat("更正误记…", Icon.EDIT, this::correct);
    private final Button locate = flat("依赖追溯", Icon.STACK, this::locate);
    private final Label message = text("选择一个资产查看依赖关系", "muted");
    private final Button retry = Ui.button("重试", Icon.REFRESH, this::refresh);
    private final VBox detailPane = new VBox();
    private final SplitPane split = new SplitPane();
    private final HBox tools = line();
    private Direction direction = Direction.INPUTS;
    private final EvidenceRead details = new EvidenceRead(session, runtime::session, Platform::runLater);
    private final EvidencePages<Trace> pages = new EvidencePages<>(this, more::setDisable);
    private double divider = .64;
    private Detail detail;
    private CorrectionPane editor;

    TraceTab(ProjectRuntime runtime, FxWorkbench host, Location target) {
        super(runtime, host, target);
        heading.setMinWidth(0);
        var graph = flat("查看依赖图", Icon.GRAPH, () -> host.graph(exact, null));
        var impact = flat("影响记录", Icon.HISTORY, () -> open(View.IMPACT, exact));
        var edit = flat("打开资产", Icon.FILE, () ->
                open(detail != null && detail.kind() == Kind.PAGE ? View.PAGE : View.EDIT, exact));
        var history = flat("版本历史", Icon.HISTORY, () -> open(View.HISTORY, exact));
        var identity = line(heading, version, facts, Ui.spacer(), edit, history, impact, graph);
        identity.getStyleClass().add("evidence-identity");
        compact(890, edit, history, impact, graph);
        compact(640, correct, more);

        var upstream = Ui.describe(new ToggleButton("上游来源", Icon.UP.node()), "上游来源");
        var downstream = Ui.describe(new ToggleButton("下游使用", Icon.DOWN.node()), "下游使用");
        upstream.setId("trace-upstream");
        downstream.setId("trace-downstream");
        compact(450, upstream, downstream);
        var directions = new ToggleGroup();
        directions.getToggles().addAll(upstream, downstream);
        directions.selectToggle(upstream);
        directions.selectedToggleProperty().addListener((p, previous, next) -> {
            if (next == null) {
                directions.selectToggle(previous);
                return;
            }
            var requested = next == upstream ? Direction.INPUTS : Direction.USERS;
            if (requested == direction) return;
            direction = requested;
            if (detail != null) read(true);
        });
        var switcher = new HBox(upstream, downstream);
        switcher.getStyleClass().add("evidence-directions");
        scope.setId("trace-scope");
        scope.setAccessibleText("按关系层级筛选已加载的路径");
        scope.setPrefWidth(103);
        scope.getItems().setAll(TraceScope.values());
        scope.getSelectionModel().selectFirst();
        scope.setOnAction(e -> {
            if (scope.getValue() == null) return;
            visible.setPredicate(scope.getValue()::matches);
            if (!scope.isDisabled()) display();
        });
        tools.getStyleClass().add("toolbar");
        tools.getChildren().addAll(switcher, scope, count, Ui.spacer(), more, correct,
                Ui.icon(Icon.REFRESH, "刷新依赖追溯", this::refresh));
        tools.managedProperty().bind(tools.visibleProperty());
        root.setTop(new VBox(identity, tools));

        message.setId("trace-message");
        message.setWrapText(true);
        retry.setId("trace-retry");
        retry.setVisible(false);
        retry.managedProperty().bind(retry.visibleProperty());
        var empty = new VBox(8, message, retry);
        empty.setAlignment(Pos.CENTER);
        paths.setPlaceholder(empty);
        paths.setId("trace-paths");
        paths.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        paths.getStyleClass().add("evidence-table");
        var targetColumn = column("来源资产", 240, 104, (Trace row) -> asset(endpoint(row)), row -> name(endpoint(row)));
        var versionColumn = column("当前版本", 172, 80, (Trace row) -> {
            var edge = row.path().getLast();
            if (direction == Direction.USERS) return text(name(edge.link().input()));
            boolean changed = !edge.link().input().equals(edge.currentInput());
            return text(name(edge.currentInput()), changed ? "issue-change" : "muted");
        }, row -> name(direction == Direction.INPUTS ? row.path().getLast().currentInput()
                : row.path().getLast().link().input()));
        versionColumn.visibleProperty().bind(root.widthProperty().greaterThanOrEqualTo(620));
        directions.selectedToggleProperty().addListener((p, previous, next) -> {
            targetColumn.setText(direction == Direction.INPUTS ? "来源资产" : "使用此版的资产");
            versionColumn.setText(direction == Direction.INPUTS ? "当前版本" : "引用版本");
        });
        paths.getColumns().add(targetColumn);
        paths.getColumns().add(column("关系", 104, 75, trace -> text(level(trace), "muted"), TraceTab::level));
        var positionColumn = column("用途与位置", 208, 88, trace -> text(position(trace)), TraceTab::position);
        positionColumn.visibleProperty().bind(root.widthProperty().greaterThanOrEqualTo(396));
        paths.getColumns().add(positionColumn);
        paths.getColumns().add(versionColumn);
        paths.getColumns().add(column("状态", 96, 76, trace -> {
            var label = text(state(trace), trace.broken() ? "issue-danger" : "muted");
            if (trace.broken()) label.setGraphic(Icon.WARNING.node());
            return label;
        }, TraceTab::state));
        paths.getSelectionModel().selectedItemProperty().addListener((p, previous, trace) -> show(trace));
        paths.setOnMouseClicked(e -> { if (e.getClickCount() == 2) locate(); });
        paths.setOnKeyPressed(e -> { if (e.getCode() == javafx.scene.input.KeyCode.ENTER) locate(); });

        var bar = line(selected, Ui.spacer(), locate);
        locate.setId("trace-open");
        bar.getStyleClass().add("evidence-detail-bar");
        steps.setPlaceholder(text("选择一条关系查看引用位置", "muted"));
        steps.getStyleClass().add("evidence-paths");
        steps.setCellFactory(ignored -> new ListCell<>() {
            @Override protected void updateItem(Edge edge, boolean empty) {
                super.updateItem(edge, empty);
                setText(null);
                if (empty || edge == null) {
                    setGraphic(null);
                    setTooltip(null);
                    return;
                }
                var position = text(EvidenceViews.position(edge.link().position()), "edge-position");
                var row = line(text(String.valueOf(getIndex() + 1), "edge-number"), assetLink(edge.output()),
                        position, Icon.ARROW.node(), assetLink(edge.link().input()), Ui.spacer(),
                        text(usage(edge.link().use()), "muted"));
                var actual = edge.link().input();
                if (!actual.equals(edge.currentInput())) {
                    row.getChildren().add(text(edge.currentNumber() == null ? "当前版缺失" :
                            "当前 V" + edge.currentNumber(), "issue-change"));
                }
                setGraphic(fitRow(steps, row));
                setTooltip(new Tooltip(name(edge.output()) + "  ·  " + position.getText() + "  /  " + name(actual)
                        + (edge.link().note() == null ? "" : "\n" + edge.link().note())));
            }
        });
        detailPane.setId("trace-detail");
        detailPane.getChildren().addAll(bar, steps);
        VBox.setVgrow(steps, Priority.ALWAYS);
        detailPane.setMinHeight(96);
        paths.setMinHeight(100);
        split.setOrientation(Orientation.VERTICAL);
        split.getStyleClass().add("evidence-split");
        split.getItems().add(paths);
        root.setCenter(split);
        show(null);
    }

    private Ref endpoint(Trace row) {
        var edge = row.path().getLast();
        return direction == Direction.INPUTS ? edge.link().input() : edge.output();
    }

    private static String level(Trace row) {
        return row.path().size() == 1 ? "直接" : "间接 · " + row.path().size() + " 层";
    }

    private static String position(Trace row) {
        var link = row.path().getLast().link();
        return usage(link.use()) + "  /  " + EvidenceViews.position(link.position());
    }

    private static String state(Trace row) {
        if (row.broken()) return "不可读";
        return row.path().getLast().inUse() ? "在用" : "历史";
    }

    private void show(Trace row) {
        locate.setDisable(row == null);
        steps.getItems().clear();
        selected.setMinWidth(0);
        selected.setText(row == null ? "路径详情" : "引用路径   /   " + name(endpoint(row)));
        if (row != null) {
            steps.getItems().setAll(direction == Direction.INPUTS ? row.path() : row.path().reversed());
            steps.scrollTo(0);
        }
    }

    private void locate() {
        var row = paths.getSelectionModel().getSelectedItem();
        if (row != null) open(View.TRACE, endpoint(row));
    }

    @Override void refresh() {
        if (editor != null) return;
        correct.setDisable(true);
        detail = null;
        pages.clear();
        clearPaths();
        if (exact == null) {
            notice("选择一个资产查看依赖关系", false);
            return;
        }
        notice("正在读取资产…", false);
        details.start(query -> runtime.queries().detail(query, exact), result -> {
            detail = result;
            var info = result.info();
            heading.setGraphic(Icon.kind(result.kind()).node(18));
            heading.setText(result.name());
            heading.setTooltip(new Tooltip(result.name()));
            version.setText("V" + info.versionNumber());
            host.title(this, result.name() + " V" + info.versionNumber() + " · 追溯");
            facts.setText(EvidenceViews.kind(result.kind()) + "  /  当前 V" + info.currentVersionNumber()
                    + "  /  更正 " + result.corrections().size() + " 次");
            facts.setTooltip(new Tooltip("引用修订 " + result.linkRevision()));
            correct.setDisable(result.kind() == Kind.PAGE || result.generation() != null);
            read(true);
        }, this::failed);
    }

    private void hidePath() {
        if (split.getItems().contains(detailPane)) {
            divider = split.getDividerPositions()[0];
            split.getItems().remove(detailPane);
        }
        show(null);
        paths.getSelectionModel().clearSelection();
    }

    private void clearPaths() {
        hidePath();
        loaded.clear();
        labels.clear();
        scope.setDisable(true);
        count.setText("");
    }

    private void notice(String value, boolean error) {
        message.setText(value);
        ActivityBar.mark(message, "issue-danger", error);
        retry.setVisible(error);
        if (!deliveryBusy()) status.setText(value);
    }

    private void failed(Code code) {
        if (detail != null) {
            String action = pages.stale() ? "重新加载路径" : "重试路径";
            more.setText(action);
            Ui.describe(more, action);
        } else {
            facts.setText("");
            facts.setTooltip(null);
        }
        notice(TraceScope.failure(code), true);
    }

    private void read(boolean reset) {
        reset |= pages.stale();
        if (reset) clearPaths();
        scope.setDisable(true);
        notice("正在查询依赖关系…", false);
        pages.read(reset, window -> runtime.dependencies().trace(window, exact, direction), EvidenceTab::references,
                (batch, names) -> {
                    labels.putAll(names);
                    more.setText("加载更多");
                    Ui.describe(more, more.getText());
                    loaded.addAll(batch.items());
                    scope.setDisable(false);
                    display();
                }, this::failed);
    }

    private void display() {
        count.setText((pages.more() ? "已加载 " : "") + visible.size() + " 条路径");
        if (visible.isEmpty()) {
            hidePath();
            notice(scope.getValue().empty(direction, pages.more()), false);
            return;
        }
        if (!split.getItems().contains(detailPane)) {
            split.getItems().add(detailPane);
            split.setDividerPositions(divider);
        }
        var selection = paths.getSelectionModel();
        if (selection.isEmpty()) {
            var focus = location().position() != null ? location().position().name() : location().linkPosition();
            visible.stream().filter(t -> t.path().stream().anyMatch(e -> e.link().position().equals(focus)))
                    .findFirst().ifPresentOrElse(selection::select, selection::selectFirst);
        }
        long direct = visible.stream().filter(TraceScope.DIRECT::matches).count();
        long broken = visible.stream().filter(Trace::broken).count();
        if (!deliveryBusy()) status.setText("直接 " + direct + " 条    /    间接 " + (visible.size() - direct) + " 条"
                + (broken == 0 ? "" : "    /    不可读 " + broken + " 条"));
    }

    @Override public void close() {
        details.invalidate();
        pages.clear();
        if (editor != null) editor.dispose();
        super.close();
    }

    private void correct() {
        if (detail == null || editor != null || dirty()) return;
        editor = new CorrectionPane(this, detail);
        var scroll = new ScrollPane(editor);
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        scroll.getStyleClass().add("correction-scroll");
        tools.setVisible(false);
        root.setCenter(scroll);
    }

    void finishCorrection() {
        root.setCenter(split);
        tools.setVisible(true);
        editor = null;
        refresh();
    }

    @Override public boolean dirty() { return super.dirty() || editor != null; }
}

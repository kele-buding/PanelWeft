package org.panelweft.app;

import java.util.*;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.MouseEvent;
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
    private final Label state = Ui.badge("", "danger");
    private final Label count = text("", "muted");
    private final Label selected = text("路径详情", "tool-title");
    private final Button more = flat("加载更多", Icon.MORE, () -> read(false));
    private final Button correct = flat("更正引用记录…", Icon.EDIT, this::correct);
    private final Button locate = flat("追溯所选资产", Icon.STACK, this::locate);
    private final Button editSelection = flat("打开所选资产", Icon.FILE, this::openSelected);
    private final Button expand = flat("展开引用路径", Icon.EXPAND, () -> collapse(false));
    private final Button alternate = new Button();
    private final Label message = text("选择一个资产查看依赖关系", "muted");
    private final Button retry = Ui.button("重试", Icon.REFRESH, this::refresh);
    private final VBox detailPane = new VBox();
    private final SplitPane split = new SplitPane();
    private final VBox content = new VBox(split, expand);
    private final HBox tools = line();
    private Direction direction = Direction.INPUTS;
    private final EvidenceRead details = new EvidenceRead(session, runtime::session, Platform::runLater);
    private final EvidencePages<Trace> pages = new EvidencePages<>(this, more::setDisable);
    private final EvidenceRead assetState = new EvidenceRead(session, runtime::session, Platform::runLater);
    private final Subscription changes;
    private boolean collapsed, dragging;
    private double preferredHeight;
    private Trace previousPath;
    private Detail detail;
    private CorrectionPane editor;

    TraceTab(ProjectRuntime runtime, FxWorkbench host, Location target) {
        super(runtime, host, target);
        heading.setMinWidth(0);
        var graph = flat("查看依赖图", Icon.GRAPH, () -> host.graph(exact, null));
        var impact = flat("影响记录", Icon.REVIEW, () -> open(View.IMPACT, exact));
        var edit = flat("打开资产", Icon.FILE, () -> openAsset(exact, detail == null ? null : detail.kind()));
        var history = flat("版本历史", Icon.HISTORY, () -> open(View.HISTORY, exact));
        edit.setId("trace-asset");
        state.setId("trace-asset-state");
        state.visibleProperty().bind(state.textProperty().isNotEmpty());
        state.managedProperty().bind(state.visibleProperty());
        state.setMinWidth(Region.USE_PREF_SIZE);
        version.setMinWidth(Region.USE_PREF_SIZE);
        facts.visibleProperty().bind(root.widthProperty().greaterThanOrEqualTo(710));
        facts.managedProperty().bind(facts.visibleProperty());
        Ui.describe(correct, "更正当前资产此版本的引用记录");
        var identity = Ui.row(5, heading, version, state, facts, Ui.spacer(), edit, history, impact, graph, correct);
        identity.getStyleClass().addAll("evidence-identity", "trace-identity");
        compact(885, history, impact);
        compact(835, edit, graph);
        compact(650, correct, more);
        more.managedProperty().bind(more.visibleProperty());
        count.visibleProperty().bind(root.widthProperty().greaterThanOrEqualTo(495));
        count.managedProperty().bind(count.visibleProperty());

        var upstream = Ui.describe(new ToggleButton("上游来源", Icon.UP.node()), "上游来源 · 此版本使用了什么");
        var downstream = Ui.describe(new ToggleButton("下游使用", Icon.DOWN.node()), "下游使用 · 哪些资产使用了此版本");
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
            previousPath = null;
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
        tools.getChildren().addAll(switcher, scope, count, Ui.spacer(), more,
                Ui.icon(Icon.REFRESH, "刷新依赖追溯", this::refresh));
        tools.managedProperty().bind(tools.visibleProperty());
        root.setTop(new VBox(identity, tools));

        message.setId("trace-message");
        message.setWrapText(true);
        retry.setId("trace-retry");
        retry.setVisible(false);
        retry.managedProperty().bind(retry.visibleProperty());
        alternate.setId("trace-alternate");
        alternate.managedProperty().bind(alternate.visibleProperty());
        alternate.setOnAction(e -> {
            if (scope.getValue() != TraceScope.ALL) scope.getSelectionModel().selectFirst();
            else if (direction == Direction.INPUTS) downstream.fire();
            else upstream.fire();
        });
        var empty = new VBox(10, message, retry, alternate);
        empty.setAlignment(Pos.CENTER);
        paths.setPlaceholder(empty);
        paths.setId("trace-paths");
        paths.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        paths.getStyleClass().add("evidence-table");
        var targetColumn = column("来源资产", 240, 112, (Trace row) -> asset(endpoint(row)), row -> name(endpoint(row)));
        var versionColumn = column("当前版本", 190, 124, (Trace row) -> {
            var edge = row.path().getLast();
            if (direction == Direction.USERS) return text(name(edge.link().input()));
            boolean changed = !edge.link().input().equals(edge.currentInput());
            return text(name(edge.currentInput()), changed ? "issue-change" : "muted");
        }, row -> name(direction == Direction.INPUTS ? row.path().getLast().currentInput()
                : row.path().getLast().link().input()));
        versionColumn.visibleProperty().bind(root.widthProperty().greaterThanOrEqualTo(690));
        directions.selectedToggleProperty().addListener((p, previous, next) -> {
            targetColumn.setText(direction == Direction.INPUTS ? "来源资产" : "使用此版的资产");
            versionColumn.setText(direction == Direction.INPUTS ? "当前版本" : "该步引用版本");
        });
        paths.getColumns().add(targetColumn);
        paths.getColumns().add(column("关系", 112, 95, trace -> text(level(trace), "muted"), TraceTab::level));
        var positionColumn = column("用途与位置", 160, 100, trace -> text(position(trace)), TraceTab::position);
        positionColumn.visibleProperty().bind(root.widthProperty().greaterThanOrEqualTo(460));
        paths.getColumns().add(positionColumn);
        paths.getColumns().add(versionColumn);
        paths.getColumns().add(column("引用状态", 118, 94, trace -> {
            var label = text(TraceScope.status(trace), trace.broken() ? "issue-danger" : "muted");
            if (trace.broken()) label.setGraphic(Icon.WARNING.node());
            return label;
        }, TraceScope::status));
        paths.getSelectionModel().selectedItemProperty().addListener((p, previous, trace) -> show(trace));
        paths.setOnMouseClicked(e -> { if (e.getClickCount() == 2) locate(); });
        paths.setOnKeyPressed(e -> { if (e.getCode() == javafx.scene.input.KeyCode.ENTER) locate(); });

        var fold = Ui.icon(Icon.COLLAPSE, "收起引用路径", () -> collapse(true));
        fold.setId("trace-fold");
        var bar = line(fold, selected, Ui.spacer(), editSelection, locate);
        locate.setId("trace-open");
        editSelection.setId("trace-edit-selected");
        compact(555, editSelection, locate);
        expand.setId("trace-expand");
        expand.getStyleClass().add("evidence-detail-bar");
        expand.setAlignment(Pos.CENTER_LEFT);
        expand.setMaxWidth(Double.MAX_VALUE);
        expand.managedProperty().bind(expand.visibleProperty());
        bar.getStyleClass().add("evidence-detail-bar");
        steps.setPlaceholder(text("选择一条关系查看引用位置", "muted"));
        steps.getStyleClass().add("evidence-paths");
        steps.setFixedCellSize(60);
        steps.setMinSize(0, 0);
        steps.setCellFactory(ignored -> new ListCell<>() {
            @Override protected void updateItem(Edge edge, boolean empty) {
                super.updateItem(edge, empty);
                setText(null);
                if (empty || edge == null) {
                    setGraphic(null);
                    setTooltip(null);
                    return;
                }
                var actual = edge.link().input();
                var position = EvidenceViews.position(edge.link().position());
                var slot = pageSlot(edge);
                var meta = text(usage(edge.link().use()) + (slot == null ? " · " + position : ""), "muted");
                var details = line(meta);
                if (slot != null) details.getChildren().add(slotLink(slot));
                if (!actual.equals(edge.currentInput())) {
                    details.getChildren().add(text(edge.currentNumber() == null ? "当前版缺失" :
                            "当前 V" + edge.currentNumber(), "issue-change"));
                }
                if (edge.access() != Access.AVAILABLE) {
                    details.getChildren().add(text(VersionTab.access(edge.access()),
                            edge.access() == Access.UNCHECKED ? "issue-change" : "issue-danger"));
                }
                var verb = text("引用了", "muted");
                verb.setMinWidth(Region.USE_PREF_SIZE);
                var reference = line(assetLink(edge.output()), verb, assetLink(actual));
                var block = new VBox(1, reference, details);
                block.setMinWidth(0);
                var row = line(text(String.valueOf(getIndex() + 1), "edge-number"), block);
                setGraphic(fitRow(steps, row));
                var description = name(edge.output()) + " 在「" + position + "」引用了 " + name(actual);
                setAccessibleText(description);
                setTooltip(new Tooltip(description + (edge.link().note() == null ? "" : "\n" + edge.link().note())));
            }
        });
        detailPane.setId("trace-detail");
        detailPane.getChildren().addAll(bar, steps);
        VBox.setVgrow(steps, Priority.ALWAYS);
        detailPane.setMinSize(0, 86);
        paths.setMinSize(0, 62);
        split.setOrientation(Orientation.VERTICAL);
        split.getStyleClass().add("trace-split");
        split.setMinSize(0, 0);
        split.getItems().add(paths);
        split.heightProperty().addListener((p, before, after) -> positionDetail());
        split.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            for (Node n = e.getPickResult().getIntersectedNode(); n != null && n != split; n = n.getParent()) {
                if (n.getParent() == split && n.getStyleClass().contains("split-pane-divider")) dragging = true;
            }
        });
        split.addEventFilter(MouseEvent.MOUSE_RELEASED, e -> {
            if (dragging && !split.getDividers().isEmpty()) {
                preferredHeight = (1 - split.getDividerPositions()[0]) * split.getHeight();
            }
            dragging = false;
        });
        VBox.setVgrow(split, Priority.ALWAYS);
        root.setCenter(content);
        var footer = root.getBottom();
        footer.visibleProperty().bind(Bindings.isNotEmpty(visible).or(deliveryBusyProperty())
                .or(tools.visibleProperty().not()));
        footer.managedProperty().bind(footer.visibleProperty());
        show(null);
        changes = TraceChanges.observe(this);
    }

    private void collapse(boolean value) {
        collapsed = value;
        show(paths.getSelectionModel().getSelectedItem());
    }

    private void positionDetail() {
        if (dragging || split.getDividers().isEmpty() || split.getHeight() <= 0) return;
        double desired = preferredHeight > 0 ? preferredHeight
                : Math.min(48 + steps.getFixedCellSize() * steps.getItems().size(), split.getHeight() * .52);
        split.setDividerPosition(0, Math.max(0, 1 - desired / split.getHeight()));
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

    private void show(Trace row) {
        locate.setDisable(row == null);
        editSelection.setDisable(row == null || !labels.containsKey(endpoint(row)));
        steps.getItems().clear();
        expand.setVisible(row != null && collapsed);
        if (row == null || collapsed) {
            split.getItems().remove(detailPane);
            return;
        }
        selected.setText("引用路径   /   " + name(endpoint(row)));
        selected.setTooltip(new Tooltip(selected.getText()));
        steps.getItems().setAll(direction == Direction.INPUTS ? row.path() : row.path().reversed());
        steps.scrollTo(0);
        if (!split.getItems().contains(detailPane)) split.getItems().add(detailPane);
        positionDetail();
    }

    private void openSelected() {
        var row = paths.getSelectionModel().getSelectedItem();
        if (row == null) return;
        var ref = endpoint(row);
        var caption = labels.get(ref);
        if (caption != null) openAsset(ref, caption.kind());
    }

    private void openAsset(Ref ref, Kind kind) {
        var row = paths.getSelectionModel().getSelectedItem();
        if (kind == Kind.PAGE && row != null) {
            for (var edge : row.path()) {
                var slot = pageSlot(edge);
                if (slot != null && ref.equals(slot.exact())) {
                    openSlot(slot);
                    return;
                }
            }
        }
        open(kind == Kind.PAGE ? View.PAGE : View.EDIT, ref);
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
        previousPath = paths.getSelectionModel().getSelectedItem();
        clearPaths();
        if (exact == null) {
            notice("选择一个资产查看依赖关系", false);
            return;
        }
        notice("正在读取资产…", false);
        state.setText("");
        assetState.start(q -> runtime.display().captions(q, Set.of(exact)), result -> {
            var caption = result.get(exact);
            if (caption == null) state.setText("状态待核实");
            else state.setText(caption.active() ? "" : "已停用");
        }, error -> state.setText("状态待核实"));
        details.start(query -> runtime.queries().detail(query, exact), result -> {
            detail = result;
            var info = result.info();
            heading.setGraphic(Icon.kind(result.kind()).node(18));
            heading.setText(result.name());
            heading.setTooltip(new Tooltip(result.name()));
            boolean historical = !info.ref().equals(info.current());
            version.setText("V" + info.versionNumber() + (historical ? " · 历史版本" : ""));
            ActivityBar.mark(version, "warning", historical);
            version.setTooltip(new Tooltip("当前版本 V" + info.currentVersionNumber()));
            host.title(this, result.name() + " V" + info.versionNumber() + " · 追溯");
            facts.setText(EvidenceViews.kind(result.kind()) + (historical ? " · 当前 V" + info.currentVersionNumber() : "")
                    + (result.corrections().isEmpty() ? "" : " · 更正 " + result.corrections().size() + " 次"));
            correct.setDisable(result.kind() == Kind.PAGE || result.generation() != null);
            read(true);
        }, this::failed);
    }

    private void hidePath() {
        show(null);
        paths.getSelectionModel().clearSelection();
    }

    private void clearPaths() {
        hidePath();
        loaded.clear();
        labels.clear();
        scope.setDisable(true);
        count.setText("");
        more.setVisible(false);
    }

    private void notice(String value, boolean error) {
        message.setText(value);
        ActivityBar.mark(message, "issue-danger", error);
        retry.setVisible(error);
        alternate.setVisible(false);
        if (!deliveryBusy()) status.setText(value);
    }

    private void failed(Code code) {
        if (detail != null && !visible.isEmpty()) {
            more.setVisible(true);
            String action = pages.stale() ? "重新加载路径" : "重试路径";
            more.setText(action);
            Ui.describe(more, action);
        } else {
            more.setVisible(false);
            if (detail == null) facts.setText("");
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
        more.setVisible(pages.more());
        count.setText(visible.isEmpty() ? "" : (pages.more() ? "已加载 " : "") + visible.size() + " 条路径");
        if (visible.isEmpty()) {
            hidePath();
            notice(scope.getValue().empty(direction, pages.more()), false);
            alternate.setText(scope.getValue() != TraceScope.ALL ? "清除筛选" :
                    direction == Direction.INPUTS ? "查看下游使用" : "查看上游来源");
            alternate.setVisible(!pages.more() || scope.getValue() != TraceScope.ALL);
            return;
        }
        var selection = paths.getSelectionModel();
        var focus = location().position() != null ? location().position().name() : location().linkPosition();
        if (focus == null && previousPath != null && visible.contains(previousPath)) selection.select(previousPath);
        previousPath = null;
        if (selection.isEmpty()) {
            visible.stream().filter(t -> t.path().stream().anyMatch(e -> e.link().position().equals(focus)))
                    .findFirst().ifPresentOrElse(selection::select, selection::selectFirst);
        }
        long direct = visible.stream().filter(TraceScope.DIRECT::matches).count();
        long broken = visible.stream().filter(Trace::broken).count();
        if (!deliveryBusy()) status.setText("直接 " + direct + " 条    /    间接 " + (visible.size() - direct) + " 条"
                + (broken == 0 ? "" : "    /    不可读 " + broken + " 条"));
    }

    @Override public void close() {
        changes.close();
        assetState.invalidate();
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
        correct.setDisable(true);
        tools.setVisible(false);
        root.setCenter(scroll);
    }

    void finishCorrection() {
        root.setCenter(content);
        tools.setVisible(true);
        editor = null;
        refresh();
    }

    @Override public boolean dirty() { return super.dirty() || editor != null; }
}

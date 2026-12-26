package org.panelweft.app;

import java.util.*;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.core.GraphQuery;
import org.panelweft.ui.*;

/** A read-only presentation of TRACE. All expansion state belongs to this tab. */
final class GraphTab extends EvidenceTab {
    private final GraphQuery graph;
    private final ExecutorService layoutWorker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("dependency-layout").factory());
    private final List<Future<?>> work = new ArrayList<>();
    private final Set<Ref> expanded = new HashSet<>(), collapsed = new HashSet<>();
    private final ComboBox<String> direction = new ComboBox<>();
    private final Spinner<Integer> depth = new Spinner<>(1, 12, 2);
    private final Label scale = StartViews.label("100%", "muted");
    private final Label count = StartViews.label("", "muted");
    private final Label selectedName = StartViews.label("", "node-name");
    private final Label selectedKind = StartViews.label("", "muted");
    private final Label flags = new Label();
    private final Label identity = StartViews.label("", "muted");
    private final ListView<Edge> neighbors = new ListView<>();
    private final Button expand = button("展开相邻", this::expand);
    private final Button collapse = button("收起", this::collapse);
    private final Button more = button("增加上限", this::increase);
    private final Button clear = button("清除高亮", this::clearHighlight);
    private final VBox inspector = new VBox(10);
    private final Label banner = new Label();
    final GraphCanvas canvas = new GraphCanvas(this::select, n -> scale.setText(Math.round(n * 100) + "%"));
    GraphQuery.Scene scene;
    GraphLayout geometry;
    Set<Edge> marked = Set.of();
    long queryNanos, layoutNanos;
    private Issue issue;
    private int generation;
    private int limit = 100;
    private boolean reset = true;
    Ref selected;

    GraphTab(ProjectRuntime runtime, FxWorkbench host, Location location, Issue issue) {
        super(runtime, host, location);
        graph = runtime.graph();
        selected = exact;
        this.issue = issue;
        direction.getItems().setAll("双向关系", "上游来源", "下游使用");
        direction.getSelectionModel().selectFirst();
        direction.setOnAction(event -> restart());
        depth.setPrefWidth(76);
        depth.valueProperty().addListener((p, before, value) -> restart());
        scale.setMinWidth(46);
        var toolbar = new FlowPane(7, 6, direction, new Label("深度"), depth,
                button("−", () -> zoom(.8)), scale, button("＋", () -> zoom(1.25)),
                button("适应窗口", canvas::fit), button("回到中心", () -> {
                    select(exact, false);
                    canvas.center(exact);
                }), button("自动布局", this::restart), button("刷新", this::refresh), more, clear);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        clear.managedProperty().bind(clear.visibleProperty());
        more.managedProperty().bind(more.visibleProperty());
        more.setVisible(false);
        banner.getStyleClass().add("graph-banner");
        banner.managedProperty().bind(banner.visibleProperty());
        banner.setVisible(false);
        var title = new HBox(14, heading, count);
        title.setAlignment(Pos.BASELINE_LEFT);
        heading.setText("资产依赖图");
        root.setTop(new VBox(10, title, toolbar, banner));
        var legend = StartViews.label("取材  →  成稿      ┄  旧版引用      ×  停用      !  直接影响      ↳  间接影响      ✓  已复核", "muted");
        var body = new VBox(8, canvas, legend);
        VBox.setVgrow(canvas, Priority.ALWAYS);
        root.setCenter(body);
        BorderPane.setMargin(body, new Insets(12, 0, 8, 0));
        buildInspector();
    }

    private void buildInspector() {
        inspector.getStyleClass().addAll("tool-panel", "graph-inspector");
        inspector.setPrefWidth(212);
        inspector.setMaxWidth(212);
        selectedName.setWrapText(true);
        flags.setWrapText(true);
        var trace = button("定位到追溯页", () -> open(View.TRACE, selected));
        var recenter = button("以此版本为中心", () -> host.graph(selected, null));
        var impact = button("查看影响与复核", () -> open(View.IMPACT, selected));
        for (var button : List.of(trace, recenter, impact)) button.setMaxWidth(Double.MAX_VALUE);
        neighbors.setPrefWidth(174);
        neighbors.setMinHeight(54);
        neighbors.setPlaceholder(new Label("没有可见连线"));
        neighbors.setCellFactory(v -> new ListCell<>() {
            @Override protected void updateItem(Edge edge, boolean empty) {
                super.updateItem(edge, empty);
                setText(null);
                if (empty) { setGraphic(null); return; }
                var input = edge.output().equals(selected);
                var label = new Label(name(input ? edge.link().input() : edge.output()));
                label.setMaxWidth(148);
                setGraphic(new VBox(4, label, StartViews.label((input ? "上游" : "下游")
                        + " · " + EvidenceViews.position(edge.link().position()), "muted")));
            }
        });
        neighbors.setOnMouseClicked(e -> {
            var edge = neighbors.getSelectionModel().getSelectedItem();
            if (edge == null) return;
            Ref other = edge.output().equals(selected) ? edge.link().input() : edge.output();
            select(other, false);
            canvas.center(other);
        });
        VBox.setVgrow(neighbors, Priority.ALWAYS);
        inspector.getChildren().setAll(StartViews.label("节点详情", "tool-title"), selectedName, selectedKind,
                flags, identity, new HBox(6, expand, collapse), trace, recenter, impact,
                StartViews.label("相邻版本与位置", "section"), neighbors);
        inspector.setDisable(true);
    }

    Node inspector() { return inspector; }

    void focus(Issue issue) {
        this.issue = issue;
        selected = exact;
        if (issue != null) {
            expanded.clear();
            collapsed.clear();
            direction.getSelectionModel().selectFirst();
            reset = true;
        }
    }

    void configure(int directionIndex, int levels, int maxNodes) {
        limit = maxNodes;
        direction.getSelectionModel().select(directionIndex);
        depth.getValueFactory().setValue(levels);
        restart();
    }

    private void increase() {
        limit = Math.min(1000, limit * 5);
        reset = true;
        refresh();
    }

    private void zoom(double factor) {
        canvas.zoomAt(factor, canvas.getWidth() / 2, canvas.getHeight() / 2);
    }

    private void clearHighlight() {
        issue = null;
        refresh();
    }

    void expand() {
        if (!collapsed.remove(selected)) expanded.add(selected);
        refresh();
    }

    void collapse() {
        expanded.remove(selected);
        collapsed.add(selected);
        refresh();
    }

    private void restart() {
        expanded.clear();
        collapsed.clear();
        reset = true;
        refresh();
    }

    private void cancel() {
        generation++;
        for (var future : work) future.cancel(true);
        work.clear();
    }

    boolean ready() { return scene != null && !inspector.isDisabled(); }

    @Override void refresh() {
        cancel();
        int ticket = generation;
        status.setText("正在读取依赖图…");
        inspector.setDisable(true);
        clear.setVisible(issue != null);
        banner.setVisible(false);
        var directions = switch (direction.getSelectionModel().getSelectedIndex()) {
            case 1 -> Set.of(Direction.INPUTS);
            case 2 -> Set.of(Direction.USERS);
            default -> EnumSet.allOf(Direction.class);
        };
        long start = System.nanoTime();
        var request = graph.load(query(), exact, directions, depth.getValue(), expanded, collapsed, limit)
                .toCompletableFuture();
        work.add(request);
        request.whenCompleteAsync((result, error) -> {
            if (!alive() || generation != ticket) return;
            queryNanos = System.nanoTime() - start;
            if (error != null || result.status() != Status.OK) {
                failed(error == null ? result.problem().code() : Code.INTERNAL);
                return;
            }
            var view = result.value();
            if (issue == null) arrange(ticket, view, Set.of());
            else {
                var path = graph.highlight(query(), issue.id(), issue.revision(), view.revision()).toCompletableFuture();
                work.add(path);
                path.whenCompleteAsync((edges, fault) -> {
                    if (!alive() || generation != ticket) return;
                    if (fault != null || edges.status() != Status.OK) {
                        failed(fault == null ? edges.problem().code() : Code.INTERNAL);
                        return;
                    }
                    arrange(ticket, view, edges.value());
                }, Platform::runLater);
            }
        }, Platform::runLater);
    }

    private void arrange(int ticket, GraphQuery.Scene view, Set<Edge> highlight) {
        work.add(layoutWorker.submit(() -> {
            try {
                long start = System.nanoTime();
                var arranged = GraphLayout.compute(exact, view.nodes().keySet(), view.edges());
                long duration = System.nanoTime() - start;
                Platform.runLater(() -> {
                    if (alive() && ticket == generation) {
                        geometry = arranged;
                        layoutNanos = duration;
                        render(view, highlight);
                    }
                });
            } catch (CancellationException ignored) {
                // A newer view superseded this layout.
            } catch (RuntimeException failure) {
                Platform.runLater(() -> { if (alive() && ticket == generation) failed(Code.INTERNAL); });
            }
        }));
    }

    private void failed(Code code) {
        scene = null;
        geometry = null;
        canvas.clear();
        count.setText("加载失败");
        status.setText(Feedback.describe(code) + (issue == null ? "" : "，请在影响清单重新选择问题"));
    }

    private void render(GraphQuery.Scene view, Set<Edge> highlight) {
        scene = view;
        marked = highlight;
        labels.clear();
        view.nodes().forEach((ref, data) -> labels.put(ref, data.caption()));
        if (!view.nodes().containsKey(selected)) selected = exact;
        heading.setText("资产依赖图   /   " + name(exact));
        host.title(this, name(exact) + " · 图谱");
        count.setText(scene.nodes().size() + " 个版本    " + scene.edges().size() + " 处引用");
        more.setVisible(view.truncated() && limit < 1000);
        banner.setVisible(issue != null);
        if (issue != null) {
            long visible = view.edges().stream().filter(highlight::contains).count();
            banner.setText("高亮路径    " + ImpactTab.kind(issue.kind()) + "    ·    " + name(exact)
                    + "    /    显示 " + visible + " 处，共 " + highlight.size() + " 处"
                    + (visible < highlight.size() ? "，可增加深度或展开相邻节点" : ""));
        }
        inspector.setDisable(false);
        canvas.display(view, geometry, selected, highlight, reset);
        reset = false;
        select(selected, false);
    }

    void select(Ref ref, boolean openEditor) {
        if (!ready() || !scene.nodes().containsKey(ref)) return;
        selected = ref;
        var node = scene.nodes().get(ref);
        var data = node.caption();
        selectedName.setText(data.name());
        selectedKind.setText(EvidenceViews.kind(data.kind()) + " · V" + data.number()
                + (data.current() ? " · 当前" : " · 历史"));
        flags.setText(GraphCanvas.state(node));
        identity.setText("版本  " + ref.version().value().toString().substring(0, 8));
        identity.setTooltip(new Tooltip(ref.version().value().toString()));
        expand.setDisable(!node.hasMore() && !collapsed.contains(ref));
        collapse.setDisable(collapsed.contains(ref));
        neighbors.getItems().setAll(scene.edges().stream().filter(e -> e.output().equals(ref)
                || e.link().input().equals(ref)).toList());
        canvas.selected(ref);
        status.setText(scene.truncated() ? "已达 " + limit + " 节点，请缩小深度或切换中心"
                : scene.edges().isEmpty() ? "当前范围没有可见引用"
                : "拖动平移  ·  滚轮缩放  ·  双击打开资产  ·  图谱只读");
        if (openEditor) open(data.kind() == Kind.PAGE ? View.PAGE : View.EDIT, ref);
    }

    @Override public void deactivate() { cancel(); }

    @Override public void close() {
        super.close();
        cancel();
        layoutWorker.shutdownNow();
        canvas.clear();
        neighbors.getItems().clear();
        scene = null;
        geometry = null;
        marked = Set.of();
    }
}

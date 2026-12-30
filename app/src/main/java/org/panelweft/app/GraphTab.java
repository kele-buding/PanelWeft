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
    private final MenuItem more = new MenuItem("增加上限", Icon.PLUS.node());
    private final Button clear = Ui.button("清除高亮", Icon.CLOSE, this::clearHighlight);
    private final CheckMenuItem dots = new CheckMenuItem("显示画布点阵");
    private final GraphDetails inspector = new GraphDetails(this);
    private final GraphStrip pictures = new GraphStrip(this);
    final GraphCanvas canvas = new GraphCanvas(this::select, n -> scale.setText(Math.round(n * 100) + "%"),
            host.thumbnails(), session, host.themes());
    GraphQuery.Scene scene;
    GraphLayout geometry;
    Set<Edge> marked = Set.of();
    long queryNanos, layoutNanos;
    private Issue issue;
    private boolean revealPath, expired;
    UUID planId;
    private Subscription stepEvents;
    private final Subscription changes;

    void plan(UUID id) {
        if (stepEvents != null) stepEvents.close();
        stepEvents = null;
        planId = id;
        if (id != null) stepEvents = runtime.events().subscribe(Optional.of(session),
                Set.of(Topic.STEP_CHANGED, Topic.ISSUES_CHANGED, Topic.CURRENT_CHANGED),
                event -> Platform.runLater(() -> {
                    if (alive() && ready() && id.equals(planId)) inspector.plan(selected);
                }));
        if (ready()) inspector.plan(selected);
    }

    private int generation;
    private int limit = 100;
    private boolean reset = true;
    Ref selected;

    GraphTab(ProjectRuntime runtime, FxWorkbench host, Location location, Issue issue) {
        super(runtime, host, location);
        graph = runtime.graph();
        selected = exact;
        this.issue = issue;
        revealPath = issue != null;
        direction.getItems().setAll("双向关系", "上游来源", "下游使用");
        direction.getSelectionModel().selectFirst();
        direction.setOnAction(event -> restart());
        depth.setPrefWidth(58);
        depth.setAccessibleText("展示深度");
        direction.setAccessibleText("依赖方向");
        direction.setPrefWidth(100);
        depth.valueProperty().addListener((p, before, value) -> restart());
        var home = new MenuItem("回到中心", Icon.LOCATE.node());
        home.setOnAction(e -> {
            if (ready()) { select(exact, false); canvas.center(exact); }
        });
        dots.setOnAction(e -> {
            host.panes().dots(dots.isSelected());
            canvas.dots(dots.isSelected());
        });
        more.setOnAction(e -> increase());
        more.setVisible(false);
        var menu = Ui.describe(new MenuButton("", Icon.MORE.node(), home, more, dots), "更多依赖图操作");
        menu.setOnShowing(e -> dots.setSelected(host.panes().dots()));
        menu.getStyleClass().add("graph-menu");
        clear.getStyleClass().add("soft");
        clear.managedProperty().bind(clear.visibleProperty());
        var path = Ui.icon(Icon.GRAPH, "在影响清单中选择路径高亮", () -> open(View.IMPACT, selected));
        path.visibleProperty().bind(clear.visibleProperty().not());
        path.managedProperty().bind(path.visibleProperty());
        var layout = flat("自动布局", Icon.LAYOUT, this::restart);
        var locate = flat("定位所选", Icon.LOCATE, () -> canvas.center(selected));
        var reload = flat("刷新", Icon.REFRESH, this::reload);
        compact(820, layout, locate, reload);
        var commands = List.of(path, clear, layout, locate, reload);
        var inline = Ui.row(5, commands.toArray(Node[]::new));
        // The native overflow popup does not label icon-only buttons. Keep a named command for each.
        var compact = root.widthProperty().lessThan(600);
        inline.visibleProperty().bind(compact.not());
        inline.managedProperty().bind(inline.visibleProperty());
        count.visibleProperty().bind(root.widthProperty().greaterThan(440));
        count.managedProperty().bind(count.visibleProperty());
        for (var command : commands) {
            var item = new MenuItem(command == clear ? "清除高亮" : command.getAccessibleText());
            item.setOnAction(e -> command.fire());
            item.visibleProperty().bind(compact.and(command.visibleProperty()));
            menu.getItems().add(item);
        }
        var fit = new MenuItem("适应窗口", Icon.FIT.node());
        fit.setOnAction(e -> canvas.fit());
        fit.visibleProperty().bind(compact);
        menu.getItems().add(fit);
        menu.setId("graph-more");
        var toolbar = new ToolBar(direction, new Label("深度"), depth, count, Ui.spacer(), inline, menu);
        toolbar.getStyleClass().add("toolbar");
        root.setTop(toolbar);
        scale.setMinWidth(40);
        scale.setAlignment(Pos.CENTER);
        var zoom = Ui.row(2, Ui.icon(Icon.MINUS, "缩小", () -> zoom(.8)), scale,
                Ui.icon(Icon.PLUS, "放大", () -> zoom(1.25)), Ui.icon(Icon.FIT, "适应窗口", canvas::fit));
        zoom.getStyleClass().add("zoom");
        zoom.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        StackPane.setAlignment(zoom, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(zoom, new Insets(12));
        var legend = Ui.row(4, text("来源", "muted"), Icon.ARROW.node(14), text("用于制作成稿", "muted"));
        legend.getStyleClass().add("graph-direction");
        legend.setMouseTransparent(true);
        legend.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        StackPane.setAlignment(legend, Pos.BOTTOM_LEFT);
        StackPane.setMargin(legend, new Insets(0, 0, 16, 14));
        root.setCenter(new StackPane(canvas, legend, zoom));
        root.getBottom().visibleProperty().bind(status.textProperty().isNotEmpty());
        root.getBottom().managedProperty().bind(root.getBottom().visibleProperty());
        changes = TraceChanges.observe(this);
    }

    Node inspector() { return inspector; }
    Node strip() { return pictures.empty() ? null : pictures; }
    boolean collapsed(Ref ref) { return collapsed.contains(ref); }
    boolean expandable(GraphQuery.Node node) { return node.hasMore() || collapsed.contains(selected); }

    @Override public void activate(Location target) {
        canvas.dots(host.panes().dots());
        super.activate(target);
    }

    private void reload() {
        host.thumbnails().invalidateCache();
        refresh();
    }

    void focus(Issue issue) {
        this.issue = issue;
        revealPath = issue != null;
        expired = false;
        if (issue != null) {
            selected = exact;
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
        clear.setText("清除高亮");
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
                    if (fault == null && edges.status() != Status.OK && edges.problem().code() == Code.STALE_QUERY) {
                        // Drop the obsolete evidence, never draw it against a new snapshot.
                        issue = null;
                        expired = true;
                        refresh();
                        return;
                    }
                    if (fault != null || edges.status() != Status.OK) {
                        failed(fault == null ? edges.problem().code() : Code.INTERNAL);
                        return;
                    }
                    // Reveal the requested path once, even in a reused graph with a shallow depth.
                    // Subsequent manual collapses and the existing node limit still take precedence.
                    if (revealPath) {
                        revealPath = false;
                        if (!view.truncated() && !new HashSet<>(view.edges()).containsAll(edges.value())) {
                            for (var edge : edges.value()) expanded.add(edge.output());
                            refresh();
                            return;
                        }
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
                var arranged = GraphLayout.compute(exact, view.nodes(), view.edges());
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
        pictures.clear();
        inspector.clear();
        host.docks();
        more.setVisible(false);
        marked = Set.of();
        count.setText("加载失败");
        status.setText(Feedback.describe(code) + (issue == null ? "" : "，请在影响清单重新选择问题"));
    }

    private void render(GraphQuery.Scene view, Set<Edge> highlight) {
        scene = view;
        marked = highlight;
        labels.clear();
        view.nodes().forEach((ref, data) -> labels.put(ref, data.caption()));
        if (!view.nodes().containsKey(selected)) selected = exact;
        var center = labels.get(exact);
        host.title(this, center.name() + " V" + center.number() + " · 依赖图");
        count.setText(scene.nodes().size() + " 个版本    " + scene.edges().size() + " 处引用");
        more.setVisible(view.truncated() && limit < 1000);
        if (issue != null) {
            long visible = view.edges().stream().filter(highlight::contains).count();
            clear.setText("高亮路径  " + visible + (visible == highlight.size() ? "" : "/" + highlight.size()));
            Ui.describe(clear, "清除高亮  ·  " + ImpactTab.kind(issue.kind()) + "  ·  " + name(exact)
                    + (visible < highlight.size() ? "，可增加深度或展开相邻节点" : ""));
        }
        inspector.setDisable(false);
        pictures.display();
        host.docks();
        canvas.display(view, geometry, exact, selected, highlight, reset);
        reset = false;
        select(selected, false);
        if (expired) {
            expired = false;
            status.setText("引用或复核记录已变化，已取消旧高亮。请在影响清单重新选择路径。");
        }
    }

    void select(Ref ref, boolean openEditor) {
        if (!ready() || !scene.nodes().containsKey(ref)) return;
        selected = ref;
        var node = scene.nodes().get(ref);
        var data = node.caption();
        inspector.select(ref, node);
        pictures.select(ref);
        canvas.selected(ref);
        status.setText(scene.truncated() ? "已达 " + limit + " 节点，请缩小深度或切换中心"
                : scene.edges().isEmpty() ? "当前范围没有可见引用" : "");
        if (openEditor) open(data.kind() == Kind.PAGE ? View.PAGE : View.EDIT, ref);
    }

    @Override public void deactivate() {
        cancel();
        canvas.suspend();
        inspector.clear();
        inspector.setDisable(true);
        pictures.clear();
    }

    @Override public void close() {
        changes.close();
        super.close();
        cancel();
        if (stepEvents != null) stepEvents.close();
        layoutWorker.shutdownNow();
        canvas.dispose();
        inspector.clear();
        pictures.clear();
        scene = null;
        geometry = null;
        marked = Set.of();
    }
}

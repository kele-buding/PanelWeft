package org.panelweft.app;

import java.util.*;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.util.Duration;
import org.panelweft.api.*;
import org.panelweft.ui.*;

/** Navigation only. All reads go through the public project and asset query services. */
final class ResourcesTree implements PaneHandle {
    private final ProjectRuntime runtime;
    private final FxWorkbench host;
    private final Session session;
    private final TreeItem<Row> project = new TreeItem<>();
    private final TreeView<Row> tree = new TreeView<>(project);
    private final TextField filter = new TextField();
    private final Label status = Ui.label("", "muted");
    private final Button next = new Button("加载更多");
    private final VBox root = new VBox(8);
    private final Map<Kind, TreeItem<Row>> groups = new EnumMap<>(Kind.class);
    private final Map<AssetId, TreeItem<Row>> entries = new HashMap<>();
    private final PauseTransition pause = new PauseTransition(Duration.millis(160));
    private final Subscription events;
    private final EvidenceRead query;
    private final EvidenceRead locate;
    private Ref focus;
    private Window cursor;
    private boolean closed;
    private boolean syncing;
    private String term = "";

    private record Row(String title, Icon icon, Summary asset) {}

    ResourcesTree(ProjectRuntime runtime, FxWorkbench host, Session session, Ref focus) {
        this.runtime = runtime;
        this.host = host;
        this.session = session;
        this.focus = focus;
        query = new EvidenceRead(session, runtime::session, Platform::runLater);
        locate = new EvidenceRead(session, runtime::session, Platform::runLater);
        root.getStyleClass().addAll("tool-panel", "explorer");
        var header = Ui.row(4, Ui.label("项目资源", "tool-title"), Ui.spacer(),
                Ui.icon(Icon.LOCATE, "定位当前资产", this::reveal),
                Ui.icon(Icon.REFRESH, "刷新资源", () -> read(true)));
        filter.setPromptText("搜索项目资源");
        filter.setAccessibleText("按名称搜索项目资源");
        filter.setMinWidth(0);
        HBox.setHgrow(filter, Priority.ALWAYS);
        var clear = Ui.icon(Icon.CLOSE, "清除搜索", filter::clear);
        clear.visibleProperty().bind(filter.textProperty().isNotEmpty());
        clear.managedProperty().bind(clear.visibleProperty());
        var search = Ui.row(4, Icon.SEARCH.node(), filter, clear);
        search.getStyleClass().add("search-field");
        pause.setOnFinished(e -> read(true));
        filter.textProperty().addListener((p, old, value) -> {
            query.invalidate();
            locate.invalidate();
            next.setDisable(true);
            pause.playFromStart();
        });
        filter.setOnAction(e -> { pause.stop(); read(true); });
        project.setValue(new Row("项目", Icon.FOLDER, null));
        project.setExpanded(true);
        runtime.current().thenAcceptAsync(result -> {
            if (!closed && result.status() == Status.OK && session.equals(runtime.session().orElse(null))) {
                result.value().ifPresent(ctx -> project.setValue(new Row(ctx.project().name(), Icon.FOLDER, null)));
            }
        }, Platform::runLater);
        tree.setMinSize(0, 60);
        tree.setPrefWidth(180);
        tree.setCellFactory(v -> new ResourceCell());
        tree.getSelectionModel().selectedItemProperty().addListener((p, before, selected) -> {
            if (closed || syncing || selected == null) return;
            var asset = selected.getValue().asset();
            this.focus = asset == null ? null : asset.current();
            host.pick(this.focus);
        });
        tree.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                var selected = tree.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue().asset() != null) open(selected.getValue().asset());
            }
        });
        VBox.setVgrow(tree, Priority.ALWAYS);
        next.getStyleClass().add("flat");
        next.managedProperty().bind(next.visibleProperty());
        next.setOnAction(e -> read(cursor == null));
        root.getChildren().addAll(header, search, tree, Ui.row(4, status, Ui.spacer(), next));
        events = runtime.events().subscribe(Optional.of(session),
                EnumSet.of(Topic.VERSION_CREATED, Topic.CURRENT_CHANGED, Topic.ASSET_STATE_CHANGED,
                        Topic.ISSUES_CHANGED, Topic.LINKS_CHANGED), e -> Platform.runLater(() -> {
                    if (!closed) pause.playFromStart();
                }));
        read(true);
    }

    void search() { filter.requestFocus(); filter.selectAll(); }

    void select(Ref ref) {
        if (Objects.equals(focus, ref) && tree.getSelectionModel().getSelectedItem() != null) return;
        focus = ref;
        syncing = true;
        try {
            selectAsset(ref);
        } finally {
            syncing = false;
        }
    }

    private void selectAsset(Ref ref) {
        if (ref == null) return;
        var match = entries.get(ref.asset());
        if (match == null) { tree.getSelectionModel().clearSelection(); return; }
        match.getParent().setExpanded(true);
        project.setExpanded(true);
        tree.getSelectionModel().select(match);
        int index = tree.getRow(match);
        if (index >= 0 && tree.getExpandedItemCount() * 29 > tree.getHeight() && index > 10) tree.scrollTo(index - 5);
    }

    private void reveal() {
        if (focus == null) { search(); return; }
        if (entries.containsKey(focus.asset())) {
            select(focus);
            tree.scrollTo(tree.getRow(entries.get(focus.asset())));
        } else {
            var ref = focus;
            locate.start(q -> runtime.queries().summary(q, ref.asset()), data -> {
                if (!ref.equals(focus)) return;
                if (!filter.getText().isBlank()) {
                    filter.clear();
                    pause.stop();
                    read(true);
                }
                add(data);
                select(ref);
                tree.scrollTo(tree.getRow(entries.get(ref.asset())));
            }, code -> status.setText(Feedback.describe(code)));
        }
    }

    private void read(boolean reset) {
        if (closed) return;
        if (reset) {
            term = filter.getText().strip();
            cursor = null;
            entries.clear();
            groups.clear();
            syncing = true;
            try {
                tree.getSelectionModel().clearSelection();
                project.getChildren().clear();
            } finally {
                syncing = false;
            }
        }
        status.setText("正在查询…");
        next.setVisible(false);
        query.start(q -> runtime.queries().search(cursor == null ? new Window(q, 0, 80, null) : cursor,
                new Filter(null, term, Purpose.TRACE, true)), page -> {
            page.items().forEach(this::add);
            cursor = page.nextOffset() == null ? null : new Window(page.query(), page.nextOffset(), 80, page.revision());
            status.setText(entries.isEmpty() ? "没有匹配的资源" : entries.size() + " 项资源");
            next.setText("加载更多");
            next.setDisable(false);
            next.setVisible(cursor != null);
            select(focus);
        }, code -> {
            status.setText(code == Code.STALE_QUERY ? "清单已变化" : "读取失败");
            cursor = null;
            next.setText("重新查询");
            next.setVisible(true);
            next.setDisable(false);
        });
    }

    private void add(Summary data) {
        var entry = new Row(data.name(), Icon.kind(data.kind()), data);
        if (entries.containsKey(data.id())) { entries.get(data.id()).setValue(entry); return; }
        var folder = groups.computeIfAbsent(data.kind(), kind -> {
            var group = new TreeItem<>(new Row(EvidenceViews.kind(kind), Icon.kind(kind), null));
            group.setExpanded(!term.isEmpty() || switch (kind) {
                case FRAME, SHOT, PAGE -> true;
                default -> false;
            });
            project.getChildren().add(group);
            return group;
        });
        var child = new TreeItem<>(entry);
        entries.put(data.id(), child);
        folder.getChildren().add(child);
    }

    private void open(Summary item) {
        var view = item.kind() == Kind.PAGE ? View.PAGE : View.EDIT;
        host.open(EvidenceViews.at(view, session, item.current())).thenAccept(answer -> {
            if (answer.status() != Status.OK && !closed && !host.registered(view)) {
                host.open(EvidenceViews.at(View.TRACE, session, item.current()));
                host.notifyUser("编辑器尚未接入，已打开对应版本的依赖追溯", Optional.empty());
            } else if (answer.status() != Status.OK && !closed && answer.problem().code() != Code.STALE_QUERY) {
                host.notifyUser("打开失败，请核对原有选择", Optional.of(answer.problem()));
            }
        });
    }

    private final class ResourceCell extends TreeCell<Row> {
        ResourceCell() {
            setOnMouseClicked(e -> {
                if (isEmpty() || getItem().asset() == null || e.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
                var data = getItem().asset();
                if (e.getClickCount() == 2) open(data);
                else if (!data.current().equals(focus)) {
                    focus = data.current();
                    host.pick(focus);
                }
            });
        }

        @Override protected void updateItem(Row row, boolean empty) {
            super.updateItem(row, empty);
            setText(null);
            setGraphic(null);
            setContextMenu(null);
            setTooltip(null);
            if (empty || row == null) return;
            var asset = row.asset();
            var label = Ui.label(row.title(), asset == null ? "tree-group" : "tree-asset");
            label.setMinWidth(0);
            label.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(label, Priority.ALWAYS);
            var box = Ui.row(6, row.icon().node(15), label);
            box.setMinWidth(0);
            int depth = tree.getTreeItemLevel(getTreeItem());
            box.prefWidthProperty().bind(tree.widthProperty().subtract(52 + 12 * depth));
            setGraphic(box);
            if (asset == null) {
                setTooltip(new Tooltip(row.title()));
                return;
            }
            var exact = asset.current();
            boolean broken = asset.content() != Access.AVAILABLE && asset.content() != Access.UNCHECKED;
            var state = !asset.active() ? "停用" : broken ? "内容异常" : !asset.problems().isEmpty() ? "有待核对的引用" : "";
            if (!state.isEmpty()) {
                var warning = new Label("", Icon.WARNING.node(13));
                warning.getStyleClass().add(broken || !asset.active() ? "error" : "warning");
                box.getChildren().add(warning);
            }
            var version = Ui.label("V" + asset.currentVersionNumber(), "muted");
            version.setMinWidth(Region.USE_PREF_SIZE);
            box.getChildren().add(version);
            setTooltip(new Tooltip(row.title() + "  V" + asset.currentVersionNumber() + "  " + state));
            var trace = new MenuItem("查看依赖", Icon.HISTORY.node());
            trace.setOnAction(e -> host.open(EvidenceViews.at(View.TRACE, session, exact)));
            var graph = new MenuItem("打开依赖图", Icon.GRAPH.node());
            graph.setOnAction(e -> host.graph(exact, null));
            var issues = new MenuItem("查看影响", Icon.WARNING.node());
            issues.setOnAction(e -> host.open(EvidenceViews.at(View.IMPACT, session, exact)));
            var history = new MenuItem("版本历史与对照", Icon.HISTORY.node());
            history.setOnAction(e -> host.open(EvidenceViews.at(View.HISTORY, session, exact)));
            setContextMenu(new ContextMenu(graph, trace, issues, history));
        }
    }

    @Override public Node node() { return root; }
    @Override public void close() {
        if (closed) return;
        closed = true;
        events.close();
        query.invalidate();
        locate.invalidate();
        pause.stop();
    }
}

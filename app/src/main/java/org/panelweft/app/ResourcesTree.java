package org.panelweft.app;

import java.util.*;
import javafx.application.Platform;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

/** Browsing selection is local. Only the locate command follows the editor. */
final class ResourcesTree implements SidePanelHandle {
    private final ProjectRuntime runtime;
    private final FxWorkbench host;
    private final Session session;
    private final TreeItem<Row> project;
    private final TreeView<Row> tree;
    private final Button category = Ui.button("", Icon.CLOSE, () -> showCategory(null));
    private final Button locate = Ui.icon(Icon.LOCATE, "定位当前资产", this::reveal);
    private final ContextMenu options = new ContextMenu();
    private final VBox root = new VBox(8);
    private final Map<Kind, TreeItem<Row>> groups = new EnumMap<>(Kind.class);
    private final Map<Kind, Boolean> expanded = new EnumMap<>(Kind.class);
    private final Map<AssetId, TreeItem<Row>> entries = new HashMap<>();
    private final EvidenceRead lookup;
    private final AssetSearch search;
    private AssetId editor;
    private AssetId pendingLocate;
    private Kind kind;
    private boolean closed;

    private record Row(String title, Icon icon, Summary asset) {}

    ResourcesTree(ProjectRuntime runtime, FxWorkbench host, Session session) {
        this.runtime = runtime;
        this.host = host;
        this.session = session;
        project = AssetSearch.projectRoot(host.projectNameProperty(), name -> new Row(name, Icon.FOLDER, null));
        tree = new TreeView<>(project);
        lookup = new EvidenceRead(session, runtime::session, Platform::runLater);
        search = new AssetSearch(runtime, session, tree, "asset", this::render, this::cancelLocate);
        root.getStyleClass().addAll("tool-panel", "explorer");
        search.field.setAccessibleText("按名称搜索项目资源");
        search.field.textProperty().addListener((p, old, value) -> cancelLocate());
        search.field.setOnAction(e -> search.submit(this::focusResult));
        search.onDown(this::focusResult);
        tree.setAccessibleText("项目资产");
        tree.setCellFactory(v -> new ResourceCell());
        tree.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                var selected = tree.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue().asset() != null) {
                    open(selected.getValue().asset());
                    e.consume();
                }
            }
        });
        locate.setDisable(true);
        options.getItems().addAll(item("展开全部分类", Icon.COLLAPSE, () -> expand(true)),
                item("收起全部分类", Icon.EXPAND, () -> expand(false)));
        category.getStyleClass().add("soft");
        category.setContentDisplay(ContentDisplay.RIGHT);
        category.setVisible(false);
        category.managedProperty().bind(category.visibleProperty());
        category.setMaxWidth(Double.MAX_VALUE);
        root.getChildren().addAll(search.bar, category, tree, search.footer);
        search.refresh();
    }

    @Override public List<Node> actions() {
        var more = Ui.describe(new Button("", Icon.MORE.node()), "显示分类");
        more.getStyleClass().add("icon-button");
        more.setOnAction(e -> options.show(more, Side.BOTTOM, 0, 0));
        return List.of(locate, Ui.icon(Icon.REFRESH, "刷新资源", search::refresh), more);
    }

    @Override public void context(Location location) {
        AssetId next = location == null || !session.equals(location.session()) ? null
                : location.exact() == null ? location.asset() : location.exact().asset();
        if (!Objects.equals(next, editor)) cancelLocate();
        editor = next;
        locate.setDisable(editor == null);
    }

    private void expand(boolean show) {
        project.setExpanded(true);
        groups.values().forEach(group -> group.setExpanded(show));
    }

    void search() {
        search.field.requestFocus();
        search.field.selectAll();
    }

    private void focusResult() {
        for (int i = 0; i < tree.getExpandedItemCount(); i++) {
            var row = tree.getTreeItem(i);
            if (row != null && row.getValue().asset() != null) {
                tree.requestFocus();
                tree.getSelectionModel().select(row);
                tree.scrollTo(i);
                return;
            }
        }
    }

    void showCategory(Kind selected) {
        cancelLocate();
        kind = selected;
        category.setVisible(kind != null);
        if (kind != null) {
            category.setText("仅看" + EvidenceViews.kind(kind));
            Ui.describe(category, "清除类型筛选，查看全部资产");
        }
        search.category(kind);
    }

    private void cancelLocate() {
        pendingLocate = null;
        lookup.invalidate();
    }

    private void reveal() {
        if (editor == null) return;
        if (!tree.isDisable() && entries.containsKey(editor)) {
            select(entries.get(editor));
        } else if (tree.isDisable() || search.matching() || kind != null) {
            showCategory(null);
            pendingLocate = editor;
        } else {
            // The matching asset may be beyond the first revision-pinned page.
            lookup.start(q -> runtime.queries().summary(q, editor), data -> {
                add(data);
                select(entries.get(data.id()));
            }, code -> search.status.setText(Feedback.describe(code)));
        }
    }

    private void select(TreeItem<Row> row) {
        project.setExpanded(true);
        row.getParent().setExpanded(true);
        tree.getSelectionModel().select(row);
        tree.scrollTo(tree.getRow(row));
    }

    private void render(boolean reset, List<Summary> data) {
        var selected = tree.getSelectionModel().getSelectedItem();
        var asset = selected == null ? null : selected.getValue().asset();
        if (reset) {
            entries.clear();
            groups.clear();
            tree.getSelectionModel().clearSelection();
            project.getChildren().clear();
            if (kind != null || search.matching()) project.setExpanded(true);
        }
        data.forEach(this::add);
        if (pendingLocate != null && pendingLocate.equals(editor)) {
            pendingLocate = null;
            reveal();
        } else if (reset && asset != null) {
            var row = entries.get(asset.id());
            if (row != null && tree.getRow(row) >= 0) tree.getSelectionModel().select(row);
        }
    }

    private void add(Summary data) {
        var entry = new Row(data.name(), Icon.kind(data.kind()), data);
        if (entries.containsKey(data.id())) { entries.get(data.id()).setValue(entry); return; }
        var folder = groups.computeIfAbsent(data.kind(), type -> {
            var group = new TreeItem<>(new Row(EvidenceViews.kind(type), Icon.kind(type), null));
            boolean filtered = kind != null || search.matching();
            group.setExpanded(filtered || expanded.getOrDefault(type, switch (type) {
                case FRAME, SHOT, PAGE -> true;
                default -> false;
            }));
            if (!filtered) group.expandedProperty().addListener((p, old, value) -> expanded.put(type, value));
            int index = (int) groups.keySet().stream().filter(k -> k.compareTo(type) < 0).count();
            project.getChildren().add(index, group);
            return group;
        });
        var child = new TreeItem<>(entry);
        entries.put(data.id(), child);
        folder.getChildren().add(child);
    }

    private void open(Summary item) {
        var editor = switch (item.kind()) {
            case PAGE -> View.PAGE;
            case FRAME -> host.registered(View.FRAME) ? View.FRAME : View.EDIT;
            default -> View.EDIT;
        };
        if (!host.registered(editor)) navigate(View.HISTORY, item.current());
        else if (editor == View.FRAME) navigate(editor, item.current());
        else {
            // Live editors bind to the asset. All read-only and context menu routes keep the exact version.
            host.open(new Location(editor, session, item.id(), null, null, null,
                    null, null, null, null, null, null)).thenAccept(this::opened);
        }
    }

    private void navigate(View view, Ref ref) {
        host.open(EvidenceViews.at(view, session, ref)).thenAccept(this::opened);
    }

    private void opened(Result<Unit> reply) {
        if (!closed && reply.status() != Status.OK && reply.problem().code() != Code.STALE_QUERY) {
            host.notifyUser("打开失败，请核对原有选择", Optional.of(reply.problem()));
        }
    }

    private static MenuItem item(String text, Icon icon, Runnable action) {
        var command = new MenuItem(text, icon.node());
        command.setOnAction(e -> action.run());
        return command;
    }

    private ContextMenu menu(Summary asset) {
        var exact = asset.current();
        String action = switch (asset.kind()) {
            case IMAGE -> "预览图片";
            case FRAME -> host.registered(View.FRAME) ? "查看画格与重绘" : "预览与追加手修稿";
            case PAGE -> host.registered(View.PAGE) ? "编辑页面" : "查看版本详情";
            case SHOT -> "打开分镜";
            case NOVEL -> "编辑原文与章节";
            case CHARACTER, SCENE, PROP -> "编辑设定";
            default -> "查看版本详情";
        };
        var menu = new ContextMenu(item(action, Icon.kind(asset.kind()), () -> open(asset)), new SeparatorMenuItem(),
                item("查看依赖图", Icon.GRAPH, () -> host.openGraph(EvidenceViews.at(View.TRACE, session, exact))
                        .thenAccept(this::opened)),
                item("依赖追溯", Icon.STACK, () -> navigate(View.TRACE, exact)),
                item("查看版本历史", Icon.HISTORY, () -> navigate(View.HISTORY, exact)),
                item("查看相关变更", Icon.REVIEW, () -> navigate(View.IMPACT, exact)));
        if (asset.kind() == Kind.SHOT && host.registered(View.GENERATE)) {
            var generate = item("从此分镜生成画格 · V" + asset.currentVersionNumber(), Icon.GENERATE,
                    () -> navigate(View.GENERATE, exact));
            generate.setDisable(!asset.ability().selectable() || !asset.ability().readable());
            menu.getItems().add(1, generate);
        }
        if (host.registered(View.LIBRARY) && asset.kind() != Kind.IMAGE
                && (asset.kind() != Kind.FRAME || host.registered(View.FRAME))) {
            menu.getItems().addAll(new SeparatorMenuItem(),
                    item(asset.kind() == Kind.FRAME ? "在资产管理中追加手修稿" : "在资产管理中查看",
                            Icon.FOLDER, () -> navigate(View.LIBRARY, exact)));
        }
        return menu;
    }

    private final class ResourceCell extends TreeCell<Row> {
        ResourceCell() {
            setOnMouseClicked(e -> {
                if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2
                        && !isEmpty() && getItem().asset() != null) open(getItem().asset());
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
            var icon = row.icon().node(14);
            if (asset != null) {
                // The group already carries this icon. Keep room for the name at minimum dock width.
                icon.visibleProperty().bind(tree.widthProperty().greaterThanOrEqualTo(195));
                icon.managedProperty().bind(icon.visibleProperty());
            }
            var box = Ui.row(3, icon, label);
            box.setMinWidth(0);
            int depth = tree.getTreeItemLevel(getTreeItem());
            box.prefWidthProperty().bind(tree.widthProperty().subtract(36 + 12 * depth));
            setGraphic(box);
            if (asset == null) {
                setTooltip(new Tooltip(row.title()));
                return;
            }
            boolean broken = asset.content() != Access.AVAILABLE && asset.content() != Access.UNCHECKED;
            var state = !asset.active() ? "已停用" : broken ? "内容异常" : !asset.problems().isEmpty() ? "有待核对的引用" : "";
            if (!state.isEmpty()) {
                var warning = new Label("", Icon.WARNING.node(13));
                warning.getStyleClass().add(broken || !asset.active() ? "error" : "warning");
                warning.setTooltip(new Tooltip(state));
                box.getChildren().add(warning);
            }
            var version = Ui.label("V" + asset.currentVersionNumber(), "muted");
            version.setMinWidth(Region.USE_PREF_SIZE);
            box.getChildren().add(version);
            setTooltip(new Tooltip(row.title() + "  V" + asset.currentVersionNumber() + "  " + state));
            setContextMenu(menu(asset));
        }
    }

    @Override public Node node() { return root; }
    @Override public void deactivate() {
        options.hide();
        search.cancelSubmit();
        cancelLocate();
    }
    @Override public void close() {
        if (closed) return;
        closed = true;
        project.valueProperty().unbind();
        deactivate();
        search.close();
    }
}

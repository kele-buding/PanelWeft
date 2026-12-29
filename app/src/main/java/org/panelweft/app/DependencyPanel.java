package org.panelweft.app;

import java.util.*;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.core.AssetOperations.Caption;
import org.panelweft.ui.*;

/** Exact editor context and recent graph centres are separate from this panel's local search. */
final class DependencyPanel implements SidePanelHandle {
    private final ProjectRuntime runtime;
    private final FxWorkbench host;
    private final Session session;
    private final VBox root = new VBox(8);
    private final VBox current = new VBox(4);
    private final Label title = Ui.label("", "tree-group");
    private final Label version = Ui.label("", "muted");
    private final Label historical = Ui.badge("历史版本", "warning");
    private final Label disabled = Ui.badge("停用", "danger");
    private final TreeItem<Row> browser = new TreeItem<>();
    private final TreeItem<Row> results = new TreeItem<>();
    private final TreeItem<Row> recent = group("最近查看", Icon.CLOCK);
    private final TreeItem<Row> project;
    private final TreeView<Row> tree = new TreeView<>(browser);
    private final Map<Kind, TreeItem<Row>> groups = new EnumMap<>(Kind.class);
    private final Map<Kind, Boolean> expanded = new EnumMap<>(Kind.class);
    private final AssetSearch search;
    private final EvidenceRead summaries;
    private final EvidenceRead captions;
    private Location editor;
    private List<Ref> history = List.of();
    private Ref currentRef;
    private boolean closed;

    private record Row(String title, Icon icon, Ref ref, long number, boolean current, boolean active) {
        static Row of(Caption c) {
            return new Row(c.name(), Icon.kind(c.kind()), c.ref(), c.number(), c.current(), c.active());
        }

        String version() {
            return "V" + number + (current ? "" : " 历史") + (active ? "" : " 停用");
        }
    }

    private static TreeItem<Row> group(String text, Icon icon) {
        var item = new TreeItem<>(new Row(text, icon, null, 0, false, true));
        item.setExpanded(true);
        return item;
    }

    DependencyPanel(ProjectRuntime runtime, FxWorkbench host, Session session) {
        this.runtime = runtime;
        this.host = host;
        this.session = session;
        project = AssetSearch.projectRoot(host.projectNameProperty(),
                name -> new Row(name, Icon.FOLDER, null, 0, false, true));
        captions = new EvidenceRead(session, runtime::session, Platform::runLater);
        summaries = new EvidenceRead(session, runtime::session, Platform::runLater);
        search = new AssetSearch(runtime, session, tree, "dependency", this::render, this::refreshContext);
        search.field.setAccessibleText("搜索依赖关系资产");
        search.onDown(() -> {
            tree.requestFocus();
            if (tree.getSelectionModel().isEmpty()) tree.getSelectionModel().selectFirst();
        });
        search.field.setOnAction(e -> {
            if (search.matching()) search.submit(this::openSelected);
        });
        root.getStyleClass().addAll("tool-panel", "explorer");
        title.setId("dependency-title");
        title.setMinWidth(0);
        version.setId("dependency-version");
        historical.setId("dependency-historical");
        disabled.setId("dependency-disabled");
        for (var badge : List.of(historical, disabled)) {
            badge.setMinWidth(Region.USE_PREF_SIZE);
            badge.managedProperty().bind(badge.visibleProperty());
        }
        var badges = new FlowPane(4, 2, historical, disabled);
        badges.visibleProperty().bind(historical.visibleProperty().or(disabled.visibleProperty()));
        badges.managedProperty().bind(badges.visibleProperty());
        current.setId("dependency-current");
        current.setVisible(false);
        current.managedProperty().bind(current.visibleProperty());
        var graph = new Button("查看依赖图");
        graph.setId("dependency-graph");
        graph.getStyleClass().add("soft");
        graph.disableProperty().bind(current.visibleProperty().not());
        graph.setOnAction(e -> open(currentRef, true));
        var trace = new Button("依赖追溯");
        trace.setId("dependency-trace");
        trace.disableProperty().bind(current.visibleProperty().not());
        trace.setOnAction(e -> open(currentRef, false));
        current.getChildren().setAll(Ui.label("当前资产", "side-group"), title, version, badges,
                new FlowPane(4, 4, graph, trace), new Separator());

        browser.setExpanded(true);
        results.setExpanded(true);
        tree.setAccessibleText("依赖关系资产");
        tree.setShowRoot(false);
        tree.setCellFactory(v -> new DependencyCell());
        tree.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER && e.getTarget() == tree) {
                openSelected();
                e.consume();
            }
        });
        root.getChildren().addAll(search.bar, current, tree, search.footer);
        search.refresh();
    }

    @Override public List<Node> actions() {
        return List.of(Ui.icon(Icon.REFRESH, "刷新依赖关系", () -> {
            search.refresh();
            refreshContext();
        }));
    }

    @Override public void context(Location location) {
        var next = location != null && session.equals(location.session()) ? location : null;
        var refs = host.recentGraphs();
        if (Objects.equals(next, editor) && history.equals(refs)) return;
        editor = next;
        history = List.copyOf(refs);
        refreshContext();
    }

    private void refreshContext() {
        summaries.invalidate();
        captions.invalidate();
        currentRef = null;
        current.setVisible(false);
        title.setText("");
        version.setText("");
        if (editor != null && editor.exact() == null && editor.asset() != null) {
            summaries.start(q -> runtime.queries().summary(q, editor.asset()),
                    asset -> describe(asset.current()), code -> describe(null));
        } else {
            describe(editor == null ? null : editor.exact());
        }
    }

    private void describe(Ref exact) {
        var requested = new HashSet<>(history);
        if (exact != null) requested.add(exact);
        if (requested.isEmpty()) {
            updateRecent(List.of());
            return;
        }
        captions.start(q -> runtime.display().captions(q, requested), labels -> {
            var caption = exact == null ? null : labels.get(exact);
            if (caption != null) {
                currentRef = caption.ref();
                title.setText(caption.name());
                title.setGraphic(Icon.kind(caption.kind()).node());
                title.setTooltip(new Tooltip(caption.name()));
                version.setText(EvidenceViews.kind(caption.kind()) + " · V" + caption.number()
                        + (caption.current() ? " · 当前版本" : ""));
                version.setTooltip(new Tooltip(version.getText()));
                historical.setVisible(!caption.current());
                disabled.setVisible(!caption.active());
                current.setVisible(true);
            }
            updateRecent(history.stream().map(labels::get).filter(Objects::nonNull).map(Row::of).toList());
        }, code -> {
            updateRecent(List.of());
            search.status.setText(Feedback.describe(code));
        });
    }

    private void updateRecent(List<Row> rows) {
        if (rows.equals(recent.getChildren().stream().map(TreeItem::getValue).toList())) return;
        var selected = tree.getSelectionModel().getSelectedItem();
        boolean selectedRecent = selected != null && selected.getParent() == recent;
        var items = rows.stream().map(TreeItem::new).toList();
        recent.getChildren().setAll(items);
        if (items.isEmpty()) browser.getChildren().remove(recent);
        else if (!browser.getChildren().contains(recent)) browser.getChildren().addFirst(recent);
        if (selectedRecent) {
            items.stream().filter(item -> item.getValue().ref().equals(selected.getValue().ref())).findFirst()
                    .ifPresent(tree.getSelectionModel()::select);
        }
    }

    private void render(boolean reset, List<Summary> data) {
        boolean matching = search.matching();
        if (reset) {
            tree.getSelectionModel().clearSelection();
            tree.setRoot(matching ? results : browser);
            results.getChildren().clear();
            if (!matching) {
                groups.clear();
                project.getChildren().clear();
                browser.getChildren().remove(project);
            }
        }
        for (var asset : data) {
            var item = new TreeItem<>(new Row(asset.name(), Icon.kind(asset.kind()), asset.current(),
                    asset.currentVersionNumber(), true, asset.active()));
            if (matching) results.getChildren().add(item);
            else {
                var group = groups.computeIfAbsent(asset.kind(), kind -> {
                    var node = group(EvidenceViews.kind(kind), Icon.kind(kind));
                    node.setExpanded(expanded.getOrDefault(kind, false));
                    node.expandedProperty().addListener((p, old, value) -> expanded.put(kind, value));
                    return node;
                });
                group.getChildren().add(item);
            }
        }
        if (!matching && !groups.isEmpty()) {
            project.getChildren().setAll(groups.values());
            if (!browser.getChildren().contains(project)) browser.getChildren().add(project);
        } else if (matching && reset && !results.getChildren().isEmpty()) {
            tree.getSelectionModel().selectFirst();
            tree.scrollTo(0);
        }
    }

    private void openSelected() {
        var item = tree.getSelectionModel().getSelectedItem();
        if (item == null || item.getValue() == null) return;
        if (item.getValue().ref() == null) item.setExpanded(!item.isExpanded());
        else open(item.getValue().ref(), true);
    }

    private void open(Ref ref, boolean graph) {
        if (ref == null || closed) return;
        var target = EvidenceViews.at(View.TRACE, session, ref);
        var operation = graph ? host.openGraph(target) : host.open(target);
        operation.thenAccept(answer -> {
            if (!closed && answer.status() != Status.OK && answer.problem().code() != Code.STALE_QUERY) {
                search.status.setText(Feedback.describe(answer.problem().code()));
            }
        });
    }

    private final class DependencyCell extends TreeCell<Row> {
        DependencyCell() {
            setOnMouseClicked(e -> {
                if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 1 && !isEmpty()
                        && getItem() != null && getItem().ref() != null) open(getItem().ref(), true);
            });
        }

        @Override protected void updateItem(Row row, boolean empty) {
            super.updateItem(row, empty);
            setText(null);
            setGraphic(null);
            setTooltip(null);
            if (empty || row == null) return;
            int depth = tree.getTreeItemLevel(getTreeItem()) - 1;
            if (row.ref() == null) {
                var label = Ui.label(row.title(), "tree-group");
                label.setGraphic(row.icon().node(14));
                label.setMinWidth(0);
                label.maxWidthProperty().bind(tree.widthProperty().subtract(36 + 12 * depth));
                setGraphic(label);
                setTooltip(new Tooltip(row.title()));
                return;
            }
            var name = Ui.label(row.title(), "tree-asset");
            name.setMinWidth(0);
            name.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(name, Priority.ALWAYS);
            var number = Ui.label(row.version(), "muted");
            number.setMinWidth(Region.USE_PREF_SIZE);
            var trace = Ui.icon(Icon.STACK, "依赖追溯 · " + row.title() + " " + row.version(), () -> open(row.ref(), false));
            trace.setOnMouseClicked(e -> e.consume());
            var icon = row.icon().node(14);
            if (getTreeItem().getParent() != recent) {
                icon.visibleProperty().bind(tree.widthProperty().greaterThanOrEqualTo(195));
                icon.managedProperty().bind(icon.visibleProperty());
            }
            var box = Ui.row(3, icon, name, number, trace);
            box.prefWidthProperty().bind(tree.widthProperty().subtract(36 + 12 * depth));
            setGraphic(box);
            setTooltip(new Tooltip(row.title() + "  " + row.version() + "\n查看依赖图"));
        }
    }

    @Override public Node node() { return root; }
    @Override public void deactivate() { search.cancelSubmit(); }
    @Override public void close() {
        closed = true;
        project.valueProperty().unbind();
        summaries.invalidate();
        captions.invalidate();
        search.close();
    }
}

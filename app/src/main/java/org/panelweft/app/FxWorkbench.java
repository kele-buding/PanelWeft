package org.panelweft.app;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import org.panelweft.api.Code;
import org.panelweft.api.IssueKind;
import org.panelweft.api.JobView;
import org.panelweft.api.Kind;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Problem;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TaskManager;
import org.panelweft.api.Unit;
import org.panelweft.ui.*;

/** One window. Registration, tab lifecycle and UI callbacks belong to the FX thread. */
final class FxWorkbench implements Workbench, AutoCloseable {
    private final ProjectRuntime runtime;
    private final Supplier<Optional<Session>> session;
    private final LocalTaskManager tasks;
    private final Desktop desktop;
    private final ChangeListener<Theme> globalTheme;
    private final ContextMenu jobs = new ContextMenu();
    private final Map<UUID, MenuItem> jobItems = new HashMap<>();
    private final PendingPanel pending;
    private final Set<Tab> executing = new HashSet<>();
    private final ViewRegistry registry = new ViewRegistry();
    private final BorderPane root = new BorderPane();
    private final VBox tools = new VBox();
    private final ActivityBar navigation;
    private final TabPane tabs = new TabPane();
    private final Label status = StartViews.label("未打开项目", "status");
    private final List<PaneHandle> handles = new ArrayList<>();
    private final Map<TabAction, MenuItem> actions = new EnumMap<>(TabAction.class);
    private final MenuItem closeTab = new MenuItem("关闭标签页");
    private Location pendingFocus;
    private boolean closed;
    private boolean leaving;
    private boolean exiting;
    private boolean reconciling;

    private final ThemeManager themes;
    private final ThumbnailService thumbnails;
    private final WorkspacePanes panes;
    private final Label project = Ui.label("", "project-name");
    private final Label context = Ui.label("", "muted");
    private final Label mode = Ui.label("", "muted");
    private final Button search = Ui.icon(Icon.SEARCH, "搜索项目资源", this::search);
    private final Button left = Ui.icon(Icon.LEFT, "显示或隐藏工具面板", this::toggleLeft);
    private final Button right = Ui.icon(Icon.RIGHT, "显示或隐藏属性", () -> toggleRight());
    private final Button bottom = Ui.icon(Icon.BOTTOM, "显示或隐藏图片预览", () -> toggleStrip());
    private final javafx.animation.PauseTransition saveLayout =
            new javafx.animation.PauseTransition(javafx.util.Duration.millis(300));
    private boolean changes;
    private ResourcesTree explorer;
    private ResourcesTree projectTree;
    private org.panelweft.api.Subscription invalidations;
    private long route;
    private Ref focused;
    private Optional<Session> previousSession = Optional.empty();

    FxWorkbench(ProjectRuntime runtime) { this(runtime, null); }

    FxWorkbench(ProjectRuntime runtime, Desktop desktop) {
        this.runtime = runtime;
        this.desktop = desktop;
        this.session = runtime::session;
        runtime.confirmDetach(() -> confirm("生成任务仍待核对",
                "请求可能已执行并计费，离开后原图可能无法取回。仅在本地任务已停稳时继续离开？"));
        themes = new ThemeManager(root, desktop == null ? runtime.layout().theme() : desktop.themeProperty().get());
        navigation = new ActivityBar(desktop == null ? new SimpleBooleanProperty(false) : desktop.compactProperty(),
                this::showJobs, () -> open(StartViews.SETTINGS), this::toggleTheme);
        navigation.theme(themes.current());
        globalTheme = (p, before, after) -> {
            if (!closed && themes.current() != after) themes.set(after);
        };
        if (desktop != null) desktop.themeProperty().addListener(globalTheme);
        thumbnails = new ThumbnailService(runtime.queries(), runtime.resources(), session);
        panes = new WorkspacePanes(tabs, runtime.layout(), this::persist);
        panes.onVisibilityChange(this::navigation);
        saveLayout.setOnFinished(e -> saveNow());
        themes.themeProperty().addListener((p, before, after) -> {
            if (desktop == null) persist();
            else desktop.themeProperty().set(after);
            navigation.theme(after);
        });
        tasks = new LocalTaskManager(session, Platform::runLater, this::showJob);
        pending = new PendingPanel(runtime, this::hasEditor, () -> {
            if (selected() instanceof OverviewTab home) home.refreshRecovery();
        });
        var brand = Ui.label("PanelWeft", "brand");
        brand.setGraphic(Icon.PROJECT.node(20));
        project.setMinWidth(0);
        project.setMaxWidth(260);
        context.setMinWidth(0);
        context.setMaxWidth(290);
        var bar = Ui.row(8, brand, menu(), Ui.spacer(), project, context, Ui.spacer(), search, left, right, bottom);
        context.visibleProperty().bind(root.widthProperty().greaterThan(840));
        context.managedProperty().bind(context.visibleProperty());
        bar.getStyleClass().add("app-bar");
        root.setTop(bar);
        root.setCenter(panes);
        var refresh = Ui.describe(Ui.button("核对操作", Icon.REFRESH, this::checkPending), "核对操作与待交付结果");
        refresh.getStyleClass().add("pending-check");
        status.setMaxWidth(Double.MAX_VALUE);
        status.setMinWidth(0);
        HBox.setHgrow(status, Priority.ALWAYS);
        var footer = Ui.row(8, Icon.FOLDER.node(14), status, mode, refresh);
        footer.getStyleClass().add("footer");
        root.setBottom(new VBox(pending, footer));
        root.setLeft(navigation);
        tabs.setTabMaxWidth(200);
        tabs.getSelectionModel().selectedItemProperty().addListener((property, previous, next) -> {
            if (closed) return;
            route++; // A later manual tab choice supersedes an unfinished location check.
            if (previous != null) {
                Motion.cancel(previous.getContent());
                page(previous).deactivate();
            }
            releaseTools();
            if (next != null && live(next)) {
                var focus = pendingFocus == null ? page(next).location() : pendingFocus;
                activate(page(next), focus);
                if (previous != null) Motion.fade(next.getContent());
            } else {
                focused = null;
                docks();
            }
            updateCommands();
            navigation();
        });
        root.addEventFilter(javafx.scene.input.KeyEvent.KEY_RELEASED, e -> updateDirty());
        root.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, e -> Platform.runLater(this::updateDirty));
        docks();
    }

    void checkPending() {
        pending.refresh(this::reconcile, () -> status.setText("当前没有待核对的操作"));
    }

    Desktop desktop() { return desktop; }
    TabPane tabs() { return tabs; }
    ThemeManager themes() { return themes; }
    ThumbnailService thumbnails() { return thumbnails; }
    WorkspacePanes panes() { return panes; }
    private void persist() { changes = true; saveLayout.playFromStart(); }
    private void saveNow() {
        if (!changes) return;
        changes = false;
        var layout = panes.preferences(themes.current());
        (desktop == null ? runtime.remember(layout) : desktop.remember(layout)).exceptionally(failed -> {
            Platform.runLater(() -> notifyUser("本机布局保存失败", Optional.empty()));
            return null;
        });
    }

    void resetLayout() {
        navigation.reset();
        panes.reset();
        if (selected() instanceof GraphTab g) g.canvas.dots(true);
    }

    private void toggleRight() { panes.right(!panes.rightShown()); }
    private void toggleStrip() { panes.strip(!panes.stripShown()); }
    private WorkspaceTab selected() {
        var active = tabs.getSelectionModel().getSelectedItem();
        return active == null ? null : page(active);
    }

    void docks() {
        GraphTab graph = selected() instanceof GraphTab g ? g : null;
        Node strip = graph == null ? null : graph.strip();
        panes.content(!handles.isEmpty(), graph == null ? null : graph.inspector(), strip);
        bottom.setDisable(strip == null);
        right.setDisable(graph == null);
        search.setDisable(session.get().isEmpty());
        left.setDisable(session.get().isEmpty() && handles.isEmpty());
        mode.setText(graph == null ? "" : "只读图谱");
    }

    private void toggleLeft() {
        if (panes.leftShown()) {
            if (explorer != null) explorer.cancelPicker();
            panes.left(false);
        } else if (handles.isEmpty()) showExplorer();
        else panes.left(true);
    }

    /** The overview has no dock by default. Attach the shared tree only on explicit request. */
    void showExplorer() {
        var scope = session.get();
        if (scope.isEmpty()) return;
        if (explorer == null) {
            if (projectTree == null) projectTree = new ResourcesTree(runtime, this, scope.get(), focused);
            explorer = projectTree;
            explorer.select(focused);
            handles.add(explorer);
            tools.getChildren().addFirst(explorer.node());
            VBox.setVgrow(explorer.node(), Priority.ALWAYS);
            if (tools.getParent() != panes.tools) panes.tools.getChildren().setAll(tools);
            VBox.setVgrow(tools, Priority.ALWAYS);
        }
        panes.revealTools();
    }

    private void search() {
        showExplorer();
        if (explorer != null) explorer.search();
    }

    void showCategory(Kind kind) {
        showExplorer();
        if (explorer != null) {
            highlight(null);
            explorer.showCategory(kind);
        }
    }

    void showIssues(IssueKind kind) {
        session.get().ifPresent(scope -> open(EvidenceViews.at(View.IMPACT, scope, null)).thenAccept(result -> {
            if (result.status() == Status.OK && selected() instanceof ImpactTab tab) tab.setFilter(kind);
            else if (result.status() != Status.OK) failedRoute(result);
        }));
    }

    void openSample() { if (desktop != null) desktop.sample(); }
    void reveal(Path directory) { if (desktop != null) desktop.reveal(directory); }
    void copyPath(Path directory) { if (desktop != null) desktop.copyPath(directory); }

    private static final String PICK_GRAPH = "在左侧搜索并选择资产，按 Enter 打开依赖图";

    void pickerClosed() {
        if (PICK_GRAPH.equals(status.getText())) status.setText(project.getText());
    }

    private void navigateGraph() {
        if (focused != null) {
            graph(focused, null);
        } else {
            showExplorer();
            if (explorer != null) {
                explorer.chooseGraph();
                notifyUser(PICK_GRAPH, Optional.empty());
            }
        }
    }

    private void failedRoute(Result<Unit> result) {
        if (result.status() != Status.OK && result.problem().code() != Code.STALE_QUERY) {
            notifyUser("无法打开目标页面", Optional.of(result.problem()));
        }
    }

    void pick(Ref ref) {
        focused = ref;
        if (ref != null && selected() instanceof GraphTab g && g.ready() && g.scene.nodes().containsKey(ref)) {
            g.select(ref, false);
            g.canvas.center(ref);
        }
    }

    void highlight(Ref ref) {
        focused = ref;
        if (explorer != null) explorer.select(ref);
    }

    void updateDirty() {
        if (closed) return;
        for (var tab : tabs.getTabs()) {
            var glyph = (javafx.scene.layout.StackPane) tab.getGraphic();
            if (glyph != null) glyph.getChildren().getLast().setVisible(page(tab).dirty());
        }
    }

    Parent root() { return root; }
    TaskManager tasks() { return tasks; }

    void title(WorkspaceTab page, String text) {
        for (var tab : tabs.getTabs()) {
            if (tab.getUserData() == page) {
                tab.setText(text);
                tab.setTooltip(new javafx.scene.control.Tooltip(text));
                return;
            }
        }
    }

    private boolean hasEditor(PendingOperation operation) {
        return tabs.getTabs().stream().map(tab -> page(tab).location())
                .filter(l -> l.view() == View.EDIT || l.view() == View.PAGE).anyMatch(location ->
                operation.submitted() != null && operation.submitted().draft().equals(location.draft())
                || operation.asset() != null && operation.asset().equals(location.asset()));
    }

    void refreshPending() {
        if (!closed) pending.refresh();
    }

    // Only an explicit check may ask the coordinator to recover a local interrupted write.
    private void reconcile(Session expected) {
        if (busy() || exiting || !tasks.pauseIfIdle()) {
            status.setText("请等待当前作业结束后再核对");
            return;
        }
        reconciling = true;
        root.setDisable(true);
        status.setText("正在核实原操作及提交记录…");
        runtime.reconcile(expected).whenCompleteAsync((result, error) -> {
            reconciling = false;
            if (closed) return;
            root.setDisable(false);
            if (!session.get().equals(Optional.of(expected))) return;
            tasks.resume();
            status.setText(error == null && result.status() == Status.OK
                    ? "已重新读取操作记录，请核对结果" : "暂时无法核实，请保留输入并稍后核对");
            refreshPending();
        }, Platform::runLater);
    }

    void refreshSession() {
        if (closed) return;
        leaving = false;
        root.setDisable(false);
        tasks.resume();
        jobs.getItems().clear();
        jobItems.clear();
        jobs.hide();
        var active = session.get();
        if (!active.equals(previousSession)) {
            dropTree();
            thumbnails.clear();
            active.ifPresent(scope -> invalidations = runtime.events().subscribe(active,
                    Set.of(org.panelweft.api.Topic.ISSUES_CHANGED), e -> thumbnails.invalidateCache()));
            focused = null;
            previousSession = active;
        }
        project.setText("");
        for (var tab : List.copyOf(tabs.getTabs())) {
            var owner = page(tab).location().session();
            if (owner != null && active.filter(owner::equals).isEmpty()) remove(tab);
        }
        active.ifPresent(owner -> tasks.jobs(new Query(owner, UUID.randomUUID()))
                .thenAccept(result -> {
                    if (result.status() == Status.OK) result.value().forEach(this::showJob);
                }));
        status.setText(active.isPresent() ? "项目已打开" : "未打开项目");
        active.ifPresent(owner -> runtime.current().thenAcceptAsync(result -> {
            if (result.status() == Status.OK && session.get().equals(active)) {
                result.value().ifPresent(c -> {
                    project.setText(c.project().name());
                    project.setTooltip(new javafx.scene.control.Tooltip(c.project().name()));
                    status.setText(c.project().name());
                });
            }
        }, Platform::runLater));
        buildNavigation();
        updateCommands();
        refreshPending();
    }

    @Override public void register(List<NavigationContribution> entries, List<ToolPaneProvider> panes,
                                   List<TabProvider> providers) {
        registry.register(entries, panes, providers);
        buildNavigation();
    }

    private static Icon icon(View view) {
        return switch (view) {
            case PROJECTS -> Icon.HOME;
            case LIBRARY -> Icon.FOLDER;
            case EDIT -> Icon.EDIT;
            case HISTORY, COMPARE -> Icon.HISTORY;
            case TRACE -> Icon.GRAPH;
            case IMPACT -> Icon.REVIEW;
            case PLAN -> Icon.PLAN;
            case GENERATE, TASK -> Icon.GENERATE;
            case CANDIDATE, FRAME -> Icon.IMAGE;
            case PAGE, EXPORT -> Icon.PAGE;
            case SETTINGS -> Icon.SETTINGS;
        };
    }

    private void buildNavigation() {
        navigation.begin();
        var scope = session.get();
        if (scope.isEmpty()) return;
        navigation.add("overview", "概览", Icon.HOME, "项目概览",
                () -> open(StartViews.overview(scope.get())).thenAccept(this::failedRoute));
        var entries = new ArrayList<NavigationContribution>();
        for (var entry : registry.entries()) {
            if (entry.visible(scope)) entries.add(entry);
        }
        var library = entries.stream().filter(e -> e.destination(scope).view() == View.LIBRARY)
                .findFirst().orElse(null);
        entries.remove(library);
        navigation.add("library", "资产库", Icon.FOLDER, "资产库", () -> {
            if (registered(View.LIBRARY) && library != null) {
                open(library.destination(scope)).thenAccept(this::failedRoute);
            } else if (explorer != null && panes.leftShown()) toggleLeft();
            else showExplorer();
        });
        navigation.add("graph", "依赖图", Icon.GRAPH, "资产依赖图", this::navigateGraph);
        contribution(entries, scope, "impact", "变更", Set.of(View.IMPACT));
        contribution(entries, scope, "plan", "计划", Set.of(View.PLAN));
        contribution(entries, scope, "generate", "AI 生成", Set.of(View.TASK, View.GENERATE));
        contribution(entries, scope, "page", "排版", Set.of(View.PAGE));
        for (var entry : entries) {
            var view = entry.destination(scope).view();
            if (view != View.PROJECTS && view != View.SETTINGS) {
                addEntry(scope, entry, "extra-" + entry.key(), entry.label(), view);
            }
        }
        navigation();
    }

    private void contribution(List<NavigationContribution> entries, Optional<Session> scope,
                              String id, String text, Set<View> views) {
        var item = entries.stream().filter(e -> views.contains(e.destination(scope).view())).findFirst();
        item.ifPresent(entry -> {
            entries.remove(entry);
            addEntry(scope, entry, id, text, entry.destination(scope).view());
        });
    }

    private void addEntry(Optional<Session> scope, NavigationContribution entry, String id, String text, View view) {
        Runnable action = registered(view) ? () -> open(entry.destination(scope)).thenAccept(this::failedRoute) : null;
        navigation.add(id, text, icon(view), entry.label(), action);
    }

    private void navigation() {
        if (closed) return;
        var tab = selected();
        navigation.select(tab == null ? null : tab.location().view(), explorer != null && panes.leftShown());
        ActivityBar.mark(left, "active-pane", panes.leftShown());
        ActivityBar.mark(right, "active-pane", panes.rightShown());
        ActivityBar.mark(bottom, "active-pane", panes.stripShown());
    }

    private void showJobs(Button origin) {
        if (jobs.isShowing()) jobs.hide();
        else {
            if (jobItems.isEmpty()) jobs.getItems().setAll(unavailable("当前没有后台任务"));
            jobs.show(origin, Side.RIGHT, 2, 0);
        }
    }

    private void toggleTheme() {
        themes.set(themes.current() == Theme.LIGHT ? Theme.DARK : Theme.LIGHT);
    }

    private static MenuItem command(String name, Icon glyph, Runnable run) {
        var item = new MenuItem(name, glyph.node());
        item.setOnAction(e -> run.run());
        return item;
    }

    private MenuBar menu() {
        var file = new Menu("文件");
        if (desktop != null) {
            var create = command("新建项目…", Icon.PLUS, desktop::create);
            create.setAccelerator(KeyCombination.keyCombination("Shortcut+N"));
            var open = command("打开项目…", Icon.FOLDER, desktop::open);
            open.setAccelerator(KeyCombination.keyCombination("Shortcut+O"));
            file.getItems().addAll(command("欢迎窗口", Icon.PROJECT, desktop::welcome), create, open,
                    command("打开示例项目…", Icon.BOOK, desktop::sample), new SeparatorMenuItem());
        }
        file.getItems().addAll(command("授权输出目录…", Icon.FOLDER, this::authorizeOutput),
                new SeparatorMenuItem(), closeTab);
        if (desktop != null) {
            file.getItems().addAll(command("关闭项目", Icon.CLOSE, () -> desktop.close(this)),
                    command("退出 PanelWeft", Icon.ARROW, desktop::quit));
        }
        closeTab.setGraphic(Icon.CLOSE.node());
        closeTab.setDisable(true);
        closeTab.setAccelerator(KeyCombination.keyCombination("Shortcut+W"));
        closeTab.setOnAction(event -> requestClose(tabs.getSelectionModel().getSelectedItem()));
        var edit = new Menu("编辑");
        edit.getItems().addAll(action(TabAction.SAVE, "保存", "Shortcut+S"),
                action(TabAction.UNDO, "撤销", "Shortcut+Z"), action(TabAction.REDO, "重做", "Shortcut+Shift+Z"));
        edit.setOnShowing(event -> updateCommands());
        var view = new Menu("视图");
        var attributes = command("显示或隐藏属性", Icon.RIGHT, this::toggleRight);
        attributes.disableProperty().bind(right.disableProperty());
        var strip = command("显示或隐藏图片预览", Icon.BOTTOM, this::toggleStrip);
        strip.disableProperty().bind(bottom.disableProperty());
        var toggle = command("切换浅色或深色主题", Icon.MOON, this::toggleTheme);
        var panel = command("显示或隐藏工具面板", Icon.LEFT, this::toggleLeft);
        panel.disableProperty().bind(left.disableProperty());
        panel.setAccelerator(KeyCombination.keyCombination("Shortcut+B"));
        var overview = command("项目概览", Icon.HOME, () -> session.get().ifPresent(
                scope -> open(StartViews.overview(scope)).thenAccept(this::failedRoute)));
        overview.setAccelerator(KeyCombination.keyCombination("Shortcut+1"));
        view.getItems().addAll(overview, command("资产依赖图", Icon.GRAPH, this::navigateGraph),
                new SeparatorMenuItem(), panel, attributes, strip,
                command("切换标准或紧凑导航栏", Icon.LEFT, navigation::toggleMode),
                toggle, command("恢复默认布局", Icon.LAYOUT, this::resetLayout));
        var tool = new Menu("工具");
        var find = command("搜索项目资源", Icon.SEARCH, this::search);
        find.setAccelerator(KeyCombination.keyCombination("Shortcut+Shift+F"));
        find.disableProperty().bind(search.disableProperty());
        tool.getItems().addAll(find, command("核对操作", Icon.REFRESH, this::checkPending),
                command("工作台设置", Icon.SETTINGS, () -> open(StartViews.SETTINGS)));
        var help = new Menu("帮助");
        help.getItems().add(command("工作台快捷键", Icon.BOOK, () -> {
            var dialog = new Alert(Alert.AlertType.INFORMATION);
            dialog.setTitle("PanelWeft");
            dialog.initOwner(root.getScene().getWindow());
            dialog.setHeaderText("工作台快捷键");
            dialog.setGraphic(Icon.BOOK.node(24));
            dialog.setContentText(java.util.stream.Stream.of(file, edit, view, tool)
                    .flatMap(m -> m.getItems().stream()).filter(i -> i.getAccelerator() != null)
                    .map(i -> i.getAccelerator().getDisplayText() + "      " + i.getText())
                    .collect(java.util.stream.Collectors.joining("\n")));
            dialog.show();
        }));
        return new MenuBar(file, edit, view, tool, help);
    }

    private void authorizeOutput() {
        session.get().ifPresent(scope -> {
            var picker = new DirectoryChooser();
            picker.setTitle("选择本次会话允许发布 PNG 的目录");
            var directory = picker.showDialog(root.getScene().getWindow());
            if (directory == null || !acceptingWork()) return;
            runtime.authorizeOutput(scope, directory.toPath()).whenCompleteAsync((reply, error) -> {
                if (closed || session.get().filter(scope::equals).isEmpty()) return;
                if (error != null) notifyUser("授权失败，请检查目录访问权限", Optional.empty());
                else if (reply.status() != Status.OK) notifyUser("授权输出目录失败", Optional.of(reply.problem()));
                else notifyUser("本次会话已授权输出到 " + directory.getName(), Optional.empty());
            }, Platform::runLater);
        });
    }

    private static MenuItem unavailable(String text) {
        var item = new MenuItem(text);
        item.setDisable(true);
        return item;
    }

    private MenuItem action(TabAction action, String text, String accelerator) {
        var item = unavailable(text);
        item.setGraphic(switch (action) {
            case SAVE -> Icon.SAVE.node();
            case UNDO -> Icon.UNDO.node();
            case REDO -> Icon.REDO.node();
        });
        actions.put(action, item);
        item.setAccelerator(KeyCombination.keyCombination(accelerator));
        item.setOnAction(event -> {
            var tab = tabs.getSelectionModel().getSelectedItem();
            if (leaving || tab == null || !page(tab).enabled().contains(action) || !executing.add(tab)) return;
            updateCommands();
            CompletionStage<Result<Unit>> operation;
            try {
                operation = page(tab).execute(action);
            } catch (RuntimeException error) {
                operation = CompletableFuture.failedFuture(error);
            }
            operation.whenCompleteAsync((result, error) -> {
                executing.remove(tab);
                if (closed || tab != tabs.getSelectionModel().getSelectedItem() || !live(tab)) return;
                if (error != null) status.setText(Feedback.describe(Code.INTERNAL));
                else if (result.status() != Status.OK) status.setText(Feedback.describe(result.problem().code()));
                updateCommands();
            }, Platform::runLater);
        });
        return item;
    }

    private void updateCommands() {
        var tab = tabs.getSelectionModel().getSelectedItem();
        boolean busy = leaving || tab == null || executing.contains(tab) || !tab.isClosable();
        closeTab.setDisable(busy);
        actions.forEach((action, item) -> item.setDisable(busy || !page(tab).enabled().contains(action)));
    }

    private static WorkspaceTab page(Tab tab) {
        return (WorkspaceTab) tab.getUserData();
    }

    @Override public CompletionStage<Result<Unit>> open(Location target) {
        return open(target, null, () -> true);
    }

    CompletionStage<Result<Unit>> openGraph(Location target) {
        if (target.view() != View.TRACE || target.session() == null || target.exact() == null) {
            return failure(Code.INVALID_ARGUMENT, "请指定依赖图的资产版本");
        }
        return route(target, null, () -> true, true);
    }

    // A plan tab also knows the revision on screen. Keep it through the last check before activation.
    CompletionStage<Result<Unit>> open(Location target, Long revision, BooleanSupplier current) {
        return route(target, revision, current, false);
    }

    private CompletionStage<Result<Unit>> route(Location target, Long revision, BooleanSupplier current,
                                                boolean graph) {
        long ticket = ++route;
        if (target.session() == null || target.view() == View.PROJECTS || !registered(target.view())
                || !session.get().equals(Optional.of(target.session()))) return open(target, graph, null);
        return RouteChecks.check(runtime, target, revision).thenComposeAsync(code -> {
            if (ticket != route || !current.getAsBoolean()) return failure(Code.STALE_QUERY, "已切换到另一请求");
            if (code != null) return failure(code, Feedback.describe(code));
            return open(target, graph, null);
        }, Platform::runLater);
    }

    void plan(List<org.panelweft.api.Issue> scope) {
        if (scope.isEmpty()) return;
        session.get().ifPresent(owner -> open(EvidenceViews.at(View.PLAN, owner, null)).thenAccept(result -> {
            if (result.status() == Status.OK && selected() instanceof PlanTab tab) tab.choose(scope);
            else notifyUser("未能打开更新计划", Optional.empty());
        }));
    }

    boolean registered(View view) { return registry.provider(view) != null; }

    // TRACE owns the data identity. The local presentation mode never enters the shared Location.
    void graph(Ref center, org.panelweft.api.Issue issue) { graph(center, issue, null); }

    void graph(Ref center, org.panelweft.api.Issue issue, UUID plan) {
        route++;
        session.get().ifPresent(scope -> open(EvidenceViews.at(View.TRACE, scope, center), true, issue)
                .thenAccept(result -> {
                    if (result.status() != Status.OK) notifyUser("无法打开依赖图", Optional.of(result.problem()));
                    else if (selected() instanceof GraphTab tab) tab.plan(plan);
                }));
    }

    private CompletionStage<Result<Unit>> open(Location target, boolean graph, org.panelweft.api.Issue issue) {
        if (leaving) return failure(Code.STATE_CONFLICT, "正在切换项目");
        if (closed || (target.session() != null && !session.get().equals(Optional.of(target.session())))) {
            return failure(Code.SESSION_INVALID, "项目会话已失效");
        }
        if (target.view() == View.TRACE && target.exact() == null) {
            return failure(Code.INVALID_ARGUMENT, "请指定需要追溯的资产版本");
        }
        if (target.view() == View.COMPARE && target.compareWith() == null
                || target.view() == View.HISTORY && target.asset() == null && target.exact() == null) {
            return failure(Code.INVALID_ARGUMENT, "请指定要查看的资产和版本");
        }
        if (target.view() == View.PROJECTS) {
            if (target.session() == null) {
                if (desktop == null) return failure(Code.STATE_CONFLICT, "未连接欢迎窗口");
                desktop.welcome();
                return success(Unit.DONE);
            }
            if (!target.equals(StartViews.overview(target.session()))) {
                return failure(Code.INVALID_ARGUMENT, "概览只能定位到当前项目");
            }
        }
        var provider = registry.provider(target.view());
        if (provider == null) return failure(Code.STATE_CONFLICT, "该视图尚未接入");
        for (var tab : tabs.getTabs()) {
            var existing = page(tab);
            if (graph != (existing instanceof GraphTab)) continue;
            if (ViewRegistry.sameTab(existing.location(), target)) {
                if (existing instanceof GraphTab diagram) diagram.focus(issue);
                if (tab == tabs.getSelectionModel().getSelectedItem()) {
                    existing.activate(target);
                    if (existing instanceof HistoryTab history) highlight(history.resumeAt().exact());
                    else if (target.exact() != null) highlight(target.exact());
                    updateCommands();
                } else {
                    // The selection listener performs exactly one activation at the requested slot.
                    pendingFocus = target;
                    try {
                        tabs.getSelectionModel().select(tab);
                    } finally {
                        pendingFocus = null;
                    }
                }
                return success(Unit.DONE);
            }
        }
        WorkspaceTab created = null;
        try {
            created = graph ? new GraphTab(runtime, this, target, issue) : provider.create(target);
            var title = switch (target.view()) {
                case PROJECTS -> "项目概览";
                case SETTINGS -> "工作台设置";
                case IMPACT -> target.exact() == null ? "影响清单" : "复核记录";
                case TRACE -> graph ? "依赖图" : "依赖追溯";
                case LIBRARY -> "资产";
                case EDIT -> "编辑";
                case HISTORY -> "版本历史";
                case COMPARE -> "版本比较";
                case GENERATE -> "生成";
                case PLAN -> "更新计划";
                case TASK -> "任务";
                case FRAME -> "画格";
                case CANDIDATE -> "候选";
                case PAGE -> "排版";
                case EXPORT -> "导出";
            };
            var tab = new Tab(title, created.content());
            tab.setUserData(created);
            var dot = new javafx.scene.shape.Circle(3);
            dot.getStyleClass().add("unsaved");
            dot.setVisible(created.dirty());
            if (created instanceof EvidenceTab evidence) {
                evidence.deliveryBusyProperty().addListener((p, before, next) -> updateDirty());
            }
            var graphic = new javafx.scene.layout.StackPane((graph ? Icon.GRAPH
                    : target.view() == View.TRACE ? Icon.HISTORY : icon(target.view())).node(), dot);
            javafx.scene.layout.StackPane.setAlignment(dot, javafx.geometry.Pos.TOP_RIGHT);
            tab.setGraphic(graphic);
            tab.setTooltip(new javafx.scene.control.Tooltip(title));
            tab.setOnCloseRequest(event -> {
                event.consume();
                requestClose(tab);
            });
            tabs.getTabs().add(tab);
            tabs.getSelectionModel().select(tab);
            return success(Unit.DONE);
        } catch (RuntimeException error) {
            if (created != null) created.close();
            status.setText("视图加载失败");
            return failure(Code.INTERNAL, status.getText());
        }
    }

    private void activate(WorkspaceTab tab, Location target) {
        focused = tab instanceof GraphTab graph ? graph.selected : target.exact();
        tab.activate(target);
        if (tab instanceof HistoryTab history) focused = history.resumeAt().exact();
        context.setText(tab instanceof GraphTab ? " /  资产依赖图" : switch (target.view()) {
            case TRACE -> " /  依赖追溯";
            case IMPACT -> " /  变更清单";
            default -> "";
        });
        for (var provider : registry.panes()) {
            if (target.view() == View.PROJECTS || !provider.supports(target)) continue;
            var handle = provider.key().equals("app.resources") && projectTree != null
                    ? projectTree : provider.create(target);
            handles.add(handle);
            if (handle instanceof ResourcesTree tree) {
                projectTree = explorer = tree;
                tree.select(focused);
            }
            tools.getChildren().add(handle.node());
            VBox.setVgrow(handle.node(), Priority.ALWAYS);
        }
        panes.tools.getChildren().setAll(tools);
        VBox.setVgrow(tools, Priority.ALWAYS);
        docks();
    }

    private void releaseTools() {
        if (explorer != null) explorer.cancelPicker();
        explorer = null;
        panes.content(false, null, null);
        context.setText("");
        tools.getChildren().clear();
        handles.stream().filter(handle -> handle != projectTree).forEach(PaneHandle::close);
        handles.clear();
    }

    private void dropTree() {
        if (invalidations != null) invalidations.close();
        if (projectTree != null) projectTree.close();
        projectTree = explorer = null;
    }

    private boolean live(Tab tab) {
        var owner = page(tab).location().session();
        return !closed && tabs.getTabs().contains(tab) && (owner == null || session.get().filter(owner::equals).isPresent());
    }

    private CompletionStage<Boolean> ready(List<Tab> selected) {
        var pages = selected.stream().map(FxWorkbench::page).toList();
        var checks = new LeaveChecks(Platform::runLater,
                () -> !closed && selected.stream().allMatch(this::live),
                target -> {
                    var tab = selected.stream().filter(item -> page(item) == target).findFirst().orElseThrow();
                    String owner = project.getText().isBlank() ? "" : "项目「" + project.getText() + "」中";
                    return confirm("放弃编辑", "确定放弃" + owner + "标签页「" + tab.getText() + "」尚未保存的修改？");
                });
        return checks.prepare(pages);
    }

    private void remove(Tab tab) {
        tabs.getTabs().remove(tab);
        page(tab).close();
    }

    private void requestClose(Tab tab) {
        if (leaving || tab == null || !tab.isClosable() || executing.contains(tab)) return;
        tab.setClosable(false);
        updateCommands();
        ready(List.of(tab)).thenAccept(allowed -> {
            if (!live(tab)) return;
            tab.setClosable(true);
            if (allowed) remove(tab);
            else status.setText("请先核对当前页的编辑与保存结果");
            updateCommands();
        });
    }

    CompletionStage<Boolean> prepareExit() {
        if (busy() || exiting) return CompletableFuture.completedFuture(false);
        exiting = true;
        var active = session.get();
        CompletionStage<Boolean> closing = active.isPresent()
                ? runtime.projects().close(active.get()).thenApply(result -> result.status() == Status.OK)
                : ready(List.copyOf(tabs.getTabs())).thenApply(allowed ->
                        allowed && !busy() && session.get().isEmpty() && tasks.pauseIfIdle());
        return closing.whenCompleteAsync((result, error) -> exiting = false, Platform::runLater);
    }

    private boolean busy() {
        return closed || leaving || reconciling || !executing.isEmpty()
                || tabs.getTabs().stream().anyMatch(tab -> !tab.isClosable());
    }

    boolean acceptingWork() { return !busy() && !exiting; }

    @Override public CompletionStage<Result<Unit>> prepareLeave(Session expected) {
        if (!session.get().equals(Optional.of(expected))) {
            return failure(Code.SESSION_INVALID, "没有对应的项目会话");
        }
        if (busy()) return failure(Code.STATE_CONFLICT, "请等待当前操作结束");
        leaving = true;
        updateCommands();
        var selected = tabs.getTabs().stream()
                .filter(tab -> exiting || expected.equals(page(tab).location().session())).toList();
        // Don't discard input when an already-running task or an unknown write prevents leaving.
        // Check again after the pages have had an opportunity to save.
        return runtime.projects().pending(Optional.of(expected)).thenComposeAsync(pending ->
                LeaveChecks.settled(pending) && tasks.idle() && session.get().equals(Optional.of(expected))
                        ? ready(selected) : CompletableFuture.completedFuture(false), Platform::runLater)
                .thenCompose(allowed -> {
            if (!allowed) return CompletableFuture.completedFuture(false);
            return runtime.projects().pending(Optional.of(expected)).thenApply(LeaveChecks::settled);
        }).handleAsync((allowed, error) -> {
            if (error != null || !allowed || !session.get().equals(Optional.of(expected)) || closed
                    || selected.stream().anyMatch(tab -> !live(tab) || page(tab).dirty()) || !tasks.pauseIfIdle()) {
                leaving = false;
                updateCommands();
                return Feedback.<Unit>failed(Code.STATE_CONFLICT);
            }
            root.setDisable(true);
            return new Result<>(Status.OK, Unit.DONE, null);
        }, Platform::runLater);
    }

    @Override public CompletionStage<Result<Boolean>> confirm(String title, String prompt) {
        var dialog = Ui.confirmation(root.getScene().getWindow(), title, prompt);
        var answer = new CompletableFuture<Result<Boolean>>();
        dialog.setOnHidden(event -> answer.complete(new Result<>(Status.OK,
                dialog.getResult() == ButtonType.YES, null)));
        dialog.show();
        return answer;
    }

    @Override public void notifyUser(String message, Optional<Problem> reason) {
        if (closed) return;
        status.setText(reason.map(p -> Feedback.describe(p.code())).orElse(message));
        status.setTooltip(new javafx.scene.control.Tooltip(reason.map(p -> message + " · " + p.diagnostic()).orElse(message)));
        updateDirty();
    }

    @Override public void showJob(JobView job) {
        if (!closed && session.get().filter(job.session()::equals).isPresent()) {
            if (jobItems.isEmpty()) jobs.getItems().clear();
            var item = jobItems.computeIfAbsent(job.job(), id -> {
                var button = new MenuItem();
                button.setOnAction(event -> tasks.cancel(job.session(), id));
                jobs.getItems().add(button);
                return button;
            });
            var progress = job.progress();
            String detail = switch (job.state()) {
                case QUEUED, RUNNING -> progress.stage() + (progress.total() == null ? ""
                        : " " + progress.completed() + "/" + progress.total());
                case CANCELLING -> "正在取消";
                case CANCELLED -> "已取消";
                case COMPLETED -> "已完成";
                case FAILED -> job.message() == null ? "未完成，请核对" : job.message();
            };
            boolean cancel = job.cancellable() && switch (job.state()) {
                case QUEUED, RUNNING -> true;
                default -> false;
            };
            String text = job.label() + " · " + detail;
            item.setDisable(!cancel);
            item.setText(text + (cancel ? "　取消" : ""));
            status.setText(text);
        }
    }

    static <T> CompletionStage<Result<T>> success(T value) {
        return CompletableFuture.completedFuture(new Result<>(Status.OK, value, null));
    }

    static <T> CompletionStage<Result<T>> failure(Code code, String message) {
        var problem = new Problem(code, message, null, UUID.randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null);
        return CompletableFuture.completedFuture(new Result<>(Status.FAILED, null, problem));
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        saveLayout.stop();
        saveNow();
        pending.clear();
        jobs.hide();
        navigation.close();
        if (desktop != null) desktop.themeProperty().removeListener(globalTheme);
        tasks.close();
        var selected = tabs.getSelectionModel().getSelectedItem();
        if (selected != null) page(selected).deactivate();
        releaseTools();
        tabs.getTabs().forEach(tab -> {
            Motion.cancel(tab.getContent());
            page(tab).close();
        });
        tabs.getTabs().clear();
        dropTree();
        thumbnails.close();
        themes.close();
    }
}

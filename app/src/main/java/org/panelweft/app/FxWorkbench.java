package org.panelweft.app;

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
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.panelweft.api.Code;
import org.panelweft.api.JobView;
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
    private final MenuButton jobs = new MenuButton("后台任务");
    private final Map<UUID, MenuItem> jobItems = new HashMap<>();
    private final PendingPanel pending;
    private final Set<Tab> executing = new HashSet<>();
    private final ViewRegistry registry = new ViewRegistry();
    private final BorderPane root = new BorderPane();
    private final VBox tools = new VBox();
    private final VBox navigation = new VBox(6);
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

    FxWorkbench(ProjectRuntime runtime) {
        this.runtime = runtime;
        this.session = runtime::session;
        runtime.confirmDetach(() -> confirm("生成任务仍待核对",
                "请求可能已执行并计费，离开后原图可能无法取回。仅在本地任务已停稳时继续离开？"));
        themes = new ThemeManager(root, runtime.layout().theme());
        thumbnails = new ThumbnailService(runtime.queries(), runtime.resources(), session);
        panes = new WorkspacePanes(tabs, runtime.layout(), this::persist);
        saveLayout.setOnFinished(e -> saveNow());
        themes.themeProperty().addListener((p, before, after) -> {
            persist();
            navigation();
        });
        tasks = new LocalTaskManager(session, Platform::runLater, this::showJob);
        pending = new PendingPanel(runtime, this::hasEditor);
        var brand = Ui.label("PanelWeft", "brand");
        brand.setGraphic(Icon.PROJECT.node(20));
        project.setMinWidth(0);
        project.setMaxWidth(260);
        context.setMinWidth(0);
        context.setMaxWidth(290);
        var bar = Ui.row(8, brand, menu(), Ui.spacer(), project, context, Ui.spacer(), search,
                Ui.icon(Icon.LEFT, "显示或隐藏资源面板", () -> panes.left(!panes.leftShown())), right, bottom);
        bar.getStyleClass().add("app-bar");
        root.setTop(bar);
        root.setCenter(panes);
        var refresh = Ui.icon(Icon.REFRESH, "核对操作与待交付结果", this::checkPending);
        jobs.setDisable(true);
        jobs.visibleProperty().bind(jobs.disableProperty().not());
        jobs.managedProperty().bind(jobs.visibleProperty());
        jobs.setGraphic(Icon.CLOCK.node(14));
        status.setMaxWidth(Double.MAX_VALUE);
        status.setMinWidth(0);
        HBox.setHgrow(status, Priority.ALWAYS);
        var footer = Ui.row(8, Icon.FOLDER.node(14), status, mode, jobs, refresh);
        footer.getStyleClass().add("footer");
        root.setBottom(new VBox(pending, footer));
        navigation.getStyleClass().add("navigation");
        root.setLeft(navigation);
        tabs.setTabMaxWidth(200);
        tabs.getSelectionModel().selectedItemProperty().addListener((property, previous, next) -> {
            if (closed) return;
            route++; // A later manual tab choice supersedes an unfinished location check.
            if (previous != null) page(previous).deactivate();
            releaseTools();
            if (next != null && live(next)) {
                var focus = pendingFocus == null ? page(next).location() : pendingFocus;
                activate(page(next), focus);
            } else docks();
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

    ThemeManager themes() { return themes; }
    ThumbnailService thumbnails() { return thumbnails; }
    WorkspacePanes panes() { return panes; }
    private void persist() { changes = true; saveLayout.playFromStart(); }
    private void saveNow() {
        if (!changes) return;
        changes = false;
        runtime.remember(panes.preferences(themes.current())).exceptionally(failed -> {
            Platform.runLater(() -> notifyUser("本机布局保存失败", Optional.empty()));
            return null;
        });
    }

    void resetLayout() {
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
        search.setDisable(explorer == null);
        mode.setText(graph == null ? "" : "只读图谱");
    }

    private void search() {
        if (explorer == null) return;
        panes.left(true);
        explorer.search();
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
        jobs.setDisable(true);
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
        navigation();
        updateCommands();
        refreshPending();
    }

    @Override public void register(List<NavigationContribution> entries, List<ToolPaneProvider> panes,
                                   List<TabProvider> providers) {
        registry.register(entries, panes, providers);
        navigation();
    }

    private static Icon icon(View view) {
        return switch (view) {
            case PROJECTS -> Icon.FOLDER;
            case LIBRARY -> Icon.BOOK;
            case EDIT -> Icon.EDIT;
            case HISTORY, COMPARE -> Icon.HISTORY;
            case TRACE -> Icon.GRAPH;
            case IMPACT -> Icon.CLOCK;
            case PLAN -> Icon.LAYOUT;
            case GENERATE, TASK -> Icon.PLAY;
            case CANDIDATE, FRAME -> Icon.IMAGE;
            case PAGE, EXPORT -> Icon.PAGE;
            case SETTINGS -> Icon.SETTINGS;
        };
    }

    private Button nav(Icon glyph, String title, boolean current, Runnable action) {
        var b = Ui.describe(new Button("", glyph.node(20)), title);
        b.getStyleClass().add("nav-item");
        if (current) b.getStyleClass().add("selected");
        b.setOnAction(e -> {
            if (current && !handles.isEmpty()) panes.left(!panes.leftShown());
            else action.run();
        });
        return b;
    }

    private void navigation() {
        navigation.getChildren().clear();
        var active = selected();
        var actual = active == null ? null : active.location().view();
        Button settings = null;
        for (var entry : registry.entries()) {
            if (!entry.visible(session.get())) continue;
            var target = entry.destination(session.get());
            var b = nav(icon(target.view()), entry.label(), target.view() == actual, () -> {
                if (registered(target.view())) open(entry.destination(session.get()));
                else if (target.view() == View.LIBRARY) {
                    if (explorer == null) open(EvidenceViews.at(View.IMPACT, session.get().orElseThrow(), null));
                    else panes.left(!panes.leftShown());
                    notifyUser("资产库编辑器尚未接入，可在项目资源中查看历史与引用", Optional.empty());
                } else notifyUser(entry.label() + "尚未接入，当前项目及编辑内容已保留", Optional.empty());
            });
            if (target.view() == View.SETTINGS) { settings = b; continue; }
            navigation.getChildren().add(b);
            if (target.view() == View.LIBRARY && session.get().isPresent()) {
                navigation.getChildren().add(nav(Icon.GRAPH, "资产依赖图", active instanceof GraphTab, () -> {
                    if (focused != null) graph(focused, null);
                    else {
                        if (explorer == null) open(EvidenceViews.at(View.IMPACT, session.get().orElseThrow(), null));
                        search();
                        notifyUser("请在项目资源中选择资产，再打开依赖图", Optional.empty());
                    }
                }));
            }
        }
        var filler = new javafx.scene.layout.Region();
        VBox.setVgrow(filler, Priority.ALWAYS);
        navigation.getChildren().add(filler);
        var toggle = nav(themes.current() == Theme.LIGHT ? Icon.MOON : Icon.SUN, "切换浅色或深色主题", false,
                this::toggleTheme);
        navigation.getChildren().add(toggle);
        if (settings != null) navigation.getChildren().add(settings);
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
        var home = command("新建或打开项目", Icon.FOLDER, () -> open(StartViews.HOME));
        home.setAccelerator(KeyCombination.keyCombination("Shortcut+O"));
        file.getItems().addAll(home, closeTab);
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
        var left = command("显示或隐藏工具面板", Icon.LEFT, () -> panes.left(!panes.leftShown()));
        left.setAccelerator(KeyCombination.keyCombination("Shortcut+B"));
        view.getItems().addAll(left, attributes, strip, toggle, command("恢复默认布局", Icon.LAYOUT, this::resetLayout));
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

    // A plan tab also knows the revision on screen. Keep it through the last check before activation.
    CompletionStage<Result<Unit>> open(Location target, Long revision, BooleanSupplier current) {
        long ticket = ++route;
        if (target.session() == null || !registered(target.view()) || target.session() != null
                && !session.get().equals(Optional.of(target.session()))) return open(target, false, null);
        return RouteChecks.check(runtime, target, revision).thenComposeAsync(code -> {
            if (ticket != route || !current.getAsBoolean()) return failure(Code.STALE_QUERY, "已切换到另一请求");
            if (code != null) return failure(code, Feedback.describe(code));
            return open(target, false, null);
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
        var provider = registry.provider(target.view());
        if (provider == null) return failure(Code.STATE_CONFLICT, "该视图尚未接入");
        for (var tab : tabs.getTabs()) {
            var existing = page(tab);
            if (graph != (existing instanceof GraphTab)) continue;
            if (ViewRegistry.sameTab(existing.location(), target)) {
                if (existing instanceof GraphTab diagram) diagram.focus(issue);
                if (tab == tabs.getSelectionModel().getSelectedItem()) {
                    existing.activate(target);
                    if (target.exact() != null) highlight(target.exact());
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
                case PROJECTS -> "项目";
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
        tab.activate(target);
        focused = target.exact() != null ? target.exact() : focused;
        if (target.session() == null) focused = null;
        context.setText(tab instanceof GraphTab ? " /  资产依赖图" : switch (target.view()) {
            case TRACE -> " /  依赖追溯";
            case IMPACT -> " /  变更清单";
            default -> "";
        });
        for (var provider : registry.panes()) {
            if (!provider.supports(target)) continue;
            var handle = provider.key().equals("app.resources") && projectTree != null
                    ? projectTree : provider.create(target);
            handles.add(handle);
            if (handle instanceof ResourcesTree tree) {
                projectTree = explorer = tree;
                if (focused != null) tree.select(focused);
            }
            tools.getChildren().add(handle.node());
            VBox.setVgrow(handle.node(), Priority.ALWAYS);
        }
        panes.tools.getChildren().setAll(tools);
        VBox.setVgrow(tools, Priority.ALWAYS);
        docks();
    }

    private void releaseTools() {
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
                page -> confirm("放弃编辑", "确定放弃此标签页尚未保存的修改？"));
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
        return ready(selected).thenCompose(allowed -> {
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
            var item = jobItems.computeIfAbsent(job.job(), id -> {
                var button = new MenuItem();
                button.setOnAction(event -> tasks.cancel(job.session(), id));
                jobs.getItems().add(button);
                return button;
            });
            jobs.setDisable(false);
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
        tasks.close();
        var selected = tabs.getSelectionModel().getSelectedItem();
        if (selected != null) page(selected).deactivate();
        releaseTools();
        tabs.getTabs().forEach(tab -> page(tab).close());
        tabs.getTabs().clear();
        dropTree();
        thumbnails.close();
        themes.close();
    }
}

package org.panelweft.app;

import java.nio.file.Path;
import java.util.EnumMap;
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
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ChangeListener;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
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
import org.panelweft.api.Action;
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
import org.panelweft.api.Topic;
import org.panelweft.generation.page.PageTab;
import org.panelweft.generation.plan.PlanWorkflow;
import org.panelweft.generation.workspace.GenerationWorkspace;
import org.panelweft.api.Unit;
import org.panelweft.ui.*;
import org.panelweft.editor.ui.EditTab;

/** One window. Registration, tab lifecycle and UI callbacks belong to the FX thread. */
final class FxWorkbench implements Workbench, AutoCloseable {
    private final ProjectRuntime runtime;
    private final Supplier<Optional<Session>> session;
    private final LocalTaskManager tasks;
    private final Desktop desktop;
    private final ChangeListener<Theme> globalTheme;
    private final BottomPanel activity;
    private final PendingPanel pending;
    private final Set<Tab> executing = new HashSet<>();
    private final ViewRegistry registry = new ViewRegistry();
    private final BorderPane root = new BorderPane();
    private SidePanels panels;
    private Node inspector;
    private final RecentGraphs recent = new RecentGraphs();
    private final ActivityBar navigation;
    private final TabPane tabs = new TabPane();
    private final Label status = StartViews.label("未打开项目", "status");
    private final EmptyEditor editor = new EmptyEditor(tabs, this::overview, this::search);
    private final Map<TabAction, MenuItem> actions = new EnumMap<>(TabAction.class);
    private final MenuItem closeTab = new MenuItem("关闭标签页");
    private Location pendingFocus;
    private Runnable disposeModule = () -> {};
    void onDispose(Runnable dispose) { disposeModule = dispose; }
    private boolean closed;
    private boolean leaving;
    private boolean exiting;
    private boolean reconciling;

    private final ThemeManager themes;
    private final ThumbnailService thumbnails;
    private final WorkspacePanes panes;
    private final Button project = Ui.button("", Icon.HOME, this::overview);
    private final Label context = Ui.label("", "muted");
    private final Label mode = Ui.label("", "muted");
    private final Button search = Ui.icon(Icon.SEARCH, "搜索项目资源", this::search);
    private final Button left = Ui.icon(Icon.LEFT, "显示或隐藏工具面板", this::toggleLeft);
    private final Button right = Ui.icon(Icon.RIGHT, "显示或隐藏属性", () -> toggleRight());
    private final Button bottom = Ui.icon(Icon.BOTTOM, "显示或隐藏底部面板", this::toggleStrip);
    private final javafx.animation.PauseTransition saveLayout =
            new javafx.animation.PauseTransition(javafx.util.Duration.millis(300));
    private boolean changes;
    private org.panelweft.api.Subscription invalidations;
    private GenerationWorkspace studio;
    private final javafx.animation.PauseTransition refreshViews =
            new javafx.animation.PauseTransition(javafx.util.Duration.millis(100));
    private final Set<Topic> changesToRead = java.util.EnumSet.noneOf(Topic.class);
    private long route;
    private Optional<Session> previousSession = Optional.empty();

    FxWorkbench(ProjectRuntime runtime) { this(runtime, null); }

    FxWorkbench(ProjectRuntime runtime, Desktop desktop) {
        this.runtime = runtime;
        this.desktop = desktop;
        this.session = runtime::session;
        runtime.confirmDetach(() -> CompletableFuture.completedFuture(Unit.DONE).thenComposeAsync(ignored ->
                closed ? success(false) : confirm("生成任务仍待核对",
                "请求可能已执行并计费，离开后原图可能无法取回。仅在本地任务已停稳时继续离开？"), Platform::runLater));
        themes = new ThemeManager(root, desktop == null ? runtime.layout().theme() : desktop.themeProperty().get());
        navigation = new ActivityBar(desktop == null ? new SimpleBooleanProperty(false) : desktop.compactProperty(),
                this::showJobs, () -> open(StartViews.SETTINGS), this::toggleTheme);
        globalTheme = (p, before, after) -> {
            if (!closed && themes.current() != after) themes.set(after);
        };
        if (desktop != null) desktop.themeProperty().addListener(globalTheme);
        thumbnails = new ThumbnailService(runtime.queries(), runtime.resources(), session);
        panes = new WorkspacePanes(editor, desktop == null ? runtime.layout() : UiPreferences.DEFAULT, this::persist);
        panes.onVisibilityChange(this::navigation);
        saveLayout.setOnFinished(e -> saveNow());
        themes.themeProperty().addListener((p, before, after) -> {
            if (desktop == null) persist();
            else desktop.themeProperty().set(after);
        });
        tasks = new LocalTaskManager(session, Platform::runLater, this::showJob);
        activity = new BottomPanel(job -> tasks.cancel(job.session(), job.job()),
                job -> studio == null ? null : studio.jobLocation(job)
                        .<Runnable>map(at -> () -> open(at).thenAccept(this::failedRoute)).orElse(null),
                () -> panes.strip(false));
        pending = new PendingPanel(runtime, this::hasEditor, location -> open(location).thenAccept(this::failedRoute), () -> {
            if (selected() instanceof OverviewTab home) home.refreshRecovery();
        });
        var brand = Ui.label("PanelWeft", "brand");
        brand.setGraphic(Icon.PROJECT.node(20));
        project.setId("project-home");
        project.getStyleClass().addAll("project-name", "flat");
        Ui.describe(project, "返回项目概览");
        project.setMinWidth(36);
        left.setId("toggle-left");
        right.setId("toggle-right");
        bottom.setId("toggle-bottom");
        project.setMaxWidth(260);
        context.setMinWidth(0);
        context.setMaxWidth(290);
        var bar = Ui.row(8, brand, menu(), Ui.spacer(), project, context, Ui.spacer(), search, left, right, bottom);
        brand.visibleProperty().bind(root.widthProperty().greaterThan(775));
        brand.managedProperty().bind(brand.visibleProperty());
        context.visibleProperty().bind(root.widthProperty().greaterThan(1024));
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
            context.setText("");
            if (next != null && live(next)) {
                var focus = pendingFocus == null ? page(next).location() : pendingFocus;
                activate(page(next), focus);
                if (previous != null) Motion.fade(next.getContent());
            } else {
                editorChanged(null);
            }
            updateCommands();
            navigation();
        });
        root.addEventFilter(javafx.scene.input.KeyEvent.KEY_RELEASED, e -> updateDirty());
        root.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, e -> Platform.runLater(this::updateDirty));
        docks();
    }

    void bind(GenerationWorkspace studio) {
        this.studio = studio;
        pending.bind(studio.plans());
        studio.reviewEvents(runtime.events());
    }

    GenerationWorkspace imageServices() { return studio; }

    PlanReview.Reader planReviews() { return new PlanReview.Reader(runtime, studio); }

    PlanWorkflow generationPlans() { return studio == null ? null : studio.plans(); }

    void checkPending() {
        // A durable B delivery can predate Core acceptance and be invisible to pending().
        if (runtime.localGeneration().isPresent() && session.get().isPresent()) {
            reconcile(session.get().orElseThrow());
        } else {
            pending.refresh(this::reconcile, () -> status.setText("当前没有待核对的操作"));
        }
    }

    Desktop desktop() { return desktop; }
    ReadOnlyStringProperty projectNameProperty() { return project.textProperty(); }
    TabPane tabs() { return tabs; }
    ThemeManager themes() { return themes; }
    ThumbnailService thumbnails() { return thumbnails; }
    WorkspacePanes panes() { return panes; }
    private void persist() {
        // Desktop saves the per-project snapshot after safe close. Standalone hosts own their preferences.
        if (desktop == null && !closed) { changes = true; saveLayout.playFromStart(); }
    }
    private void saveNow() {
        if (!changes) return;
        changes = false;
        var layout = panes.preferences(themes.current());
        runtime.remember(layout).exceptionally(failed -> {
            Platform.runLater(() -> notifyUser("本机布局保存失败", Optional.empty()));
            return null;
        });
    }

    void resetLayout() {
        navigation.reset();
        if (panels != null) panels.restore("library", UiPreferences.DEFAULT);
        else panes.reset();
        persist();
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
        boolean projectOpen = session.get().isPresent();
        activity.preview(graph == null ? null : graph.strip());
        panes.content(panels != null && panels.available(), inspector, projectOpen ? activity : null);
        bottom.setDisable(!projectOpen);
        right.setDisable(inspector == null);
        search.setDisable(!projectOpen);
        left.setDisable(panels == null || !panels.available());
        project.setDisable(!projectOpen);
        mode.setText(graph == null ? "" : "只读依赖图");
    }

    private void toggleLeft() { panes.left(!panes.leftShown()); }

    void showLibrary() {
        if (panels != null) panels.show("library");
    }

    void newSetting() {
        showLibrary();
        Platform.runLater(() -> {
            if (!closed && panes.leftShown() && panes.tools.lookup("#library-new") instanceof javafx.scene.control.MenuButton menu) {
                menu.requestFocus();
                menu.show();
            }
        });
    }

    private void search() {
        var library = panels == null ? null : panels.library();
        if (library != null) library.search();
    }

    void showCategory(Kind kind) {
        var library = panels == null ? null : panels.library();
        if (library != null) library.showCategory(kind);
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

    private void overview() {
        session.get().ifPresent(scope -> open(StartViews.overview(scope)).thenAccept(this::failedRoute));
    }

    private void failedRoute(Result<Unit> result) {
        if (result.status() != Status.OK && result.problem().code() != Code.STALE_QUERY) {
            notifyUser("无法打开目标页面", Optional.of(result.problem()));
        }
    }

    String currentPanel() { return panels == null ? null : panels.current(); }
    List<Ref> recentGraphs() { return recent.snapshot(); }

    CompletionStage<Void> restorePanels(Session scope, String id, UiPreferences layout, List<Ref> graphs) {
        CompletionStage<List<Ref>> valid = graphs.isEmpty() ? CompletableFuture.completedFuture(List.of())
                : runtime.display().captions(new Query(scope, UUID.randomUUID()), Set.copyOf(graphs))
                    .thenApply(reply -> reply.status() == Status.OK
                            ? graphs.stream().filter(reply.value()::containsKey).toList() : List.<Ref>of())
                    .exceptionally(error -> List.of());
        return valid.thenAcceptAsync(refs -> {
            if (closed || panels == null || session.get().filter(scope::equals).isEmpty()) return;
            recent.restore(refs);
            panels.restore(id, layout);
            if (selected() instanceof GraphTab graph) graph.canvas.dots(panes.dots());
            contextChanged(selected());
        }, Platform::runLater);
    }

    /** Inspector selection, graph center, history row and local tree selection are separate identities. */
    void contextChanged(WorkspaceTab source) {
        if (closed || panels == null || source != selected()) return;
        Location at = switch (source) {
            case null -> null;
            case HistoryTab history -> history.resumeAt();
            case ImpactTab impact -> impact.contextLocation();
            case CompareTab ignored -> null; // Two versions, no unambiguous primary.
            default -> source.location();
        };
        panels.context(at);
    }

    private void editorChanged(WorkspaceTab page) {
        var target = page == null ? null : page.location();
        if (target != null && target.view() == View.TRACE && target.exact() != null) recent.visit(target.exact());
        contextChanged(page);
        inspector = panels == null ? null : panels.inspect(registry, target,
                page instanceof GraphTab graph ? graph.inspector() : null);
        docks();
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
        return tabs.getTabs().stream().map(FxWorkbench::page).anyMatch(page -> {
            var location = page.location();
            if (page instanceof EditTab edit) return edit.ownsPending(operation);
            if (page instanceof org.panelweft.editor.ui.LibraryTab library) return library.ownsPending(operation);
            if (operation.key().action() == Action.SAVE_PAGE) {
                return page instanceof PageTab editor && editor.ownsPending(operation);
            }
            if (location.view() != View.EDIT && location.view() != View.PAGE) return false;
            return operation.submitted() != null && operation.submitted().draft().equals(location.draft())
                    || operation.asset() != null && operation.asset().equals(location.asset());
        });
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
            if (error == null && result.status() == Status.OK) {
                status.setText("已重新读取操作记录，请核对结果");
            } else if (error == null && result.problem().code() == Code.RESOURCE_UNREADABLE) {
                status.setText("生成原图缺失或无法核实，本次任务已结束，可继续生成");
            } else {
                status.setText("暂时无法核实，请保留输入并稍后核对，准备结果未送达时请重开项目再核对");
            }
            if (studio != null) studio.refresh();
            refreshPending();
        }, Platform::runLater);
    }

    // SessionEventBus removes scoped listeners on PROJECT_CLOSED. Desktop binds the new
    // window after PROJECT_OPENED; onLeave drives this same refresh on a cancelled close.
    private void observe(Session owner) {
        var topics = java.util.EnumSet.copyOf(ExportPreflight.CHANGES);
        topics.addAll(Set.of(Topic.TASK_CHANGED, Topic.CANDIDATE_CHANGED, Topic.STEP_CHANGED));
        invalidations = runtime.events().subscribe(Optional.of(owner), topics, event -> Platform.runLater(() -> {
            if (closed || !owner.equals(event.session()) || session.get().filter(owner::equals).isEmpty()) return;
            if (studio != null && event.version() != null) studio.inputChanged(event.version());
            changesToRead.add(event.topic());
            refreshViews.playFromStart();
        }));
        refreshViews.setOnFinished(e -> {
            if (closed || session.get().filter(owner::equals).isEmpty()) return;
            var changes = Set.copyOf(changesToRead);
            changesToRead.clear();
            if (changes.contains(Topic.ISSUES_CHANGED)) thumbnails.invalidateCache();
            if (studio != null) {
                if (changes.contains(Topic.TASK_CHANGED) || changes.contains(Topic.CANDIDATE_CHANGED)
                        || changes.contains(Topic.STEP_CHANGED)) studio.refresh();
                if (changes.contains(Topic.CURRENT_CHANGED) || changes.contains(Topic.VERSION_CREATED)
                        || changes.contains(Topic.ASSET_STATE_CHANGED) || changes.contains(Topic.LINKS_CHANGED)
                        || changes.contains(Topic.ISSUES_CHANGED)) studio.refreshSources();
            }
            // History, overview, plans, impact and the trees already have scoped listeners.
            var page = selected();
            if (page instanceof PageTab layout && (changes.contains(Topic.CURRENT_CHANGED)
                    || changes.contains(Topic.VERSION_CREATED))) layout.refreshCurrentVersion();
            if ((page instanceof GraphTab || page instanceof TraceTab) && !page.dirty()
                    && changes.stream().anyMatch(ExportPreflight.CHANGES::contains)
                    && page instanceof EvidenceTab evidence && !evidence.deliveryBusy()) evidence.refresh();
            updateDirty();
        });
    }

    void refreshSession() {
        if (closed) return;
        leaving = false;
        root.setDisable(false);
        tasks.resume();
        var active = session.get();
        if (!active.equals(previousSession)) {
            route++;
            releaseSession();
            project.setText("");
            thumbnails.clear();
            active.ifPresent(this::observe);
            previousSession = active;
        }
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
            if (!closed && result.status() == Status.OK && session.get().equals(active)) {
                result.value().ifPresent(c -> {
                    project.setText(c.project().name());
                    Ui.describe(project, "返回项目概览\n" + c.project().name());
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
        if (previousSession.isPresent()) {
            if (panels != null) panels.close();
            panels = null;
            buildNavigation();
        }
    }

    static Icon icon(View view) {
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
        if (panels == null) {
            navigation.begin();
            session.get().ifPresent(scope -> {
                panels = new SidePanels(scope, registry, navigation, panes,
                        location -> open(location).thenAccept(this::failedRoute));
                editor.library(registered(View.LIBRARY)
                        ? () -> open(EvidenceViews.at(View.LIBRARY, scope, null)).thenAccept(this::failedRoute) : null);
                if (desktop != null) panes.restore(UiPreferences.DEFAULT);
            });
        }
        editorChanged(selected());
    }

    private void navigation() {
        if (closed) return;
        if (panels != null) panels.sync();
        navigation.select(panes.leftShown() ? currentPanel() : null);
        ActivityBar.mark(left, "active-pane", panes.leftShown());
        ActivityBar.mark(right, "active-pane", panes.rightShown());
        ActivityBar.mark(bottom, "active-pane", panes.stripShown());
    }

    private void showJobs() {
        activity.tasks();
        panes.strip(true);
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
                    command("体验示例项目…", Icon.BOOK, desktop::sample), new SeparatorMenuItem());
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
        var strip = command("显示或隐藏底部面板", Icon.BOTTOM, this::toggleStrip);
        strip.disableProperty().bind(bottom.disableProperty());
        var toggle = command("切换浅色或深色主题", Icon.MOON, this::toggleTheme);
        var panel = command("显示或隐藏工具面板", Icon.LEFT, this::toggleLeft);
        panel.disableProperty().bind(left.disableProperty());
        panel.setAccelerator(KeyCombination.keyCombination("Shortcut+B"));
        var overview = command("项目概览", Icon.HOME, this::overview);
        overview.setAccelerator(KeyCombination.keyCombination("Shortcut+Shift+H"));
        view.getItems().addAll(overview, command("依赖关系", Icon.GRAPH, () -> {
                    if (panels != null) panels.show("graph");
                }),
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
        return RouteChecks.check(runtime, target, revision)
                .thenCompose(code -> code == null ? EditorRoutes.resolve(runtime, target, this::registered)
                        : FxWorkbench.<EditorRoutes.Target>failure(code, Feedback.describe(code)))
                .exceptionally(error -> Feedback.failed(Code.PERSISTENCE_ERROR))
                .thenComposeAsync(resolved -> {
                    if (ticket != route || closed || !current.getAsBoolean()) return failure(Code.STALE_QUERY, "已切换到另一请求");
                    if (resolved.status() != Status.OK) {
                        boolean missingSlot = target.position() != null
                                && resolved.problem().code() == Code.ILLEGAL_REFERENCE;
                        return failure(resolved.problem().code(), missingSlot
                                ? "指定页面没有该格位，请核对页面版本" : "无法定位该版本");
                    }
                    var request = resolved.value();
                    return open(request.location(), graph, null, request.historical());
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
        return open(target, graph, issue, false);
    }

    private CompletionStage<Result<Unit>> open(Location target, boolean graph, org.panelweft.api.Issue issue,
                                                boolean historical) {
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
            if (existing instanceof EditTab edit
                    ? EditorRoutes.matches(edit, new EditorRoutes.Target(target, historical))
                    : ViewRegistry.sameTab(existing, target)) {
                if (existing instanceof GraphTab diagram) diagram.focus(issue);
                if (tab == tabs.getSelectionModel().getSelectedItem()) {
                    activate(existing, target);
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
            if (target.view() == View.EDIT && target.draft() != null && existing instanceof EditTab editor
                    && editor.planBlocked() && target.draft().equals(editor.draftId())) {
                return failure(Code.STATE_CONFLICT, "此草稿由已打开的计划步骤持有，请返回该编辑页继续");
            }
        }
        // The draft header proves its base version, not which step created it. Only a
        // matching live editor above can retain an already established plan binding.
        if (target.view() == View.EDIT && target.plan() != null && target.draft() != null) {
            return failure(Code.STATE_CONFLICT, "无法确认草稿所属的计划步骤，请从原计划重新进入或单独恢复草稿");
        }
        WorkspaceTab created = null;
        try {
            created = graph ? new GraphTab(runtime, this, target, issue) : provider.create(target);
            var title = switch (target.view()) {
                case PROJECTS -> "项目概览";
                case SETTINGS -> "工作台设置";
                case IMPACT -> target.exact() == null ? "影响清单" : "复核记录";
                case TRACE -> graph ? "依赖图" : "依赖追溯";
                case LIBRARY -> "资产管理";
                case EDIT -> "编辑";
                case HISTORY -> "版本历史";
                case COMPARE -> "版本比较";
                case GENERATE -> "生成";
                case PLAN -> "更新计划";
                case TASK -> target.task() == null ? "全部任务" : "任务 · " + shortId(target.task().value());
                case FRAME -> "画格";
                case CANDIDATE -> "候选 · " + shortId(target.candidate().value());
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
                    : target.view() == View.TRACE ? Icon.STACK : icon(target.view())).node(), dot);
            javafx.scene.layout.StackPane.setAlignment(dot, javafx.geometry.Pos.TOP_RIGHT);
            tab.setGraphic(graphic);
            tab.setTooltip(new javafx.scene.control.Tooltip(title));
            tab.setOnCloseRequest(event -> {
                event.consume();
                requestClose(tab);
            });
            pendingFocus = target;
            try {
                tabs.getTabs().add(tab);
                tabs.getSelectionModel().select(tab);
            } finally {
                pendingFocus = null;
            }
            if (created instanceof EditTab edit) {
                edit.otherWriter(ref -> tabs.getTabs().stream().map(FxWorkbench::page)
                        .anyMatch(other -> other != edit && other instanceof EditTab writer
                                && EditorRoutes.writes(writer, ref)));
                edit.onChanged(() -> editorUpdated(tab, edit));
                editorUpdated(tab, edit);
            } else if (created instanceof PageTab page) {
                Runnable update = () -> {
                    if (!live(tab)) return;
                    pending.editorChanged();
                    title(page, page.displayTitle());
                    updateDirty();
                    if (selected() == page) {
                        updateCommands();
                        contextChanged(page);
                    }
                };
                page.onChanged(update);
                update.run();
            } else if ((target.view() == View.FRAME || target.view() == View.GENERATE) && target.exact() != null) {
                var ref = target.exact();
                runtime.display().captions(new Query(target.session(), UUID.randomUUID()), Set.of(ref))
                        .thenAcceptAsync(names -> {
                            if (!live(tab) || names.status() != Status.OK
                                    || !ref.equals(page(tab).location().exact())) return;
                            var label = names.value().get(ref);
                            if (label != null) title(page(tab), title + " · " + label.name() + " V" + label.number());
                        }, Platform::runLater);
            } else if (created instanceof org.panelweft.editor.ui.LibraryTab library) {
                library.onChanged(() -> {
                    if (!live(tab)) return;
                    pending.editorChanged();
                    updateDirty();
                });
            }
            return success(Unit.DONE);
        } catch (RuntimeException error) {
            if (created != null) created.close();
            status.setText("视图加载失败");
            return failure(Code.INTERNAL, status.getText());
        }
    }

    private static String shortId(UUID id) { return id.toString().substring(0, 6); }

    private void editorUpdated(Tab tab, EditTab edit) {
        if (!live(tab)) return;
        pending.editorChanged();
        var name = edit.displayTitle();
        if (!name.equals(tab.getText())) title(edit, name);
        updateDirty();
        if (selected() == edit) {
            updateCommands();
            contextChanged(edit);
        }
    }

    private void activate(WorkspaceTab tab, Location target) {
        tab.activate(target);
        context.setText(tab instanceof GraphTab ? " /  依赖图" : switch (target.view()) {
            case TRACE -> " /  依赖追溯";
            case IMPACT -> " /  变更清单";
            default -> "";
        });
        editorChanged(tab);
    }

    private void releaseSession() {
        if (invalidations != null) invalidations.close();
        invalidations = null;
        refreshViews.stop();
        refreshViews.setOnFinished(null);
        changesToRead.clear();
        if (panels != null) panels.close();
        panels = null;
        inspector = null;
        recent.restore(List.of());
        activity.clear();
        editor.library(null);
        panes.content(false, null, null);
    }

    private boolean live(Tab tab) {
        var owner = page(tab).location().session();
        return !closed && tabs.getTabs().contains(tab) && (owner == null || session.get().filter(owner::equals).isPresent());
    }

    private CompletionStage<LeaveChecks.EditorChoice> askEditor(WorkspaceTab page) {
        String title = page instanceof PageTab layout ? layout.displayTitle() : ((EditTab) page).displayTitle();
        var dialog = Ui.confirmation(root.getScene().getWindow(), "关闭前处理修改",
                "「" + title + "」有未保存的修改。暂存后可在项目概览恢复草稿。");
        var save = new ButtonType("保存");
        var keep = new ButtonType("暂存草稿");
        var discard = new ButtonType("放弃修改");
        var cancel = new ButtonType("取消", javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
        var pane = dialog.getDialogPane();
        pane.getButtonTypes().setAll(save, keep, discard, cancel);
        pane.lookupButton(save).setDisable(!page.enabled().contains(TabAction.SAVE));
        pane.lookupButton(save).getStyleClass().add("primary");
        pane.setPrefWidth(520);
        var answer = new CompletableFuture<LeaveChecks.EditorChoice>();
        dialog.setOnHidden(event -> {
            var chosen = dialog.getResult();
            answer.complete(chosen == save ? LeaveChecks.EditorChoice.SAVE
                    : chosen == keep ? LeaveChecks.EditorChoice.KEEP
                    : chosen == discard ? LeaveChecks.EditorChoice.DISCARD : LeaveChecks.EditorChoice.CANCEL);
        });
        dialog.show();
        return answer;
    }

    private LeaveChecks checks(List<Tab> selected) {
        return new LeaveChecks(Platform::runLater,
                () -> !closed && selected.stream().allMatch(this::live),
                target -> {
                    var tab = selected.stream().filter(item -> page(item) == target).findFirst().orElseThrow();
                    String owner = project.getText().isBlank() ? "" : "项目「" + project.getText() + "」中";
                    return confirm("放弃编辑", "确定放弃" + owner + "标签页「" + tab.getText() + "」尚未保存的修改？");
                }, this::askEditor);
    }

    private CompletionStage<Boolean> ready(List<Tab> selected) {
        return checks(selected).prepare(selected.stream().map(FxWorkbench::page).toList());
    }

    private void remove(Tab tab) {
        tabs.getTabs().remove(tab);
        page(tab).close();
    }

    private void requestClose(Tab tab) {
        if (leaving || tab == null || !tab.isClosable() || executing.contains(tab)) return;
        tab.setClosable(false);
        updateCommands();
        var checks = checks(List.of(tab));
        checks.prepare(List.of(page(tab))).thenAccept(allowed -> {
            if (!live(tab)) return;
            tab.setClosable(true);
            if (allowed || checks.discarded(page(tab))) remove(tab);
            else status.setText("请先核对当前页的编辑与保存结果");
            updateCommands();
        });
    }

    CompletionStage<Boolean> prepareExit() {
        if (busy() || exiting || studio != null && studio.generationRunning()) return CompletableFuture.completedFuture(false);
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
                || tabs.getTabs().stream().anyMatch(tab -> !tab.isClosable()
                        || studio != null && studio.processing(page(tab)));
    }

    boolean acceptingWork() { return !busy() && !exiting; }

    @Override public CompletionStage<Result<Unit>> prepareLeave(Session expected) {
        if (!session.get().equals(Optional.of(expected))) {
            return failure(Code.SESSION_INVALID, "没有对应的项目会话");
        }
        if (busy() || studio != null && studio.generationRunning())
            return failure(Code.STATE_CONFLICT, "请等待当前操作结束");
        leaving = true;
        updateCommands();
        var selected = tabs.getTabs().stream()
                .filter(tab -> exiting || expected.equals(page(tab).location().session())).toList();
        var checks = checks(selected);
        // Don't discard input when an already-running task or an unknown write prevents leaving.
        // Check again after the pages have had an opportunity to save.
        return runtime.projects().pending(Optional.of(expected)).thenComposeAsync(pending ->
                LeaveChecks.settled(pending) && tasks.idle() && session.get().equals(Optional.of(expected))
                        ? checks.prepare(selected.stream().map(FxWorkbench::page).toList())
                        : CompletableFuture.completedFuture(false), Platform::runLater)
                .thenCompose(allowed -> {
            if (!allowed) return CompletableFuture.completedFuture(false);
            return runtime.projects().pending(Optional.of(expected)).thenApply(LeaveChecks::settled);
        }).handleAsync((allowed, error) -> {
            boolean blocked = error != null || !allowed || !session.get().equals(Optional.of(expected)) || closed
                    || selected.stream().anyMatch(tab -> !live(tab) || !checks.ready(page(tab))) || !tasks.pauseIfIdle();
            // Discards already committed must also take effect on a subsequent leave/storage failure.
            selected.stream().filter(tab -> live(tab) && checks.discarded(page(tab))).forEach(this::remove);
            if (blocked) {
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
        activity.notice(status.getText());
        status.setTooltip(new javafx.scene.control.Tooltip(reason.map(p -> message + " · " + p.diagnostic()).orElse(message)));
        updateDirty();
    }

    @Override public void showJob(JobView job) {
        if (!closed && session.get().filter(job.session()::equals).isPresent()) {
            activity.update(job);
            status.setText(BottomPanel.describe(job));
            updateDirty();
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
        pending.close();
        navigation.close();
        if (desktop != null) desktop.themeProperty().removeListener(globalTheme);
        tasks.close();
        var selected = tabs.getSelectionModel().getSelectedItem();
        if (selected != null) page(selected).deactivate();
        releaseSession();
        tabs.getTabs().forEach(tab -> {
            Motion.cancel(tab.getContent());
            page(tab).close();
        });
        tabs.getTabs().clear();
        if (studio != null) studio.close();
        disposeModule.run();
        thumbnails.close();
        themes.close();
    }
}

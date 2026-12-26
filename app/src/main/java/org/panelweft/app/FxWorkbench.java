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
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckMenuItem;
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
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TaskManager;
import org.panelweft.api.Unit;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.NavigationContribution;
import org.panelweft.ui.PaneHandle;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.TabProvider;
import org.panelweft.ui.ToolPaneProvider;
import org.panelweft.ui.Workbench;
import org.panelweft.ui.View;
import org.panelweft.ui.WorkspaceTab;

/** One window. Registration, tab lifecycle and UI callbacks belong to the FX thread. */
final class FxWorkbench implements Workbench, AutoCloseable {
    private final ProjectRuntime runtime;
    private final Supplier<Optional<Session>> session;
    private final LocalTaskManager tasks;
    private final MenuButton jobs = new MenuButton("本地作业");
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

    FxWorkbench(ProjectRuntime runtime) {
        this.runtime = runtime;
        this.session = runtime::session;
        tasks = new LocalTaskManager(session, Platform::runLater, this::showJob);
        pending = new PendingPanel(runtime, this::hasEditor);
        root.setTop(menu());
        root.setCenter(tabs);
        var refresh = new Button("核对操作");
        refresh.setOnAction(event -> pending.refresh(this::reconcile, () -> status.setText("当前没有待核对的操作")));
        jobs.setDisable(true);
        HBox.setHgrow(status, Priority.ALWAYS);
        var footer = new HBox(8, status, jobs, refresh);
        footer.getStyleClass().add("footer");
        root.setBottom(new VBox(pending, footer));
        navigation.getStyleClass().add("navigation");
        root.setLeft(new HBox(navigation, tools));
        tools.getStyleClass().add("tools");
        tabs.getSelectionModel().selectedItemProperty().addListener((property, previous, next) -> {
            if (closed) return;
            if (previous != null) page(previous).deactivate();
            releaseTools();
            if (next != null && live(next)) {
                var focus = pendingFocus == null ? page(next).location() : pendingFocus;
                activate(page(next), focus);
            }
            updateCommands();
        });
    }

    Parent root() { return root; }
    TaskManager tasks() { return tasks; }

    void title(WorkspaceTab page, String text) {
        for (var tab : tabs.getTabs()) {
            if (tab.getUserData() == page) {
                tab.setText(text.length() > 32 ? text.substring(0, 31) + "…" : text);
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
                result.value().ifPresent(c -> status.setText("当前项目  ·  " + c.project().name()));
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

    private void navigation() {
        navigation.getChildren().clear();
        registry.entries().stream().filter(e -> e.visible(session.get())).forEach(entry -> {
            var button = new Button(entry.label());
            button.setMaxWidth(Double.MAX_VALUE);
            button.setOnAction(event -> open(entry.destination(session.get())));
            navigation.getChildren().add(button);
        });
        for (String label : List.of("资料", "改稿", "生成", "排版")) {
            navigation.getChildren().add(StartViews.unavailable(label));
        }
    }

    private MenuBar menu() {
        var project = new Menu("项目");
        var home = new MenuItem("新建或打开项目");
        home.setOnAction(event -> open(StartViews.HOME));
        project.getItems().addAll(home, closeTab);
        closeTab.setDisable(true);
        closeTab.setAccelerator(KeyCombination.keyCombination("Shortcut+W"));
        closeTab.setOnAction(event -> requestClose(tabs.getSelectionModel().getSelectedItem()));
        var edit = new Menu("编辑");
        edit.getItems().addAll(action(TabAction.SAVE, "保存", "Shortcut+S"),
                action(TabAction.UNDO, "撤销", "Shortcut+Z"),
                action(TabAction.REDO, "重做", "Shortcut+Shift+Z"));
        edit.setOnShowing(event -> updateCommands());
        var view = new Menu("查看");
        var show = new CheckMenuItem("工具面板");
        show.setSelected(true);
        tools.managedProperty().bind(show.selectedProperty());
        tools.visibleProperty().bind(show.selectedProperty());
        view.getItems().add(show);
        return new MenuBar(project, edit, view);
    }

    private static MenuItem unavailable(String text) {
        var item = new MenuItem(text);
        item.setDisable(true);
        return item;
    }

    private MenuItem action(TabAction action, String text, String accelerator) {
        var item = unavailable(text);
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
        return open(target, false, null);
    }

    // TRACE owns the data identity. The local presentation mode never enters the shared Location.
    void graph(org.panelweft.api.Ref center, org.panelweft.api.Issue issue) {
        session.get().ifPresent(scope -> open(EvidenceViews.at(View.TRACE, scope, center), true, issue)
                .thenAccept(result -> {
                    if (result.status() != Status.OK) notifyUser("无法打开依赖图", Optional.of(result.problem()));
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
        var provider = registry.provider(target.view());
        if (provider == null) return failure(Code.STATE_CONFLICT, "该视图尚未接入");
        for (var tab : tabs.getTabs()) {
            var existing = page(tab);
            if (graph != (existing instanceof GraphTab)) continue;
            if (ViewRegistry.sameTab(existing.location(), target)) {
                if (existing instanceof GraphTab diagram) diagram.focus(issue);
                if (tab == tabs.getSelectionModel().getSelectedItem()) {
                    existing.activate(target);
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
                case SETTINGS -> "服务设置";
                case IMPACT -> target.exact() == null ? "影响清单" : "复核记录";
                case TRACE -> graph ? "依赖图" : "依赖追溯";
                default -> target.view().name();
            };
            var tab = new Tab(title, created.content());
            tab.setUserData(created);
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
        if (tab instanceof GraphTab graph) {
            tools.getChildren().add(graph.inspector());
            return;
        }
        for (var provider : registry.panes()) {
            if (!provider.supports(target)) continue;
            var handle = provider.create(target);
            handles.add(handle);
            tools.getChildren().add(handle.node());
        }
    }

    private void releaseTools() {
        tools.getChildren().clear();
        handles.forEach(PaneHandle::close);
        handles.clear();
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
        var dialog = new Alert(Alert.AlertType.CONFIRMATION, prompt, ButtonType.YES, ButtonType.NO);
        dialog.initOwner(root.getScene().getWindow());
        dialog.setTitle(title);
        dialog.setHeaderText(null);
        var answer = new CompletableFuture<Result<Boolean>>();
        dialog.setOnHidden(event -> answer.complete(new Result<>(Status.OK,
                dialog.getResult() == ButtonType.YES, null)));
        dialog.show();
        return answer;
    }

    @Override public void notifyUser(String message, Optional<Problem> reason) {
        if (!closed) status.setText(reason.map(p -> Feedback.describe(p.code()) + " · " + p.diagnostic()).orElse(message));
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
            String text = job.label() + " · " + job.job().toString().substring(0, 8) + " · " + detail;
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
        pending.clear();
        tasks.close();
        var selected = tabs.getSelectionModel().getSelectedItem();
        if (selected != null) page(selected).deactivate();
        releaseTools();
        tabs.getTabs().forEach(tab -> page(tab).close());
        tabs.getTabs().clear();
    }
}

package org.panelweft.app;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.panelweft.api.Code;
import org.panelweft.api.JobView;
import org.panelweft.api.Problem;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.NavigationContribution;
import org.panelweft.ui.PaneHandle;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.TabProvider;
import org.panelweft.ui.ToolPaneProvider;
import org.panelweft.ui.Workbench;
import org.panelweft.ui.WorkspaceTab;

/** One window. Registration, tab lifecycle and UI callbacks belong to the FX thread. */
final class FxWorkbench implements Workbench, AutoCloseable {
    private final Supplier<Optional<Session>> session;
    private final ViewRegistry registry = new ViewRegistry();
    private final BorderPane root = new BorderPane();
    private final VBox tools = new VBox();
    private final TabPane tabs = new TabPane();
    private final Label status = StartViews.label("未打开项目", "status");
    private final List<PaneHandle> handles = new ArrayList<>();
    private final Map<TabAction, MenuItem> actions = new EnumMap<>(TabAction.class);
    private final MenuItem closeTab = new MenuItem("关闭标签页");
    private Location pendingFocus;
    private boolean closed;

    FxWorkbench(Supplier<Optional<Session>> session) {
        this.session = session;
        root.setTop(menu());
        root.setCenter(tabs);
        root.setBottom(status);
        tools.getStyleClass().add("tools");
        tabs.getSelectionModel().selectedItemProperty().addListener((property, previous, next) -> {
            if (closed) return;
            if (previous != null) page(previous).deactivate();
            releaseTools();
            if (next != null) {
                var focus = pendingFocus == null ? page(next).location() : pendingFocus;
                activate(page(next), focus);
            }
            updateCommands();
        });
    }

    Parent root() { return root; }

    @Override public void register(List<NavigationContribution> entries, List<ToolPaneProvider> panes,
                                   List<TabProvider> providers) {
        registry.register(entries, panes, providers);
        var navigation = new VBox(6);
        navigation.getStyleClass().add("navigation");
        registry.entries().stream().filter(e -> e.visible(session.get())).forEach(entry -> {
            var button = new Button(entry.label());
            button.setMaxWidth(Double.MAX_VALUE);
            button.setOnAction(event -> open(entry.destination(session.get())));
            navigation.getChildren().add(button);
        });
        for (String label : List.of("资料", "改稿", "生成", "排版")) {
            navigation.getChildren().add(StartViews.unavailable(label));
        }
        root.setLeft(new HBox(navigation, tools));
    }

    private MenuBar menu() {
        var project = new Menu("项目");
        project.getItems().addAll(unavailable("新建项目"), unavailable("打开项目"), closeTab);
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
            if (tab == null || !page(tab).enabled().contains(action)) return;
            item.setDisable(true);
            page(tab).execute(action).whenCompleteAsync((result, error) -> {
                if (closed || tab != tabs.getSelectionModel().getSelectedItem()) return;
                if (error != null || result.status() != Status.OK) status.setText("操作未完成，已保留当前内容");
                updateCommands();
            }, Platform::runLater);
        });
        return item;
    }

    private void updateCommands() {
        var tab = tabs.getSelectionModel().getSelectedItem();
        closeTab.setDisable(tab == null);
        actions.forEach((action, item) -> item.setDisable(tab == null || !page(tab).enabled().contains(action)));
    }

    private static WorkspaceTab page(Tab tab) {
        return (WorkspaceTab) tab.getUserData();
    }

    @Override public CompletionStage<Result<Unit>> open(Location target) {
        if (closed || (target.session() != null && !session.get().equals(Optional.of(target.session())))) {
            return failure(Code.SESSION_INVALID, "项目会话已失效");
        }
        var provider = registry.provider(target.view());
        if (provider == null) return failure(Code.STATE_CONFLICT, "该视图尚未接入");
        var key = ViewRegistry.identity(target);
        for (var tab : tabs.getTabs()) {
            var existing = page(tab);
            if (ViewRegistry.identity(existing.location()).equals(key)) {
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
            created = provider.create(target);
            var title = switch (target.view()) {
                case PROJECTS -> "项目";
                case SETTINGS -> "服务设置";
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

    // Initial routes are read-only. Leave dirty tabs in place until project services are wired.
    private void requestClose(Tab tab) {
        if (tab == null || !tab.isClosable()) return;
        tab.setClosable(false);
        var content = page(tab);
        content.requestLeave().whenCompleteAsync((result, error) -> {
            if (closed || !tabs.getTabs().contains(tab)) return;
            tab.setClosable(true);
            var expected = content.location().session();
            if (expected != null && session.get().filter(expected::equals).isEmpty()) return;
            if (error == null && result.status() == Status.OK && result.value() == Leave.CLEAN
                    && !content.dirty()) {
                tabs.getTabs().remove(tab);
                content.close();
            } else {
                status.setText("当前页面暂时无法关闭");
            }
        }, Platform::runLater);
    }

    boolean allClean() {
        return tabs.getTabs().stream().noneMatch(tab -> page(tab).dirty());
    }

    @Override public CompletionStage<Result<Unit>> prepareLeave(Session expected) {
        if (!session.get().equals(Optional.of(expected))) {
            return failure(Code.SESSION_INVALID, "没有对应的项目会话");
        }
        return failure(Code.STATE_CONFLICT, "项目交接服务尚未接入");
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
        status.setText(message + reason.map(p -> " · " + p.code()).orElse(""));
    }

    @Override public void showJob(JobView job) {
        if (!closed && session.get().filter(job.session()::equals).isPresent()) {
            status.setText(job.label() + " · " + job.progress().stage());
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
        var selected = tabs.getSelectionModel().getSelectedItem();
        if (selected != null) page(selected).deactivate();
        releaseTools();
        tabs.getTabs().forEach(tab -> page(tab).close());
        tabs.getTabs().clear();
    }
}

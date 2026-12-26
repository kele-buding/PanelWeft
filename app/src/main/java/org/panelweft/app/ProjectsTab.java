package org.panelweft.app;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.input.KeyCode;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import org.panelweft.api.*;
import org.panelweft.ui.*;

import static org.panelweft.app.StartViews.label;

/** A global project entry. Creating never implicitly hands over the old session. */
final class ProjectsTab implements WorkspaceTab {
    private final ProjectRuntime runtime;
    private final FxWorkbench workbench;
    private final VBox root = new VBox();
    private final HBox creation = Ui.row(8);
    private final Label total = label("", "muted");
    private final TextField name = new TextField();
    private final Label current = label("", "tool-title");
    private final ListView<ProjectInfo> recent = new ListView<>();
    private final Set<String> repeatedNames = new HashSet<>();
    private final MenuButton drafts = new MenuButton("恢复草稿", Icon.HISTORY.node());
    private final Button close = new Button("关闭项目", Icon.CLOSE.node());
    private final Button create = new Button("选择空目录并创建…", Icon.FOLDER.node());
    private OpKey unresolved;
    private final LatestRequest draftRequests;
    private long revision;
    private boolean busy;
    private boolean disposed;

    ProjectsTab(ProjectRuntime runtime, FxWorkbench workbench) {
        this.runtime = runtime;
        this.workbench = workbench;
        draftRequests = new LatestRequest(runtime::session, Platform::runLater);
        root.getStyleClass().add("projects");
        var open = Ui.button("打开项目…", Icon.FOLDER, () -> {
            var directory = choose("打开项目文件夹");
            if (directory != null) open(null, directory);
        });
        var add = Ui.button("新建项目", Icon.PLUS, () -> {
            creation.setVisible(true);
            name.requestFocus();
        });
        add.getStyleClass().add("primary");
        add.disableProperty().bind(creation.visibleProperty());
        var title = label("最近项目", "headline");
        Ui.describe(open, "打开项目…");
        Ui.describe(add, "新建项目");
        var bar = Ui.row(10, title, total, Ui.spacer(), Ui.icon(Icon.REFRESH, "刷新最近项目", this::refresh), open, add);
        bar.getStyleClass().add("project-title");
        close.getStyleClass().add("flat");
        close.setVisible(false);
        close.setOnAction(e -> runtime.session().ifPresent(session -> {
            begin();
            runtime.projects().close(session).whenCompleteAsync((result, error) ->
                    finish(result, error, "项目已关闭"), Platform::runLater);
        }));
        close.managedProperty().bind(close.visibleProperty());
        drafts.visibleProperty().bind(close.visibleProperty());
        drafts.managedProperty().bind(close.visibleProperty());
        drafts.getItems().add(new MenuItem("正在查询…"));
        drafts.setOnShowing(e -> runtime.session().ifPresent(this::showDrafts));
        drafts.setOnHidden(e -> draftRequests.invalidate());
        var output = new Button("授权输出目录…", Icon.FOLDER.node());
        output.getStyleClass().add("flat");
        output.visibleProperty().bind(close.visibleProperty());
        output.managedProperty().bind(close.visibleProperty());
        output.setOnAction(event -> runtime.session().ifPresent(session -> {
            var dir = choose("选择允许发布 PNG 的目录");
            if (dir == null) return;
            begin();
            runtime.authorizeOutput(session, dir).whenCompleteAsync((result, error) ->
                    finish(result, error, "本次会话已授权输出到 " + dir.getFileName()), Platform::runLater);
        }));
        var actions = Ui.row(6, Icon.PROJECT.node(), current, Ui.spacer(), drafts, output, close);
        current.setMinWidth(0);
        actions.getStyleClass().add("project-actions");
        actions.visibleProperty().bind(close.visibleProperty());
        actions.managedProperty().bind(close.visibleProperty());
        Ui.describe(output, "授权本次会话的输出目录");
        Ui.describe(close, "关闭当前项目");
        root.widthProperty().addListener((p, old, width) -> {
            var mode = width.doubleValue() < 650 ? ContentDisplay.GRAPHIC_ONLY : ContentDisplay.LEFT;
            output.setContentDisplay(mode);
            close.setContentDisplay(mode);
            var narrow = width.doubleValue() < 438 ? ContentDisplay.GRAPHIC_ONLY : ContentDisplay.LEFT;
            open.setContentDisplay(narrow);
            add.setContentDisplay(narrow);
        });
        name.setPromptText("项目名称");
        name.setAccessibleText("项目名称");
        name.setMinWidth(0);
        HBox.setHgrow(name, Priority.ALWAYS);
        create.getStyleClass().add("primary");
        create.disableProperty().bind(name.textProperty().map(String::isBlank));
        create.setOnAction(e -> create());
        name.setOnAction(e -> create.fire());
        var cancel = Ui.icon(Icon.CLOSE, "收起新建项目", () -> creation.setVisible(false));
        cancel.disableProperty().bind(name.editableProperty().not());
        creation.getChildren().setAll(name, create, cancel);
        creation.getStyleClass().add("project-create");
        creation.setVisible(false);
        creation.managedProperty().bind(creation.visibleProperty());

        var empty = new VBox(8, Icon.FOLDER.node(24), label("没有最近打开的项目", "tool-title"),
                label("新建项目，或选择已有的项目文件夹。", "muted"));
        empty.setAlignment(Pos.CENTER);
        recent.setPlaceholder(empty);
        recent.getStyleClass().add("recent-projects");
        recent.setAccessibleText("最近项目");
        recent.setCellFactory(ignored -> new ProjectRow());
        recent.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) openRecent(recent.getSelectionModel().getSelectedItem());
        });
        VBox.setVgrow(recent, Priority.ALWAYS);
        root.getChildren().addAll(bar, creation, actions, recent);
    }

    private void openRecent(ProjectInfo item) {
        if (item != null && item.writable() && runtime.session().filter(s -> s.project().equals(item.id())).isEmpty()) {
            open(item.id(), item.directory());
        }
    }

    private final class ProjectRow extends ListCell<ProjectInfo> {
        private final Label title = label("", "project-name");
        private final Label identifier = label("", "badge");
        private final Label path = label("", "muted");
        private final Button action = new Button();
        private final HBox row;

        ProjectRow() {
            title.setMinWidth(0);
            path.setMinWidth(0);
            path.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
            identifier.managedProperty().bind(identifier.visibleProperty());
            identifier.setMinWidth(Region.USE_PREF_SIZE);
            var text = new VBox(3, Ui.row(8, title, identifier), path);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            action.getStyleClass().add("flat");
            action.setMinWidth(Region.USE_PREF_SIZE);
            action.setOnAction(e -> openRecent(getItem()));
            row = Ui.row(12, Icon.FOLDER.node(20), text, action);
            row.setMinWidth(0);
            // Do not let VirtualFlow derive an unbounded cell width from a full directory path.
            row.prefWidthProperty().bind(recent.widthProperty().subtract(52));
            row.maxWidthProperty().bind(row.prefWidthProperty());
            setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !isEmpty()) openRecent(getItem());
            });
        }

        @Override protected void updateItem(ProjectInfo item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setGraphic(null);
                setAccessibleText(null);
                return;
            }
            var id = item.id().value().toString();
            title.setText(item.name());
            title.setTooltip(new Tooltip(item.name() + "  /  " + id));
            identifier.setText(id.substring(0, 8));
            identifier.setVisible(repeatedNames.contains(item.name()));
            path.setText(item.directory().toString());
            path.setTooltip(new Tooltip(path.getText()));
            setAccessibleText(item.name() + "  " + item.directory());
            boolean active = runtime.session().filter(s -> s.project().equals(item.id())).isPresent();
            action.setText(active ? "当前项目" : item.writable() ? "打开" : "只读");
            action.setGraphic((active ? Icon.CHECK : item.writable() ? Icon.ARROW : Icon.EYE).node());
            action.setContentDisplay(ContentDisplay.RIGHT);
            action.setDisable(active || !item.writable());
            action.getStyleClass().remove("current-project");
            if (active) action.getStyleClass().add("current-project");
            setGraphic(row);
        }
    }

    private Path choose(String title) {
        var picker = new DirectoryChooser();
        picker.setTitle(title);
        var folder = picker.showDialog(root.getScene().getWindow());
        return folder == null ? null : folder.toPath();
    }

    private void showDrafts(Session session) {
        Query request = draftRequests.start(session);
        drafts.getItems().setAll(new MenuItem("正在核对待交付操作…"));
        runtime.pending(Optional.of(session)).whenCompleteAsync((pending, error) -> {
            if (disposed || !draftRequests.accepts(request)) return;
            if (error != null || pending.status() != Status.OK || !pending.value().isEmpty()) {
                drafts.getItems().setAll(new MenuItem("请先完成「核对操作」"));
                return;
            }
            draftPage(new Window(request, 0, 20, null));
        }, Platform::runLater);
    }

    private void draftPage(Window window) {
        var session = window.query().session();
        if (!draftRequests.accepts(window.query())) return;
        drafts.getItems().setAll(new MenuItem("正在查询草稿…"));
        runtime.drafts().list(window, null).whenCompleteAsync((result, error) -> {
            if (disposed || !draftRequests.accepts(window.query())) return;
            drafts.getItems().clear();
            if (error != null || result.status() != Status.OK) {
                var retry = new CustomMenuItem(new Label("读取失败，重新查询"), false);
                retry.setOnAction(e -> showDrafts(session));
                drafts.getItems().add(retry);
                return;
            }
            var batch = result.value();
            for (var head : batch.items()) {
                var item = new MenuItem(EvidenceViews.kind(head.kind()) + " · 第 " + head.sequence()
                        + " 次编辑 · " + head.id().value().toString().substring(0, 8));
                item.setGraphic(Icon.kind(head.kind()).node());
                var view = head.kind() == Kind.PAGE ? View.PAGE : View.EDIT;
                item.setOnAction(e -> workbench.open(new Location(view, session,
                        head.base() == null ? null : head.base().asset(), null, null, head.id(),
                        null, null, null, null, null, null)).thenAccept(opened -> {
                    if (opened.status() != Status.OK) {
                        workbench.notifyUser("对应编辑器尚未接入，暂存内容已保留", Optional.empty());
                    }
                }));
                drafts.getItems().add(item);
            }
            if (batch.items().isEmpty()) drafts.getItems().add(new MenuItem("没有可恢复的草稿"));
            if (batch.nextOffset() != null) {
                var more = new CustomMenuItem(new Label("下一批…"), false);
                more.setOnAction(e -> draftPage(new Window(batch.query(), batch.nextOffset(), 20, batch.revision())));
                drafts.getItems().add(more);
            }
        }, Platform::runLater);
    }

    private void create() {
        if (busy || name.getText().isBlank()) return;
        if (unresolved != null) {
            begin();
            runtime.projects().creation(unresolved).whenCompleteAsync((lookup, error) -> {
                if (disposed) return;
                if (error != null || lookup.status() != Status.OK) {
                    finish(lookup, error, "");
                    return;
                }
                created(unresolved, lookup.value().outcome(), null);
            }, Platform::runLater);
            return;
        }
        Path directory = choose("选择空项目文件夹");
        if (directory == null) return;
        var request = new CreateProject(new ProjectId(UUID.randomUUID()), new OperationId(UUID.randomUUID()),
                directory, name.getText(), null);
        begin();
        var key = new OpKey(request.id(), Action.CREATE_PROJECT, request.operation());
        runtime.projects().create(request).whenCompleteAsync((result, error) ->
                created(key, result, error), Platform::runLater);
    }

    private void created(OpKey key, Result<?> result, Throwable error) {
        if (disposed) return;
        finish(result, error, "已创建「" + name.getText().strip() + "」，请从最近项目中打开");
        unresolved = error != null || result.status() == Status.UNKNOWN ? key : null;
        name.setEditable(unresolved == null);
        create.setText(unresolved == null ? "选择空目录并创建…" : "核对原创建结果");
        if (unresolved != null) {
            workbench.refreshPending();
            return;
        }
        if (result.status() == Status.OK) {
            name.clear();
            creation.setVisible(false);
        }
        ReceiptDelivery.confirmDisplayed(runtime.projects(), runtime.commands(), Optional.empty(), key, result)
                .whenCompleteAsync((ack, failure) -> {
                    if (disposed) return;
                    if (failure != null || !Boolean.TRUE.equals(ack)) {
                        workbench.notifyUser("创建结果交付失败，请在「核对操作」重试", Optional.empty());
                    }
                    workbench.refreshPending();
                }, Platform::runLater);
    }

    private void open(ProjectId id, Path path) {
        if (busy) return;
        begin();
        runtime.projects().open(runtime.session().orElse(null), id, path).whenCompleteAsync((result, error) ->
                finish(result, error, "项目已打开"), Platform::runLater);
    }

    private void begin() {
        busy = true;
        root.setDisable(true);
        revision++;
    }

    private void finish(Result<?> result, Throwable error, String message) {
        if (disposed) return;
        busy = false;
        root.setDisable(false);
        if (error == null && result.status() == Status.OK) {
            workbench.notifyUser(message, Optional.empty());
        } else {
            workbench.notifyUser("操作结果待核对", error == null ? Optional.of(result.problem()) : Optional.empty());
        }
        refresh();
    }

    private void refresh() {
        long request = ++revision;
        runtime.projects().current().thenAcceptAsync(result -> {
            if (disposed || request != revision || result.status() != Status.OK) return;
            current.setText(result.value().map(c -> c.project().name()).orElse(""));
            current.setTooltip(result.value().map(c -> new Tooltip(c.project().directory().toString())).orElse(null));
            close.setVisible(result.value().isPresent());
        }, Platform::runLater);
        runtime.projects().recent().whenCompleteAsync((result, error) -> {
            if (disposed || request != revision) return;
            if (error != null || result.status() != Status.OK) {
                workbench.notifyUser("最近项目读取失败", Optional.empty());
                return;
            }
            total.setText(Integer.toString(result.value().size()));
            var names = new HashSet<String>();
            repeatedNames.clear();
            for (var item : result.value()) if (!names.add(item.name())) repeatedNames.add(item.name());
            recent.getItems().setAll(result.value());
            recent.refresh();
        }, Platform::runLater);
    }

    @Override public Location location() { return StartViews.HOME; }
    @Override public Node content() { return root; }
    @Override public void activate(Location target) { if (!busy) refresh(); }
    @Override public void deactivate() { draftRequests.invalidate(); }
    @Override public boolean dirty() { return busy || unresolved == null && !name.getText().isBlank(); }
    @Override public Set<TabAction> enabled() { return Set.of(); }
    @Override public CompletionStage<Result<Unit>> execute(TabAction action) {
        return FxWorkbench.failure(Code.STATE_CONFLICT, "项目页不支持此命令");
    }
    @Override public CompletionStage<Result<Leave>> requestLeave() {
        return FxWorkbench.success(busy ? Leave.CANCEL : dirty() ? Leave.DISCARD : Leave.CLEAN);
    }
    @Override public CompletionStage<Result<Unit>> discardConfirmed() {
        if (busy) return FxWorkbench.failure(Code.STATE_CONFLICT, "项目操作尚未结束");
        name.clear();
        creation.setVisible(false);
        return FxWorkbench.success(Unit.DONE);
    }
    @Override public void close() { disposed = true; draftRequests.invalidate(); }
}

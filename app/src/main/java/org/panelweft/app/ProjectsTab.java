package org.panelweft.app;

import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import javafx.application.Platform;
import javafx.geometry.Pos;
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
    private final VBox root = new VBox(14);
    private final TextField name = new TextField();
    private final Label current = label("", "subtitle");
    private final ListView<ProjectInfo> recent = new ListView<>();
    private final MenuButton drafts = new MenuButton("恢复草稿");
    private final Button close = new Button("关闭项目");
    private final Button create = new Button("选择空目录并创建…");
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
        var header = new HBox(16, StartViews.mark(), new VBox(4, label("PanelWeft", "headline"), current));
        header.setAlignment(Pos.CENTER_LEFT);
        var open = new Button("打开目录…");
        open.setOnAction(e -> {
            var directory = choose("打开项目文件夹");
            if (directory != null) open(null, directory);
        });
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
        var output = new Button("授权输出目录…");
        output.visibleProperty().bind(close.visibleProperty());
        output.managedProperty().bind(close.visibleProperty());
        output.setOnAction(event -> runtime.session().ifPresent(session -> {
            var dir = choose("选择允许发布 PNG 的目录");
            if (dir == null) return;
            begin();
            runtime.authorizeOutput(session, dir).whenCompleteAsync((result, error) ->
                    finish(result, error, "本次会话已授权输出到 " + dir.getFileName()), Platform::runLater);
        }));
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var bar = new HBox(10, label("最近项目", "tool-title"), spacer, drafts, output, close, open);
        bar.setAlignment(Pos.CENTER_LEFT);
        name.setPromptText("项目名称");
        HBox.setHgrow(name, Priority.ALWAYS);
        create.getStyleClass().add("primary");
        create.disableProperty().bind(name.textProperty().map(String::isBlank));
        create.setOnAction(e -> create());
        name.setOnAction(e -> create.fire());
        recent.setPlaceholder(label("暂无可打开的项目", "muted"));
        recent.setCellFactory(ignored -> new ProjectRow());
        VBox.setVgrow(recent, Priority.ALWAYS);
        root.getChildren().addAll(header, label("新建项目", "section"), new HBox(10, name, create),
                new Separator(), bar, recent);
    }

    private final class ProjectRow extends ListCell<ProjectInfo> {
        @Override protected void updateItem(ProjectInfo item, boolean empty) {
            super.updateItem(item, empty);
            setGraphic(null);
            if (empty || item == null) return;
            var id = item.id().value().toString();
            var title = label(item.name(), "project-name");
            title.setTooltip(new Tooltip(item.name() + " · " + id));
            var path = label(item.directory().toString(), "muted");
            path.setTooltip(new Tooltip(path.getText()));
            var text = new VBox(4, title, path);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            boolean selected = runtime.session().filter(s -> s.project().equals(item.id())).isPresent();
            var action = new Button(selected ? "当前项目" : item.writable() ? "打开" : "只读");
            action.setDisable(selected || !item.writable());
            action.setMinWidth(Region.USE_PREF_SIZE);
            action.setOnAction(e -> open(item.id(), item.directory()));
            var row = new HBox(12, text, label(id.substring(0, 8), "muted"), action);
            row.setAlignment(Pos.CENTER_LEFT);
            row.prefWidthProperty().bind(recent.widthProperty().subtract(48));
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
        if (result.status() == Status.OK) name.clear();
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
            current.setText(result.value().map(c -> "当前项目 · " + c.project().name()).orElse("小说改编漫画工作台"));
            close.setVisible(result.value().isPresent());
        }, Platform::runLater);
        runtime.projects().recent().whenCompleteAsync((result, error) -> {
            if (disposed || request != revision) return;
            if (error != null || result.status() != Status.OK) {
                workbench.notifyUser("最近项目读取失败", Optional.empty());
                return;
            }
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
        return FxWorkbench.success(Unit.DONE);
    }
    @Override public void close() { disposed = true; draftRequests.invalidate(); }
}

package org.panelweft.app;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletionStage;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.util.Duration;
import org.panelweft.api.*;
import org.panelweft.core.OverviewQuery.*;
import org.panelweft.ui.*;

/** One project, one read-only landing tab. Only changes to content invalidate its aggregate. */
final class OverviewTab implements WorkspaceTab {
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private final ProjectRuntime runtime;
    private final FxWorkbench host;
    private final Location location;
    private final Session session;
    private final ScrollPane root = new ScrollPane();
    private final VBox header = new VBox(4);
    private final VBox content = new VBox(12);
    private final VBox drafts = new VBox(4);
    private final VBox pending = new VBox();
    private final Label notice = Ui.label("正在读取项目…", "muted");
    private final EvidenceRead data, recovery, draftPage, resume, planStatus;
    private final Subscription changes;
    private final PauseTransition reload = new PauseTransition(Duration.millis(180));
    private final Map<ThumbnailView, Ref> previews = new LinkedHashMap<>();
    private boolean stale = true;
    private boolean visible;
    private boolean closed;
    private boolean pages;

    OverviewTab(ProjectRuntime runtime, FxWorkbench host, Location target) {
        this.runtime = runtime;
        this.host = host;
        location = target;
        session = Objects.requireNonNull(target.session());
        data = reader();
        recovery = reader();
        draftPage = reader();
        resume = reader();
        planStatus = reader();
        root.getStyleClass().add("overview");
        root.getStylesheets().add(Objects.requireNonNull(getClass().getResource("overview.css")).toExternalForm());
        root.setFitToWidth(true);
        root.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        var page = new VBox(18, header, notice, content);
        page.getStyleClass().add("overview-page");
        page.setMaxWidth(1220);
        page.setMinWidth(0);
        var center = new StackPane(page);
        center.setAlignment(Pos.TOP_CENTER);
        center.setMinWidth(0);
        root.setContent(center);
        notice.managedProperty().bind(notice.visibleProperty());
        for (var box : List.of(drafts, pending)) {
            box.managedProperty().bind(Bindings.isNotEmpty(box.getChildren()));
        }
        runtime.current().thenAcceptAsync(reply -> {
            if (alive() && reply.status() == Status.OK) {
                reply.value().filter(c -> c.session().equals(session)).ifPresent(c -> identity(c.project()));
            }
        }, Platform::runLater);
        reload.setOnFinished(e -> { if (visible && alive()) refresh(); });
        changes = runtime.events().subscribe(Optional.of(session), EnumSet.of(Topic.VERSION_CREATED,
                Topic.CURRENT_CHANGED, Topic.ASSET_STATE_CHANGED, Topic.ISSUES_CHANGED,
                Topic.LINKS_CHANGED, Topic.ORDER_CHANGED, Topic.STEP_CHANGED,
                Topic.TASK_CHANGED, Topic.CANDIDATE_CHANGED), e -> Platform.runLater(() -> {
                    if (!alive()) return;
                    stale = true;
                    if (visible) reload.playFromStart();
                }));
    }

    private EvidenceRead reader() { return new EvidenceRead(session, runtime::session, Platform::runLater); }
    private boolean alive() { return !closed && runtime.session().filter(session::equals).isPresent(); }

    private void identity(ProjectInfo project) {
        var title = Ui.label(project.name(), "headline");
        title.setMinWidth(0);
        title.setTooltip(new Tooltip(project.name()));
        var properties = Ui.button("项目属性", Icon.SETTINGS, () -> properties(project));
        properties.getStyleClass().add("flat");
        properties.setMinWidth(Region.USE_PREF_SIZE);
        var refresh = Ui.icon(Icon.REFRESH, "刷新项目概览", () -> {
            host.thumbnails().invalidateCache();
            refresh();
        });
        header.getStyleClass().add("overview-heading");
        header.getChildren().setAll(Ui.row(8, title, Ui.spacer(), properties, refresh));
        if (project.description() != null && !project.description().isBlank()) {
            var about = new Label(project.description().strip().replaceAll("\\s+", " "));
            about.setMinWidth(0);
            header.getChildren().add(about);
        }
        var path = Ui.button(project.directory().toString(), Icon.FOLDER, () -> host.reveal(project.directory()));
        path.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        path.setMinWidth(0);
        path.getStyleClass().addAll("flat", "overview-path");
        Ui.describe(path, "打开项目目录  " + project.directory());
        header.getChildren().add(Ui.row(4, path,
                Ui.icon(Icon.STACK, "复制项目路径", () -> host.copyPath(project.directory()))));
    }

    private void properties(ProjectInfo project) {
        var dialog = new Dialog<Void>();
        dialog.initOwner(root.getScene().getWindow());
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("项目属性");
        var pane = dialog.getDialogPane();
        pane.getButtonTypes().add(ButtonType.CLOSE);
        ((Button) pane.lookupButton(ButtonType.CLOSE)).setText("关闭");
        var description = new TextArea(Objects.requireNonNullElse(project.description(), ""));
        description.setPromptText("未填写简介");
        description.setEditable(false);
        description.setWrapText(true);
        description.setPrefRowCount(4);
        var body = new VBox(6, Ui.label("项目名称", "section"), field(project.name()),
                Ui.label("简介", "section"), description,
                Ui.label("项目目录", "section"), field(project.directory().toString()),
                Ui.label("项目标识", "section"), field(project.id().value().toString()));
        body.setPrefWidth(420);
        pane.setContent(body);
        dialog.show();
    }

    private static TextField field(String value) {
        var field = new TextField(value);
        field.setEditable(false);
        return field;
    }

    private void refresh() {
        stale = false;
        reload.stop();
        notice.setVisible(true);
        planStatus.invalidate();
        data.start(runtime.overview()::load, this::render, code -> {
            notice.setVisible(false);
            releaseImages();
            content.getChildren().setAll(retry(code, this::refresh));
        });
        refreshRecovery();
    }

    private static Node retry(Code failure, Runnable retry) {
        var message = Ui.label(Feedback.describe(failure), "error");
        message.setWrapText(true);
        return Ui.row(6, message, Ui.button("重试", Icon.REFRESH, retry));
    }

    private void render(Snapshot snapshot) {
        releaseImages();
        notice.setVisible(false);
        if (snapshot.counts().isEmpty()) {
            content.getChildren().setAll(empty(), pending, drafts);
            return;
        }

        var main = new VBox(16);
        if (!snapshot.frames().isEmpty() || !snapshot.pages().isEmpty()) {
            main.getChildren().add(gallery(snapshot));
        }
        var work = new VBox(4, Ui.label("继续工作", "section"), drafts);
        work.setId("overview-work");
        var plans = new VBox(4);
        plans.managedProperty().bind(Bindings.isNotEmpty(plans.getChildren()));
        work.getChildren().add(plans);
        var ids = snapshot.plans().stream().map(Resume::plan).toList();
        planStatus.start(q -> host.planReviews().overview(q, ids), rows -> {
            for (var resume : snapshot.plans()) {
                var badge = rows.stream().filter(row -> row.plan().id().equals(resume.plan()))
                        .map(PlanReview::badge).findFirst().orElse("请核对计划");
                var link = item(Icon.PLAN, "更新计划 · " + resume.target(), badge + " · 还剩 " + resume.remaining() + " 步",
                        () -> open(EvidenceViews.plan(session, resume.plan(), resume.step())));
                link.setId("overview-plan-" + resume.plan());
                plans.getChildren().add(link);
            }
            if (ids.isEmpty() && !rows.isEmpty() && PlansPanel.completed(rows.getFirst().plan())) {
                plans.getChildren().add(item(Icon.CHECK, "更新计划", "已全部完成",
                        () -> open(EvidenceViews.plan(session, null, null))));
            }
        }, code -> plans.getChildren().add(retry(code, this::refresh)));
        var recent = Ui.label("最近保存", "muted");
        var list = new VBox(2, recent);
        for (var save : snapshot.recent()) {
            var asset = save.caption();
            String version = "V" + asset.number() + (!asset.current() ? "  历史版" : !asset.active() ? "  已停用" : "");
            var entry = item(Icon.kind(asset.kind()), asset.name(), version,
                    () -> open(EvidenceViews.at(host.registered(View.EDIT) ? View.EDIT : View.HISTORY, session, asset.ref())));
            var when = Ui.label(DATE.format(save.at()), "muted");
            when.setMinWidth(Region.USE_PREF_SIZE);
            when.visibleProperty().bind(list.widthProperty().greaterThan(335));
            when.managedProperty().bind(when.visibleProperty());
            var graph = Ui.icon(Icon.GRAPH, "查看依赖图 · " + asset.name() + " V" + asset.number(), () -> host.graph(asset.ref(), null));
            HBox.setHgrow(entry, Priority.ALWAYS);
            list.getChildren().add(Ui.row(6, entry, when, graph));
        }
        work.getChildren().add(list);
        main.getChildren().add(work);
        var side = new VBox(20, attention(snapshot), categories(snapshot));
        var split = new GridPane();
        split.setHgap(30);
        split.setVgap(18);
        split.setMinWidth(0);
        side.setMinWidth(0);
        main.setMinWidth(0);
        // A single-column grid must grow with its content, including after the thumbnails resize.
        main.setMinHeight(Region.USE_PREF_SIZE);
        side.setMinHeight(Region.USE_PREF_SIZE);
        split.setMinHeight(Region.USE_PREF_SIZE);
        split.add(main, 0, 0);
        split.add(side, 1, 0);
        split.widthProperty().addListener((p, old, width) -> {
            boolean wide = width.doubleValue() >= 710;
            if (wide != (old.doubleValue() >= 710)) arrange(split, side, wide);
        });
        arrange(split, side, false);
        content.getChildren().setAll(split);
    }

    private static void arrange(GridPane split, VBox side, boolean wide) {
        GridPane.setConstraints(side, wide ? 1 : 0, wide ? 0 : 1);
        var primary = new ColumnConstraints();
        primary.setPercentWidth(wide ? 61 : 100);
        var secondary = new ColumnConstraints();
        secondary.setPercentWidth(39);
        split.getColumnConstraints().setAll(wide ? List.of(primary, secondary) : List.of(primary));
    }

    private Node empty() {
        var title = Ui.label("开始创作", "headline");
        var subtitle = Ui.label("从一段原文、一个角色或一张画稿开始。", "muted");
        subtitle.setWrapText(true);
        var tips = new VBox(10, title, subtitle);
        tips.getStyleClass().add("overview-empty");
        tips.setMaxWidth(560);
        var create = Ui.button("体验示例项目", Icon.BOOK, host::openSample);
        create.setId("overview-sample");
        var example = Ui.label("通过《潮汐邮局》了解资产依赖与版本管理", "muted");
        example.setWrapText(true);
        var library = Ui.button("新建设定", Icon.PLUS, host::newSetting);
        var imports = Ui.button("导入原文或图片", Icon.FOLDER, () -> open(EvidenceViews.at(View.LIBRARY, session, null)));
        imports.setDisable(!host.registered(View.LIBRARY));
        library.setDisable(!host.registered(View.EDIT));
        library.getStyleClass().add("primary");
        tips.getChildren().addAll(new FlowPane(8, 8, library, imports), new Separator(), example, create);
        return tips;
    }

    private Node attention(Snapshot snapshot) {
        var block = new VBox(4, Ui.label("待处理事项", "section"));
        for (var kind : IssueKind.values()) {
            var reason = switch (kind) {
                case CHANGED -> "版本变化";
                case DISABLED -> "停用引用";
                case BROKEN -> "引用断点";
            };
            var count = snapshot.issues().getOrDefault(kind, new Issues(0, 0));
            var icon = switch (kind) {
                case CHANGED -> Icon.HISTORY;
                case DISABLED -> Icon.MINUS;
                case BROKEN -> Icon.WARNING;
            };
            var row = item(icon, reason, count.problems() + " 个问题 · " + count.assets() + " 项资产",
                    () -> host.showIssues(kind));
            if (count.problems() != 0) row.getStyleClass().add(kind == IssueKind.BROKEN ? "danger-text" : "attention");
            block.getChildren().add(row);
        }
        block.getChildren().addAll(item(Icon.PLAN, "更新计划", snapshot.unfinished() + " 项未完成",
                () -> open(EvidenceViews.plan(session, null, null))), pending);
        return block;
    }

    private Node categories(Snapshot snapshot) {
        var grid = new GridPane();
        grid.setHgap(6);
        grid.setVgap(3);
        for (int i = 0; i < 2; i++) {
            var column = new ColumnConstraints();
            column.setPercentWidth(50);
            grid.getColumnConstraints().add(column);
        }
        var kinds = List.of(Kind.NOVEL, Kind.CHAPTER, Kind.CHARACTER, Kind.SCENE, Kind.PROP,
                Kind.IMAGE, Kind.SCRIPT, Kind.SHOT, Kind.FRAME, Kind.PAGE);
        int slot = 0;
        for (var kind : kinds) {
            String label = switch (kind) {
                case NOVEL -> "小说原文";
                case IMAGE -> "参考图片";
                case PAGE -> "排版页面";
                case SCRIPT -> "剧本";
                default -> EvidenceViews.kind(kind);
            };
            long total = snapshot.counts().getOrDefault(kind, 0L);
            var link = item(Icon.kind(kind), label, String.valueOf(total), () -> host.showCategory(kind));
            link.setId("overview-" + kind.name().toLowerCase(Locale.ROOT));
            grid.add(link, slot % 2, slot / 2);
            slot++;
        }
        var hint = Ui.label("含已停用资产", "muted");
        return new VBox(7, Ui.row(6, Ui.label("创作内容", "section"), Ui.spacer(), hint), grid);
    }

    private static Button item(Icon icon, String text, String suffix, Runnable action) {
        var button = new Button();
        button.getStyleClass().addAll("flat", "overview-item");
        button.setMinWidth(0);
        button.setMaxWidth(Double.MAX_VALUE);
        var label = new Label(text, icon.node());
        label.setMinWidth(0);
        label.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(label, Priority.ALWAYS);
        var detail = Ui.label(suffix, "muted");
        detail.setMinWidth(Region.USE_PREF_SIZE);
        var row = Ui.row(5, label, detail);
        row.setMouseTransparent(true);
        row.prefWidthProperty().bind(button.widthProperty().subtract(16));
        row.setMaxWidth(Region.USE_PREF_SIZE);
        button.setGraphic(row);
        button.setOnAction(e -> action.run());
        return Ui.describe(button, text + "  " + suffix);
    }

    private Node gallery(Snapshot snapshot) {
        var pictures = Ui.row(8);
        pictures.setMinHeight(Region.USE_PREF_SIZE);
        pictures.setMaxHeight(Region.USE_PREF_SIZE);
        // During a split resize JavaFX may already be laying out this row's VBox.
        // Recompute after that pulse so the new preferred height reaches the grid.
        pictures.widthProperty().addListener((o, before, after) ->
                Platform.runLater(() -> { if (alive()) sizeGallery(pictures); }));
        if (snapshot.frames().isEmpty() || snapshot.pages().isEmpty()) pages = snapshot.frames().isEmpty();
        var bar = Ui.row(6, Ui.label("最近作品", "section"), Ui.spacer());
        if (!snapshot.frames().isEmpty() && !snapshot.pages().isEmpty()) {
            var frames = new ToggleButton("画格");
            var layouts = new ToggleButton("页面");
            frames.setId("gallery-frames");
            layouts.setId("gallery-pages");
            var group = new ToggleGroup();
            group.getToggles().addAll(frames, layouts);
            group.selectToggle(pages ? layouts : frames);
            group.selectedToggleProperty().addListener((p, old, selection) -> {
                if (selection == null) group.selectToggle(old);
                else if (pages != (selection == layouts)) {
                    pages = selection == layouts;
                    pictures(pictures, pages ? snapshot.pages() : snapshot.frames());
                }
            });
            bar.getChildren().addAll(frames, layouts);
        }
        pictures(pictures, pages ? snapshot.pages() : snapshot.frames());
        return new VBox(8, bar, pictures);
    }

    private void sizeGallery(HBox row) {
        int count = Math.max(1, row.getChildren().size());
        double width = (row.getWidth() - 8 * (count - 1)) / count - 8;
        row.setPrefHeight(36 + Math.ceil(Math.clamp(width * (pages ? .78 : .5625), 56, 182)));
    }

    private void pictures(HBox row, List<Saved> saves) {
        releaseImages();
        row.getChildren().clear();
        for (var save : saves) {
            var asset = save.caption();
            var image = new ThumbnailView(host.thumbnails(), Icon.kind(asset.kind()).node(24));
            var button = new Button(asset.name(), image);
            button.getStyleClass().addAll("flat", "overview-picture");
            button.setContentDisplay(ContentDisplay.TOP);
            button.setMinWidth(0);
            button.setPrefWidth(0);
            button.setMaxWidth(340);
            HBox.setHgrow(button, Priority.ALWAYS);
            image.prefWidthProperty().bind(button.widthProperty().subtract(8));
            image.prefHeightProperty().bind(row.prefHeightProperty().subtract(36));
            image.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
            button.prefHeightProperty().bind(row.prefHeightProperty());
            button.setMaxHeight(Region.USE_PREF_SIZE);
            Ui.describe(button, "查看「" + asset.name() + "」第 " + asset.number() + " 版");
            button.setOnAction(e -> open(EvidenceViews.at(host.registered(View.EDIT) ? View.EDIT : View.HISTORY, session, asset.ref())));
            row.getChildren().add(button);
            previews.put(image, asset.ref());
            if (visible) image.show(session, asset.ref());
        }
        sizeGallery(row);
    }

    private void releaseImages() {
        previews.keySet().forEach(ThumbnailView::close);
        previews.clear();
    }

    private void open(Location target) {
        if (!visible || !alive()) return;
        host.open(target).whenCompleteAsync((reply, error) -> {
            if (!visible || !alive()) return;
            if (error != null) host.notifyUser("无法打开，请刷新后重试", Optional.empty());
            else if (reply.status() != Status.OK) host.notifyUser("无法打开", Optional.of(reply.problem()));
        }, Platform::runLater);
    }

    // Draft autosaves and delivery acknowledgments have no asset event. Refresh only the small
    // recovery area on activation, then recheck pending operations at the point of opening a draft.
    void refreshRecovery() {
        if (!visible || !alive()) return;
        draftPage.invalidate();
        resume.invalidate();
        recovery.start(q -> runtime.pending(Optional.of(session)), operations -> {
            pending.getChildren().clear();
            if (!operations.isEmpty()) {
                drafts.getChildren().clear();
                pending.getChildren().add(item(Icon.REFRESH, "待核对操作", operations.size() + " 项", host::checkPending));
                drafts.getChildren().add(Ui.label("请先核对操作，再检查可恢复的草稿。", "muted"));
            } else loadDrafts(null);
        }, code -> {
            drafts.getChildren().clear();
            pending.getChildren().setAll(retry(code, this::refreshRecovery));
        });
    }

    private void loadDrafts(Window next) {
        draftPage.start(q -> runtime.drafts().list(next == null ? new Window(q, 0, 4, null) : next, null), batch -> {
            drafts.getChildren().clear();
            if (batch.items().isEmpty()) return;
            var bar = Ui.row(6, Ui.label("已暂存的草稿", "muted"), Ui.spacer());
            drafts.getChildren().add(bar);
            if (next != null) {
                bar.getChildren().add(Ui.icon(Icon.UP, "返回最新草稿", () -> loadDrafts(null)));
            }
            if (batch.nextOffset() != null) {
                bar.getChildren().add(Ui.icon(Icon.DOWN, "下一批草稿", () ->
                        loadDrafts(new Window(batch.query(), batch.nextOffset(), 4, batch.revision()))));
            }
            for (var head : batch.items()) {
                View view = head.kind() == Kind.PAGE ? View.PAGE : View.EDIT;
                boolean available = host.registered(view)
                        && (view == View.PAGE || head.kind() == Kind.FRAME || EditorRoutes.editable(head.kind()));
                var entry = item(Icon.kind(head.kind()), EvidenceViews.kind(head.kind()) + " · "
                                + DATE.format(head.savedAt()) + (head.sequence() > 0 ? " · 第 " + head.sequence() + " 次编辑" : ""),
                        available ? "恢复草稿" : "此类草稿暂不支持恢复", () -> restore(head, view));
                entry.setId("restore-draft-" + head.id().value());
                entry.setDisable(!available);
                drafts.getChildren().add(entry);
            }
        }, code -> drafts.getChildren().setAll(retry(code, this::refreshRecovery)));
    }

    private void restore(DraftHead head, View view) {
        resume.start(q -> runtime.pending(Optional.of(session)), operations -> {
            if (!operations.isEmpty()) {
                refreshRecovery();
                host.checkPending();
                return;
            }
            open(new Location(view, session, head.base() == null ? null : head.base().asset(), null, null,
                    head.id(), null, null, null, null, null, null));
        }, code -> host.notifyUser(Feedback.describe(code), Optional.empty()));
    }

    @Override public void activate(Location target) {
        if (visible || !alive()) return;
        visible = true;
        if (stale) refresh();
        else {
            previews.forEach((image, ref) -> image.show(session, ref));
            refreshRecovery();
        }
    }

    @Override public void deactivate() {
        visible = false;
        reload.stop();
        previews.keySet().forEach(ThumbnailView::clear);
        recovery.invalidate();
        draftPage.invalidate();
        resume.invalidate();
    }

    @Override public void close() {
        closed = true;
        deactivate();
        changes.close();
        data.invalidate();
        planStatus.invalidate();
        releaseImages();
    }

    @Override public Location location() { return location; }
    @Override public Node content() { return root; }
    @Override public boolean dirty() { return false; }
    @Override public Set<TabAction> enabled() { return Set.of(); }
    @Override public CompletionStage<Result<Leave>> requestLeave() { return FxWorkbench.success(Leave.CLEAN); }
    @Override public CompletionStage<Result<Unit>> execute(TabAction action) {
        return FxWorkbench.failure(Code.STATE_CONFLICT, "项目概览不支持此操作");
    }
    @Override public CompletionStage<Result<Unit>> discardConfirmed() {
        return FxWorkbench.failure(Code.STATE_CONFLICT, "没有可放弃的编辑");
    }
}

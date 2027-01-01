package org.panelweft.editor.ui;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.ImageContent;
import org.panelweft.api.Kind;
import org.panelweft.api.NovelContent;
import org.panelweft.api.PageLayout;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Problem;
import org.panelweft.api.Purpose;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Summary;
import org.panelweft.api.TextContent;
import org.panelweft.api.Topic;
import org.panelweft.api.Unit;
import org.panelweft.api.VersionInfo;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.model.AssetDetailState;
import org.panelweft.editor.model.AssetListState;
import org.panelweft.editor.model.ImportPhase;
import org.panelweft.editor.model.LoadPhase;
import org.panelweft.editor.runtime.EditorEventRouter;
import org.panelweft.editor.runtime.PreviewLoader;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.AssetBrowserController;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.HandEditController;
import org.panelweft.editor.service.ImageImportController;
import org.panelweft.editor.service.TxtImportController;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.Ui;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;
import org.panelweft.ui.WorkspaceTab;

/**
 * Library view: type/name filter, paged list, exact detail and version history.
 * Event notifications only trigger re-reads; the tab never writes business data.
 * The tab keeps its initial view-level location so navigating to 资产库 reuses this tab.
 */
public final class LibraryTab implements WorkspaceTab {
    private static final List<String> TYPES = List.of("全部", "原文", "章节", "角色", "场景", "道具", "脚本", "分镜", "素材", "画格", "页面");
    private static final Set<Topic> TOPICS = Set.of(Topic.VERSION_CREATED, Topic.CURRENT_CHANGED,
            Topic.ASSET_STATE_CHANGED, Topic.LINKS_CHANGED, Topic.ISSUES_CHANGED, Topic.ORDER_CHANGED);

    private final Session session;
    private final Location initial;
    private final EditorServices services;
    private final Workbench workbench;
    private final UiScheduler ui;
    private final AssetBrowserController controller;
    private final EditorEventRouter router;
    private VBox root;
    private VBox mainBox;
    private final PreviewLoader previews;
    private PreviewLoader.Request previewRequest;
    private Detail rendered;
    private boolean refreshing;
    private Runnable changed = () -> { };
    private ComboBox<String> typeBox;
    private TextField searchField;
    private CheckBox includeDisabledBox;
    private ListView<Summary> list;
    private VBox detailBox;
    private ScrollPane detailScroll;
    private ListView<VersionInfo> versionsList;
    private Label footerLabel;
    private Button loadMoreButton;
    private Button retryButton;
    private Button versionsButton;
    private Button moreVersionsButton;
    private Label versionsStatusLabel;
    private boolean closed;
    private boolean built;
    private TxtImportController txtImport;
    private NovelImportPane novelImportPane;
    private ImageImportController imageImport;
    private ImageImportPane imageImportPane;
    private HandEditController handEdit;
    private HandEditPane handEditPane;
    private Consent consent;
    private boolean returning;

    private record Consent(Object owner, long revision, boolean formatConfirmed) { }

    public LibraryTab(EditorServices services, Workbench workbench, UiScheduler ui, Location target) {
        this.session = target.session();
        this.initial = new Location(View.LIBRARY, session, null, null, null, null,
                null, null, null, null, null, null);
        this.services = services;
        this.workbench = workbench;
        this.ui = ui;
        this.controller = new AssetBrowserController(session, services.queries(), ui, () -> !closed,
                this::onControllerChanged);
        this.router = new EditorEventRouter(services.events(), ui);
        this.previews = new PreviewLoader(session, services.resources(), ui, () -> !closed,
                PreviewLoader.javaFxDecoder());
        this.router.bind(session, TOPICS, this::onEvent);
    }

    public void onChanged(Runnable listener) {
        if (!closed) changed = java.util.Objects.requireNonNull(listener);
    }

    public boolean ownsPending(PendingOperation operation) {
        if (closed || operation == null || !session.project().equals(operation.key().project())) return false;
        if (txtImport != null) return txtImport.saves().ownsPending(operation);
        if (handEdit != null) return handEdit.saves().ownsPending(operation);
        var batch = imageImport == null ? null : imageImport.batch();
        if (batch == null || !batch.batchId().equals(operation.batch())) return false;
        return batch.items().stream().anyMatch(item -> operation.key().equals(item.currentKey())
                && item.prepared() != null && item.prepared().image().id().equals(operation.resource())
                && (item.phase() == ImportPhase.SUBMITTING || item.phase() == ImportPhase.UNKNOWN
                || item.pendingDelivery() != null || item.acknowledging()));
    }

    public AssetBrowserController controller() {
        return controller;
    }

    private void onControllerChanged() {
        if (built && !closed) refresh();
    }

    private void onSubChanged() {
        if (closed) return;
        if (novelImportPane != null) novelImportPane.refresh();
        if (imageImportPane != null) imageImportPane.refresh();
        if (handEditPane != null) handEditPane.refresh();
        changed.run();
    }

    private boolean hasSubpage() {
        return txtImport != null || imageImport != null || handEdit != null;
    }

    public void startImport(boolean images) {
        if (closed) return;
        if (hasSubpage()) {
            if (images && imageImport != null || !images && txtImport != null) return;
            workbench.notifyUser("请先返回资产管理，再开始另一项导入", Optional.empty());
            return;
        }
        if (images) openImageImport();
        else openNovelImport();
    }

    TxtImportController beginNovelImport() {
        if (closed || hasSubpage()) throw new IllegalStateException("资料库子页面不可替换");
        txtImport = new TxtImportController(session, services.commands(), services.structures(),
                services.drafts(), services.projects(), services.tasks(), ui, () -> !closed,
                this::onSubChanged, org.panelweft.editor.model.TextReadLimits.DEFAULT);
        return txtImport;
    }

    private void openNovelImport() {
        if (closed || hasSubpage()) return;
        var owner = beginNovelImport();
        novelImportPane = new NovelImportPane(owner, workbench, ref -> {
            if (!closed && txtImport == owner && !dirty()) {
                closeSubpage();
                openEditor(ref.asset(), ref);
            }
        });
        showSubpage(novelImportPane);
    }

    ImageImportController beginImageImport() {
        if (closed || hasSubpage()) throw new IllegalStateException("资料库子页面不可替换");
        imageImport = new ImageImportController(session, services.resources(), services.commands(),
                services.tasks(), services.projects(), ui, () -> !closed, this::onSubChanged);
        return imageImport;
    }

    private void openImageImport() {
        if (closed || hasSubpage()) return;
        imageImportPane = new ImageImportPane(beginImageImport(), workbench);
        showSubpage(imageImportPane);
    }

    HandEditController beginHandEdit() {
        if (closed || hasSubpage()) throw new IllegalStateException("资料库子页面不可替换");
        handEdit = new HandEditController(session, services.resources(), services.commands(),
                services.queries(), services.drafts(), services.projects(), ui, () -> !closed,
                this::onSubChanged);
        return handEdit;
    }

    private void openHandEdit() {
        if (closed || hasSubpage()) return;
        Detail detail = controller.detail().detail();
        if (detail == null || detail.kind() != Kind.FRAME || !detail.info().ability().writable()
                || !detail.info().ref().equals(detail.info().current())) {
            workbench.notifyUser("请选择画格的当前版本，再追加手修稿", Optional.empty());
            return;
        }
        handEditPane = new HandEditPane(beginHandEdit(), workbench, detail.info().ref(), saved -> onSubChanged());
        showSubpage(handEditPane);
    }

    private void showSubpage(Region pane) {
        var back = Ui.toolbar(Ui.button("返回资产管理", Icon.LEFT, this::returnToLibrary));
        root.getChildren().setAll(back, EditorLayout.scroll(pane));
        changed.run();
    }

    void returnToLibrary() {
        if (closed || returning || !hasSubpage()) return;
        returning = true;
        var book = txtImport;
        var images = imageImport;
        var frame = handEdit;
        requestLeave().thenCompose(answer -> {
            if (answer.value() == Leave.CLEAN) return EditorResults.completed(EditorResults.ok(Unit.DONE));
            if (answer.value() != Leave.DISCARD) return EditorResults.<Unit>completedFailure(Code.CANCELLED);
            Consent expected = consent;
            return ui.deliver(() -> workbench.confirm("返回资产管理", "放弃当前未保存的输入并返回资产管理？"))
                    .thenCompose(choice -> {
                        if (closed || choice.status() != Status.OK || !choice.value() || expected != consent) {
                            return EditorResults.completedFailure(Code.CANCELLED);
                        }
                        return discardConfirmed();
                    });
        }).whenComplete((result, error) -> ui.run(() -> {
            returning = false;
            if (closed || book != txtImport || images != imageImport || frame != handEdit) return;
            consent = null;
            if (error != null || result == null) {
                workbench.notifyUser("返回失败，请保留输入并重试", Optional.empty());
            } else if (result.status() == Status.OK && !dirty()) {
                closeSubpage();
            }
        }));
    }

    private void closeSubpage() {
        if (dirty()) return;
        consent = null;
        if (txtImport != null) txtImport.close();
        if (imageImport != null) imageImport.close();
        if (handEdit != null) handEdit.close();
        txtImport = null;
        novelImportPane = null;
        imageImport = null;
        imageImportPane = null;
        handEdit = null;
        handEditPane = null;
        if (built && !closed) root.getChildren().setAll(mainBox);
        changed.run();
    }

    private void onEvent(org.panelweft.api.Event event) {
        if (closed) return;
        var state = controller.search().state();
        if (state.filter() != null) controller.reload(state.filter());
        var current = controller.detail();
        if (current.asset() == null) return;
        if (event.version() != null && !event.version().asset().equals(current.asset())) return;
        boolean pinned = current.shownRef() != null
                && (current.detail() == null || !current.shownRef().equals(current.detail().info().current()));
        boolean versionsOpen = current.asset().equals(controller.versionsAsset());
        if (pinned) controller.pin(current.shownRef());
        else controller.select(current.asset());
        if (versionsOpen) controller.loadVersions(current.asset(), Purpose.MANAGE);
    }

    @Override
    public Node content() {
        if (root == null) build();
        return root;
    }

    private void build() {
        root = new VBox();
        root.setMinSize(0, 0);
        typeBox = new ComboBox<>();
        typeBox.getItems().setAll(TYPES);
        typeBox.setValue("全部");
        typeBox.setAccessibleText("资产类别");
        typeBox.setOnAction(event -> search());
        searchField = new TextField();
        searchField.setPromptText("按资产名称查找");
        searchField.setMinWidth(72);
        HBox.setHgrow(searchField, Priority.ALWAYS);
        searchField.setOnAction(event -> search());
        includeDisabledBox = new CheckBox("含停用");
        includeDisabledBox.setOnAction(event -> search());
        var filterRow = Ui.row(6, typeBox, searchField, Ui.icon(Icon.SEARCH, "查找", this::search),
                Ui.icon(Icon.CLOSE, "清除筛选", this::clear), includeDisabledBox);
        var importRow = EditorLayout.actions(Ui.label("资产管理", "headline"),
                Ui.button("导入原文…", Icon.BOOK, this::openNovelImport),
                Ui.button("导入图片…", Icon.IMAGE, this::openImageImport));
        list = new ListView<>();
        list.setMinWidth(138);
        // Reserve two lines even while an import temporarily detaches the list from the scene.
        list.setFixedCellSize(58);
        list.setAccessibleText("项目资产列表");
        list.setCellFactory(ignored -> new SummaryRow());
        list.getSelectionModel().selectedItemProperty().addListener((property, previous, next) -> {
            if (!refreshing && next != null && !closed) controller.select(next.id());
        });

        detailBox = new VBox(8);
        versionsList = new ListView<>();
        versionsList.setPrefHeight(126);
        versionsList.setMinSize(0, 88);
        versionsList.setAccessibleText("版本历史");
        versionsList.setPlaceholder(Ui.label("暂无版本历史", "muted"));
        versionsList.setCellFactory(ignored -> new VersionRow());
        versionsList.getSelectionModel().selectedItemProperty().addListener((p, previous, next) -> {
            if (!refreshing && next != null && !closed) controller.pin(next.ref());
        });
        versionsButton = Ui.button("版本历史", Icon.HISTORY, () -> {
            var asset = controller.detail().asset();
            if (asset != null) controller.loadVersions(asset, Purpose.MANAGE);
        });
        moreVersionsButton = Ui.button("加载更多版本", Icon.DOWN, controller::loadMoreVersions);
        versionsStatusLabel = EditorLayout.wrap(Ui.label("", "muted"));
        var versionsActions = EditorLayout.actions(versionsButton, moreVersionsButton);
        var info = new VBox(8, detailBox, versionsActions, versionsStatusLabel, versionsList);
        info.setPadding(new javafx.geometry.Insets(0, 6, 0, 12));
        info.setMinWidth(0);
        detailScroll = new ScrollPane(info);
        detailScroll.setMinWidth(180);
        detailScroll.setFitToWidth(true);
        var center = new SplitPane(list, detailScroll);
        center.setDividerPositions(.42);
        center.setMinHeight(144);
        VBox.setVgrow(center, Priority.ALWAYS);

        footerLabel = EditorLayout.wrap(Ui.label("", "muted"));
        HBox.setHgrow(footerLabel, Priority.ALWAYS);
        loadMoreButton = Ui.button("加载更多", Icon.DOWN, controller::loadMore);
        retryButton = Ui.button("重试", Icon.REFRESH, this::search);
        var footer = Ui.row(8, footerLabel, loadMoreButton, retryButton);
        footer.visibleProperty().bind(footerLabel.visibleProperty().or(loadMoreButton.visibleProperty())
                .or(retryButton.visibleProperty()));
        footer.managedProperty().bind(footer.visibleProperty());
        mainBox = new VBox(12, importRow, filterRow, center, footer);
        mainBox.setPadding(new javafx.geometry.Insets(12));
        mainBox.setMinSize(0, 0);
        VBox.setVgrow(mainBox, Priority.ALWAYS);
        root.getChildren().add(mainBox);
        built = true;
        refresh();
        search();
    }

    private static Kind kindOf(String label) {
        if (label == null) return null;
        return switch (label) {
            case "原文" -> Kind.NOVEL;
            case "章节" -> Kind.CHAPTER;
            case "页面" -> Kind.PAGE;
            case "角色" -> Kind.CHARACTER;
            case "场景" -> Kind.SCENE;
            case "道具" -> Kind.PROP;
            case "脚本" -> Kind.SCRIPT;
            case "分镜" -> Kind.SHOT;
            case "素材" -> Kind.IMAGE;
            case "画格" -> Kind.FRAME;
            default -> null;
        };
    }

    private void search() {
        if (closed) return;
        var filter = AssetBrowserController.filter(kindOf(typeBox == null ? null : typeBox.getValue()),
                searchField == null ? null : searchField.getText(), Purpose.MANAGE,
                includeDisabledBox != null && includeDisabledBox.isSelected());
        controller.reload(filter);
    }

    private void clear() {
        if (searchField != null) searchField.clear();
        includeDisabledBox.setSelected(false);
        if ("全部".equals(typeBox.getValue())) search();
        else typeBox.setValue("全部");
    }

    private void refresh() {
        if (!built || closed || refreshing) return;
        refreshing = true;
        try {
            refreshBrowser();
        } finally {
            refreshing = false;
        }
    }

    private void refreshBrowser() {
        AssetListState state = controller.search().state();
        if (!list.getItems().equals(state.items())) list.getItems().setAll(state.items());
        AssetDetailState detail = controller.detail();
        var selected = state.items().stream().filter(item -> item.id().equals(detail.asset())).findFirst();
        selected.ifPresentOrElse(item -> {
            if (!item.equals(list.getSelectionModel().getSelectedItem())) {
                list.getSelectionModel().select(item);
                if (!hasSubpage()) list.scrollTo(item);
            }
        }, list.getSelectionModel()::clearSelection);
        boolean more = state.nextOffset() != null && state.phase() == LoadPhase.LOADED;
        loadMoreButton.setVisible(more);
        loadMoreButton.setManaged(more);
        boolean failed = state.phase() == LoadPhase.FAILED;
        retryButton.setVisible(failed || state.moreProblem() != null);
        retryButton.setManaged(retryButton.isVisible());
        String footer = switch (state.phase()) {
            case IDLE -> "";
            case LOADING -> "加载中…";
            case EMPTY -> "";
            case FAILED -> "加载失败：" + EditorText.describe(state.problem())
                    + (state.items().isEmpty() ? "" : "（保留上次结果）");
            case LOADED -> state.loadingMore() ? "正在加载更多…"
                    : state.moreProblem() != null ? "加载更多失败：" + EditorText.describe(state.moreProblem()) : "";
        };
        footerLabel.setText(footer);
        styleState(footerLabel, failed ? "error" : "muted");
        list.setPlaceholder(Ui.label(switch (state.phase()) {
            case IDLE, LOADING -> "正在读取资产…";
            case FAILED -> "资产列表读取失败";
            case EMPTY, LOADED -> "没有匹配的资产";
        }, "muted"));
        if (rendered != detail.detail() || rendered == null) {
            if (previewRequest != null) previewRequest.close();
            previewRequest = null;
            rendered = detail.detail();
            detailBox.getChildren().clear();
            switch (detail.phase()) {
                case IDLE -> detailBox.getChildren().add(Ui.label("选择资产查看详情", "muted"));
                case LOADING -> detailBox.getChildren().add(Ui.label("正在读取详情…", "muted"));
                case FAILED -> detailBox.getChildren().addAll(EditorLayout.wrap(Ui.label("详情读取失败，"
                        + EditorText.describe(detail.problem()), "error")), Ui.button("重试", Icon.REFRESH, () -> {
                    if (detail.shownRef() != null) controller.pin(detail.shownRef());
                    else controller.select(detail.asset());
                }));
                case LOADED, EMPTY -> renderDetail(detail);
            }
        }
        if (!versionsList.getItems().equals(detail.versions())) versionsList.getItems().setAll(detail.versions());
        versionsButton.setManaged(detail.asset() != null);
        versionsButton.setVisible(versionsButton.isManaged());
        versionsList.setManaged(!detail.versions().isEmpty());
        versionsList.setVisible(versionsList.isManaged());
        detail.versions().stream().filter(item -> item.ref().equals(detail.shownRef())).findFirst()
                .ifPresentOrElse(item -> versionsList.getSelectionModel().select(item),
                        versionsList.getSelectionModel()::clearSelection);
        boolean moreVersions = detail.asset() != null && detail.asset().equals(controller.versionsAsset())
                && controller.versionsNextOffset() != null;
        moreVersionsButton.setVisible(moreVersions);
        moreVersionsButton.setManaged(moreVersions);
        Problem versionsProblem = controller.versionsProblem();
        versionsStatusLabel.setText(versionsProblem != null
                ? "版本历史读取失败：" + EditorText.describe(versionsProblem)
                : controller.versionsAsset() != null && controller.versionsQuery() == null ? "正在读取版本…" : "");
        styleState(versionsStatusLabel, versionsProblem != null ? "error" : "muted");
    }

    private static void styleState(Label label, String style) {
        label.getStyleClass().removeAll("muted", "error");
        label.getStyleClass().add(style);
    }

    private void renderDetail(AssetDetailState state) {
        Detail detail = state.detail();
        if (detail == null) return;
        var info = detail.info();
        boolean current = info.ref().equals(info.current());
        var title = EditorLayout.wrap(Ui.label(detail.name(), "section"));
        var badges = EditorLayout.actions(Ui.badge("V" + info.versionNumber() + (current ? " 当前" : " 历史"),
                current ? "accent" : "warning"), Ui.label(EditorText.kind(detail.kind()), "muted"));
        if (info.content() != Access.AVAILABLE) {
            badges.getChildren().add(Ui.badge(EditorText.access(info.content()), "danger"));
        }
        detailBox.getChildren().addAll(title, badges);
        if (info.ability().readable()) {
            var actions = EditorLayout.actions();
            if (isEditableKind(detail.kind())) {
                actions.getChildren().add(Ui.button(current ? "打开编辑" : "查看此版本", current ? Icon.EDIT : Icon.EYE,
                        () -> openEditor(state.asset(), info.ref())));
            }
            if (detail.kind() == Kind.SHOT && info.ability().selectable()) {
                var generate = Ui.button("生成画格", Icon.GENERATE,
                        () -> openAsset(View.GENERATE, state.asset(), info.ref()));
                generate.setId("library-generate");
                actions.getChildren().add(generate);
            } else if (detail.kind() == Kind.FRAME) {
                var frame = Ui.button("查看画格", Icon.IMAGE, () -> openAsset(View.FRAME, state.asset(), info.ref()));
                frame.setId("library-frame");
                actions.getChildren().add(frame);
            } else if (detail.kind() == Kind.PAGE) {
                boolean edit = current && info.ability().writable();
                var page = Ui.button(edit ? "编辑页面" : "查看此页版", Icon.PAGE,
                        () -> openAsset(View.PAGE, state.asset(), edit ? null : info.ref()));
                page.setId("library-page");
                actions.getChildren().add(page);
            }
            if (!actions.getChildren().isEmpty()) detailBox.getChildren().add(actions);
        }
        if (current && detail.kind() == Kind.FRAME && info.ability().writable()) {
            detailBox.getChildren().add(Ui.button("追加手修稿…", Icon.EDIT, this::openHandEdit));
        }
        if (detail.content() instanceof ImageContent image && info.ability().readable()) {
            var view = new ImageView();
            view.setPreserveRatio(true);
            view.fitWidthProperty().bind(javafx.beans.binding.Bindings.createDoubleBinding(() ->
                    Math.max(1, Math.min(512, detailScroll.getViewportBounds().getWidth() - 18)),
                    detailScroll.viewportBoundsProperty()));
            view.setFitHeight(320);
            var feedback = EditorLayout.wrap(Ui.label("正在读取图片…", "muted"));
            var retry = Ui.button("重试预览", Icon.REFRESH, () -> {
                previews.invalidateCache();
                controller.pin(info.ref());
            });
            retry.setVisible(false);
            retry.managedProperty().bind(retry.visibleProperty());
            detailBox.getChildren().addAll(view, feedback, retry);
            previewRequest = previews.requestThumbnail(image.resource(), 512, 320, preview -> {
                if (closed || rendered != detail) return;
                view.setImage(preview.image() instanceof Image value ? value : null);
                feedback.setText(preview.message());
                retry.setVisible(preview.isRetryable());
            });
        } else if (detail.content() instanceof TextContent text && !text.text().isBlank()) {
            var content = new javafx.scene.control.TextArea(text.text());
            content.setEditable(false);
            content.setWrapText(true);
            content.setPrefRowCount(6);
            detailBox.getChildren().add(content);
        } else if (detail.content() instanceof NovelContent book) {
            detailBox.getChildren().add(Ui.label("共 " + book.chapters().size() + " 章", "muted"));
        } else if (detail.content() instanceof PageLayout page) {
            detailBox.getChildren().add(Ui.label("共 " + page.slots().size() + " 个画格位置", "muted"));
        }
        if (info.sourceNote() != null) detailBox.getChildren().add(EditorLayout.wrap(Ui.label("来源 · " + info.sourceNote(), "muted")));
        if (info.changeNote() != null) detailBox.getChildren().add(EditorLayout.wrap(Ui.label("变更 · " + info.changeNote(), "muted")));
        if (!detail.effective().isEmpty()) {
            var trace = new Location(View.TRACE, session, state.asset(), info.ref(), null, null,
                    null, null, null, null, null, null);
            detailBox.getChildren().add(Ui.button("依赖追溯 · " + detail.effective().size() + " 处引用", Icon.STACK,
                    () -> workbench.open(trace).whenComplete((result, error) -> ui.run(() -> {
                        if (!closed && (error != null || result == null || result.status() != Status.OK)) {
                            workbench.notifyUser("无法打开依赖追溯，请重试",
                                    result == null ? Optional.empty() : Optional.ofNullable(result.problem()));
                        }
                    }))));
        }
        if (!detail.original().equals(detail.effective())) {
            detailBox.getChildren().add(EditorLayout.wrap(Ui.label("此版本的引用已更正", "hint")));
        }
    }

    private static boolean isEditableKind(Kind kind) {
        return kind == Kind.CHARACTER || kind == Kind.SCENE || kind == Kind.PROP || kind == Kind.NOVEL
                || kind == Kind.SCRIPT || kind == Kind.SHOT;
    }

    /**
     * Match the resource tree's exact novel route. Settings may use an asset-only current route.
     * Historical viewing always keeps the exact Ref. A failed open keeps the current selection.
     */
    public void openEditor(AssetId asset, Ref exact) {
        openAsset(View.EDIT, asset, exact);
    }

    private void openAsset(View view, AssetId asset, Ref exact) {
        if (closed || asset == null) return;
        var target = new Location(view, session, asset, exact, null, null,
                null, null, null, null, null, null);
        workbench.open(target).whenComplete((result, error) -> ui.run(() -> {
            if (closed) return;
            if (error != null || result == null || result.status() != Status.OK) {
                workbench.notifyUser("无法打开工作区，已保留当前选择",
                        result == null ? Optional.empty() : Optional.ofNullable(result.problem()));
            }
        }));
    }

    private final class SummaryRow extends ListCell<Summary> {
        @Override
        protected void updateItem(Summary item, boolean empty) {
            super.updateItem(item, empty);
            setGraphic(null);
            setText(null);
            setTooltip(null);
            if (empty || item == null) return;
            var icon = Icon.kind(item.kind()).node();
            var name = Ui.label(item.name(), "project-name");
            String basic = EditorText.kind(item.kind()) + " · V" + item.currentVersionNumber();
            String permission = item.content() == Access.AVAILABLE ? "" : " · " + EditorText.access(item.content());
            String full = basic + " / 共 " + item.versionCount() + " 版" + permission;
            var meta = Ui.label(full, "muted");
            meta.textProperty().bind(javafx.beans.binding.Bindings.when(list.widthProperty().lessThan(252))
                    .then(basic + permission).otherwise(full));
            var text = new VBox(2, name, meta);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            var badges = new VBox(2);
            badges.setMinWidth(Region.USE_PREF_SIZE);
            if (!item.active()) badges.getChildren().add(Ui.badge("已停用", "warning"));
            if (!item.problems().isEmpty()) badges.getChildren().add(Ui.badge("问题 " + item.problems().size(), "warning"));
            var row = new HBox(8, icon, text, badges);
            row.prefWidthProperty().bind(list.widthProperty().subtract(28));
            setTooltip(new Tooltip(item.name() + " · " + full));
            row.setAlignment(Pos.CENTER_LEFT);
            setGraphic(row);
        }
    }

    private static final class VersionRow extends ListCell<VersionInfo> {
        @Override
        protected void updateItem(VersionInfo item, boolean empty) {
            super.updateItem(item, empty);
            setGraphic(null);
            if (empty || item == null) {
                setText(null);
                return;
            }
            boolean current = item.ref().equals(item.current());
            var row = Ui.row(6, Ui.badge("V" + item.versionNumber() + (current ? " 当前" : " 历史"),
                    current ? "accent" : "warning"));
            String origin = switch (item.origin()) {
                case IMPORTED -> "导入";
                case GENERATED -> "生成";
                case MANUAL -> "手工编辑";
            };
            row.getChildren().add(Ui.label(origin + (item.content() == Access.AVAILABLE ? ""
                    : " · " + EditorText.access(item.content())) + (item.inUse() ? " · 在用" : ""), "muted"));
            setGraphic(row);
        }
    }

    @Override
    public Location location() {
        return initial;
    }

    @Override
    public void activate(Location target) {
        if (closed) return;
        if (target != null && !session.equals(target.session())) return;
        if (hasSubpage() && target != null && (target.exact() != null || target.asset() != null)) {
            workbench.notifyUser("已保留当前操作。请先返回资产管理，再查看所选资产", Optional.empty());
            return;
        }
        if (target != null && target.exact() != null) {
            controller.pin(target.exact());
        } else if (target != null && target.asset() != null) {
            controller.select(target.asset());
        } else if (built && controller.search().phase() == LoadPhase.IDLE) {
            search();
        }
    }

    @Override public void deactivate() { }

    private String leaveBlockReason() {
        if (imageImport != null) return imageImport.leaveBlockReason();
        if (txtImport != null && txtImport.reading()) return "正在读取原文，请取消读取或等待完成";
        if (handEdit != null && handEdit.preparing()) return "正在准备手修图，请等待完成";
        if (handEdit != null && handEdit.releasePending()) return "旧准备释放失败，请先重试释放";
        if (handEdit != null && handEdit.cleaning() || txtImport != null && txtImport.discarding()) {
            return "正在清理草稿或准备，请等待完成";
        }
        if (handEdit != null && handEdit.saving() || txtImport != null && txtImport.saving()) {
            return "正在保存，请等待结果";
        }
        var saves = handEdit != null ? handEdit.saves() : txtImport != null ? txtImport.saves() : null;
        if (saves == null) return null;
        if (saves.hasPendingUnknown()) return "保存结果待核对，请先核对原操作";
        if (saves.acknowledging()) return "正在确认交付，请等待完成";
        if (saves.hasPendingAck()) return "交付确认失败，请先重试确认交付";
        return null;
    }

    private Consent unsaved() {
        if (handEdit != null && handEdit.dirty()) {
            return new Consent(handEdit, handEdit.sequence(), handEdit.state().formatConfirmed());
        }
        if (txtImport != null && txtImport.dirty()) return new Consent(txtImport, txtImport.editRevision(), false);
        return null;
    }

    @Override public boolean dirty() { return leaveBlockReason() != null || unsaved() != null; }

    @Override public Set<TabAction> enabled() { return Set.of(); }

    @Override
    public CompletionStage<Result<Unit>> execute(TabAction action) {
        return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "资料库不支持此命令"));
    }

    @Override
    public CompletionStage<Result<Leave>> requestLeave() {
        consent = null;
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        String reason = leaveBlockReason();
        if (reason != null) {
            workbench.notifyUser(reason, Optional.empty());
            return EditorResults.completed(EditorResults.ok(Leave.CANCEL));
        }
        consent = unsaved();
        // The workbench gathers all choices before it confirms any discard.
        return EditorResults.completed(EditorResults.ok(consent == null ? Leave.CLEAN : Leave.DISCARD));
    }

    @Override
    public CompletionStage<Result<Unit>> discardConfirmed() {
        Consent expected = consent;
        consent = null;
        if (closed || expected == null || !expected.equals(unsaved()) || leaveBlockReason() != null) {
            if (!closed) workbench.notifyUser("输入或任务状态已变化，请重新确认", Optional.empty());
            return EditorResults.completedFailure(Code.STATE_CONFLICT);
        }
        var cleanup = handEdit != null ? handEdit.discardConfirmed(expected.revision()) : txtImport.cancel();
        return cleanup.thenApply(result -> {
            if (closed) return EditorResults.<Unit>failed(Code.SESSION_INVALID);
            if (result.status() != Status.OK) {
                workbench.notifyUser("未能完成草稿或准备清理，请检查后重试", Optional.of(result.problem()));
            } else if (dirty()) {
                workbench.notifyUser("有新输入或未决任务，已保留当前页面", Optional.empty());
                return EditorResults.<Unit>failed(Code.STATE_CONFLICT);
            }
            return result;
        });
    }

    @Override
    public void close() {
        if (closed || dirty()) return;
        closed = true;
        changed = () -> { };
        if (previewRequest != null) previewRequest.close();
        previews.close();
        router.close();
        closeSubpage();
        controller.close();
    }
}

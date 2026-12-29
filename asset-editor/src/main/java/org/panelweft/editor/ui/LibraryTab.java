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
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.ImageContent;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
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
import org.panelweft.editor.model.LoadPhase;
import org.panelweft.editor.runtime.EditorEventRouter;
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
    private static final List<String> TYPES = List.of("全部", "原文", "角色", "场景", "道具", "脚本", "分镜", "素材", "画格");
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
    private Label projectLabel;
    private ComboBox<String> typeBox;
    private TextField searchField;
    private CheckBox includeDisabledBox;
    private ListView<Summary> list;
    private VBox detailBox;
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
        this.initial = target;
        this.services = services;
        this.workbench = workbench;
        this.ui = ui;
        this.controller = new AssetBrowserController(session, services.queries(), ui, () -> !closed,
                this::onControllerChanged);
        this.router = new EditorEventRouter(services.events(), ui);
        this.router.bind(session, TOPICS, this::onEvent);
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
    }

    private boolean hasSubpage() {
        return txtImport != null || imageImport != null || handEdit != null;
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
        if (detail == null || detail.kind() != Kind.FRAME) {
            workbench.notifyUser("请先在资料库选择画格资产，再追加手修稿", Optional.empty());
            return;
        }
        handEditPane = new HandEditPane(beginHandEdit(), workbench, detail.info().ref(), saved -> onSubChanged());
        showSubpage(handEditPane);
    }

    private void showSubpage(Node pane) {
        var back = Ui.toolbar(Ui.button("返回资料库", Icon.LEFT, this::returnToLibrary));
        root.getChildren().setAll(back, pane);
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
            return ui.deliver(() -> workbench.confirm("返回资料库", "放弃当前未保存的输入并返回资料库？"))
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
        if (pinned) controller.pin(current.shownRef());
        else controller.select(current.asset());
    }

    @Override
    public Node content() {
        if (root == null) build();
        return root;
    }

    private void build() {
        root = new VBox(10);
        projectLabel = Ui.label("当前项目：" + EditorText.shortId(session.project().value()), "subtitle");

        typeBox = new ComboBox<>();
        typeBox.getItems().setAll(TYPES);
        typeBox.setValue("全部");
        searchField = new TextField();
        searchField.setPromptText("按名称查找");
        HBox.setHgrow(searchField, Priority.ALWAYS);
        searchField.setOnAction(event -> search());
        var searchButton = Ui.button("查找", Icon.SEARCH, this::search);
        var clearButton = Ui.button("清空", Icon.CLOSE, this::clear);
        includeDisabledBox = new CheckBox("显示停用");
        includeDisabledBox.setOnAction(event -> search());
        var searchRow = Ui.toolbar(Icon.SEARCH.node(), searchField, searchButton, clearButton, includeDisabledBox);
        searchRow.getStyleClass().add("search-field");
        var filterRow = Ui.row(8, Ui.label("类型", "muted"), typeBox);
        var importRow = Ui.toolbar(
                Ui.button("导入原文…", Icon.BOOK, this::openNovelImport),
                Ui.button("导入图片…", Icon.IMAGE, this::openImageImport),
                Ui.button("追加手修稿…", Icon.EDIT, this::openHandEdit));
        var top = new VBox(8, projectLabel, filterRow, searchRow, importRow);

        list = new ListView<>();
        list.setPlaceholder(Ui.label("无匹配结果", "muted"));
        list.setCellFactory(ignored -> new SummaryRow());
        list.getSelectionModel().selectedItemProperty().addListener((property, previous, next) -> {
            if (next != null && !closed) controller.select(next.id());
        });
        VBox.setVgrow(list, Priority.ALWAYS);
        list.setPrefWidth(420);

        detailBox = new VBox(8);
        detailBox.setPrefWidth(360);
        var detailTitle = Ui.label("详情 / 预览", "section");
        versionsList = new ListView<>();
        versionsList.setPrefHeight(120);
        versionsList.setPlaceholder(Ui.label("暂无版本历史", "muted"));
        versionsList.setCellFactory(ignored -> new VersionRow());
        versionsButton = Ui.button("版本历史", Icon.HISTORY, () -> {
            var asset = controller.detail().asset();
            if (asset == null) return;
            if (asset.equals(controller.versionsAsset()) && controller.versionsQuery() != null
                    && controller.versionsNextOffset() != null) {
                controller.loadMoreVersions();
            } else {
                controller.loadVersions(asset, Purpose.MANAGE);
            }
        });
        moreVersionsButton = Ui.button("加载更多版本", Icon.DOWN, () -> controller.loadMoreVersions());
        versionsStatusLabel = Ui.label("", "muted");
        versionsStatusLabel.setWrapText(true);
        var versionsActions = Ui.toolbar(versionsButton, moreVersionsButton);
        var detailScroll = new javafx.scene.control.ScrollPane(
                new VBox(8, detailTitle, detailBox, versionsActions, versionsStatusLabel, versionsList));
        detailScroll.setFitToWidth(true);
        var center = new HBox(12, list, detailScroll);
        HBox.setHgrow(list, Priority.ALWAYS);

        footerLabel = Ui.label("", "muted");
        loadMoreButton = Ui.button("加载更多", Icon.DOWN, () -> controller.loadMore());
        retryButton = Ui.button("重试", Icon.REFRESH, this::search);
        var footer = Ui.toolbar(footerLabel, Ui.spacer(), loadMoreButton, retryButton);

        mainBox = new VBox(10, top, center, footer);
        root.getChildren().setAll(mainBox);
        built = true;
        refresh();
        search();
    }

    private static Kind kindOf(String label) {
        if (label == null) return null;
        return switch (label) {
            case "原文" -> Kind.NOVEL;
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
        if (typeBox != null) typeBox.setValue("全部");
        if (includeDisabledBox != null) includeDisabledBox.setSelected(false);
        search();
    }

    private void refresh() {
        if (!built || closed) return;
        AssetListState state = controller.search().state();
        list.getItems().setAll(state.items());
        boolean more = state.nextOffset() != null && state.phase() == LoadPhase.LOADED;
        loadMoreButton.setVisible(more);
        loadMoreButton.setManaged(more);
        boolean failed = state.phase() == LoadPhase.FAILED;
        retryButton.setVisible(failed || state.moreProblem() != null);
        retryButton.setManaged(retryButton.isVisible());
        String footer = switch (state.phase()) {
            case IDLE -> "";
            case LOADING -> "加载中…";
            case EMPTY -> "无匹配结果，请调整类型或名称";
            case FAILED -> "加载失败：" + EditorText.describe(state.problem())
                    + (state.items().isEmpty() ? "" : "（保留上次结果）");
            case LOADED -> state.loadingMore() ? "正在加载更多…"
                    : state.moreProblem() != null ? "加载更多失败：" + EditorText.describe(state.moreProblem()) : "";
        };
        footerLabel.setText(footer);
        styleState(footerLabel, failed ? "error" : "muted");
        AssetDetailState detail = controller.detail();
        detailBox.getChildren().clear();
        switch (detail.phase()) {
            case IDLE -> detailBox.getChildren().add(Ui.label("选择一个资产查看详情", "muted"));
            case LOADING -> detailBox.getChildren().add(Ui.label("正在读取详情…", "muted"));
            case FAILED -> detailBox.getChildren().add(Ui.label("详情读取失败：" + EditorText.describe(detail.problem()), "error"));
            case LOADED, EMPTY -> renderDetail(detail);
        }
        versionsList.getItems().setAll(detail.versions());
        versionsButton.setDisable(detail.asset() == null);
        boolean moreVersions = detail.asset() != null && detail.asset().equals(controller.versionsAsset())
                && controller.versionsNextOffset() != null;
        moreVersionsButton.setVisible(moreVersions);
        moreVersionsButton.setManaged(moreVersions);
        Problem versionsProblem = controller.versionsProblem();
        versionsStatusLabel.setText(versionsProblem != null
                ? "版本历史读取失败：" + EditorText.describe(versionsProblem)
                : moreVersions ? "还有更多版本，可继续加载" : "");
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
        var titleRow = Ui.row(6, Icon.kind(detail.kind()).node(), Ui.label(detail.name(), "project-name"));
        var badges = Ui.row(6, Ui.badge("v" + info.versionNumber()
                + (info.ref().equals(info.current()) ? " 当前" : " 历史"), info.ref().equals(info.current()) ? "accent" : "warning"));
        if (info.content() != Access.AVAILABLE) badges.getChildren().add(Ui.badge("内容 " + info.content(), "danger"));
        if (!info.ability().readable()) badges.getChildren().add(Ui.badge("不可读", "danger"));
        detailBox.getChildren().addAll(titleRow, badges,
                Ui.label("资产标识：" + info.ref().asset().value(), "muted"),
                Ui.label("类型：" + EditorText.kind(detail.kind()) + " · 当前 v" + info.currentVersionNumber(), "muted"));
        if (info.sourceNote() != null) detailBox.getChildren().add(Ui.label("来源备注：" + info.sourceNote(), "muted"));
        if (info.changeNote() != null) detailBox.getChildren().add(Ui.label("变更说明：" + info.changeNote(), "muted"));
        if (info.ability().readable() && isEditableKind(detail.kind())) {
            boolean historical = state.shownRef() != null && !info.ref().equals(info.current());
            if (historical) {
                detailBox.getChildren().add(Ui.toolbar(Ui.button("查看此版本", Icon.EYE,
                        () -> openEditor(state.asset(), state.shownRef()))));
            } else {
                detailBox.getChildren().add(Ui.toolbar(Ui.button("打开编辑", Icon.EDIT,
                        () -> openEditor(state.asset(), detail.kind() == Kind.NOVEL ? info.ref() : null))));
            }
        }
        String body = switch (detail.content()) {
            case TextContent text -> text.text();
            case ImageContent image -> "图片资源：" + image.resource().value();
            default -> detail.content().getClass().getSimpleName();
        };
        if (body != null && !body.isBlank()) {
            var content = Ui.label(body, "content");
            content.setWrapText(true);
            detailBox.getChildren().add(content);
        }
        if (!detail.effective().isEmpty()) {
            detailBox.getChildren().add(Ui.label("引用（" + detail.effective().size() + "）", "section"));
            for (Link link : detail.effective()) {
                detailBox.getChildren().add(Ui.label("· " + link.use() + " → "
                        + EditorText.shortId(link.input().asset().value()) + " @ "
                        + EditorText.shortId(link.input().version().value()), "muted"));
            }
        }
        if (!detail.original().equals(detail.effective())) {
            detailBox.getChildren().add(Ui.label("存在引用更正，按核实后的关系显示", "hint"));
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
        if (closed || asset == null) return;
        var target = new Location(View.EDIT, session, asset, exact, null, null,
                null, null, null, null, null, null);
        workbench.open(target).whenComplete((result, error) -> ui.run(() -> {
            if (closed) return;
            if (error != null || result == null || result.status() != Status.OK) {
                workbench.notifyUser("无法打开编辑页，已保留当前选择",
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
            if (empty || item == null) return;
            var icon = Icon.kind(item.kind()).node();
            var name = Ui.label(item.name(), "project-name");
            var meta = Ui.label(EditorText.kind(item.kind()) + " · v" + item.currentVersionNumber()
                    + "/" + item.versionCount() + " · " + item.content() + " · " + item.ability(), "muted");
            var text = new VBox(2, name, meta);
            HBox.setHgrow(text, Priority.ALWAYS);
            var badges = new VBox(2);
            if (!item.active()) badges.getChildren().add(Ui.badge("停用", "warning"));
            if (!item.problems().isEmpty()) badges.getChildren().add(Ui.badge("问题 " + item.problems().size(), "warning"));
            var id = Ui.label(EditorText.shortId(item.id().value()), "muted");
            var row = new HBox(8, icon, text, badges, id);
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
            var row = Ui.row(6, Ui.badge("v" + item.versionNumber() + (current ? " 当前" : " 历史"),
                    current ? "accent" : "warning"));
            row.getChildren().add(Ui.label(item.origin() + " · " + item.content()
                    + (item.inUse() ? " · 在用" : "") + (item.ability().selectable() ? " · 可选" : " · 不可选"), "muted"));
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
        router.close();
        closeSubpage();
        controller.close();
    }
}

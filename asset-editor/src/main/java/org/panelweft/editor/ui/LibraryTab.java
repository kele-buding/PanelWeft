package org.panelweft.editor.ui;

import java.util.List;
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
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.ImageContent;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Purpose;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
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
    private final AssetBrowserController controller;
    private final EditorEventRouter router;
    private VBox root;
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
    private boolean closed;
    private boolean built;

    public LibraryTab(EditorServices services, Workbench workbench, UiScheduler ui, Location target) {
        this.session = target.session();
        this.initial = target;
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

    private void onEvent(org.panelweft.api.Event event) {
        if (closed) return;
        var state = controller.search().state();
        if (state.filter() != null) controller.reload(state.filter());
        if (controller.detail().asset() != null) controller.select(controller.detail().asset());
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
        var top = new VBox(8, projectLabel, filterRow, searchRow);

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
            if (asset != null) controller.loadVersions(asset, Purpose.MANAGE);
        });
        var detailScroll = new javafx.scene.control.ScrollPane(new VBox(8, detailTitle, detailBox, versionsButton, versionsList));
        detailScroll.setFitToWidth(true);
        var center = new HBox(12, list, detailScroll);
        HBox.setHgrow(list, Priority.ALWAYS);

        footerLabel = Ui.label("", "muted");
        loadMoreButton = Ui.button("加载更多", Icon.DOWN, () -> controller.loadMore());
        retryButton = Ui.button("重试", Icon.REFRESH, this::search);
        var footer = Ui.toolbar(footerLabel, Ui.spacer(), loadMoreButton, retryButton);

        root.getChildren().addAll(top, center, footer);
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
    @Override public boolean dirty() { return false; }
    @Override public Set<TabAction> enabled() { return Set.of(); }

    @Override
    public CompletionStage<Result<Unit>> execute(TabAction action) {
        return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "资料库不支持此命令"));
    }

    @Override
    public CompletionStage<Result<Leave>> requestLeave() {
        return EditorResults.completed(EditorResults.ok(Leave.CLEAN));
    }

    @Override
    public CompletionStage<Result<Unit>> discardConfirmed() {
        return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "资料库没有可放弃的编辑"));
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        router.close();
        controller.close();
    }
}

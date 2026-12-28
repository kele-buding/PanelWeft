package org.panelweft.app;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import org.panelweft.api.Status;
import org.panelweft.app.ProjectRuntime.Recent;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Theme;
import org.panelweft.ui.Ui;

/** Local project launcher. A recent row is always addressed by project ID and directory together. */
final class WelcomeView implements AutoCloseable {
    private static final DateTimeFormatter OPENED =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private final Desktop desktop;
    private final ProjectRuntime runtime;
    private final HBox root = new HBox();
    private final ListView<Recent> recent = new ListView<>();
    private final TextField search = new TextField();
    private final Label count = Ui.label("", "muted");
    private final Label notice = Ui.label("", "welcome-notice");
    private final Button theme = new Button();
    private final ChangeListener<Theme> themeChanged = (p, old, next) -> reflect(next);
    private final Set<String> repeated = new HashSet<>();
    private List<Recent> projects = List.of();
    private long revision;
    private boolean closed;
    private boolean loading;
    private boolean failed;

    WelcomeView(Desktop desktop, ProjectRuntime runtime) {
        this.desktop = desktop;
        this.runtime = runtime;
        root.getStylesheets().add(WelcomeView.class.getResource("projects.css").toExternalForm());
        root.getStyleClass().add("welcome");
        var side = actions();
        var list = library();
        HBox.setHgrow(list, Priority.ALWAYS);
        root.getChildren().setAll(side, list);
        root.widthProperty().addListener((p, before, next) -> {
            if (next.doubleValue() < 820) {
                if (!root.getStyleClass().contains("narrow")) root.getStyleClass().add("narrow");
            } else root.getStyleClass().remove("narrow");
        });
        desktop.themeProperty().addListener(themeChanged);
        reflect(desktop.themeProperty().get());
    }

    Parent root() { return root; }

    private static String version() {
        var version = WelcomeView.class.getPackage().getImplementationVersion();
        if (version != null) return version;
        // Test launchers can define the package before the application jar is loaded.
        try (var input = WelcomeView.class.getResourceAsStream("/META-INF/maven/org.panelweft/app/pom.properties")) {
            if (input == null) return "";
            var props = new java.util.Properties();
            props.load(input);
            return props.getProperty("version", "");
        } catch (java.io.IOException unavailable) {
            return "";
        }
    }

    private ScrollPane actions() {
        var product = Ui.label("PanelWeft", "brand");
        product.setGraphic(Icon.PROJECT.node(34));
        var brand = new VBox(3, product, Ui.label("小说漫画创作工作台", "subtitle"));
        brand.getStyleClass().add("welcome-brand");
        var create = Ui.button("新建项目", Icon.PLUS, desktop::create);
        create.setId("new-project");
        create.getStyleClass().add("primary");
        var open = Ui.button("打开项目…", Icon.FOLDER, desktop::open);
        open.setId("open-project");
        var sample = Ui.button("打开示例项目", Icon.BOOK, desktop::sample);
        sample.setId("sample-project");
        sample.getStyleClass().add("flat");
        var hint = Ui.label("在所选目录新建《潮汐邮局》副本", "sample-hint");
        hint.setWrapText(true);
        for (var button : List.of(create, open, sample)) {
            button.getStyleClass().add("launcher-action");
            button.setMaxWidth(Double.MAX_VALUE);
        }

        var settings = Ui.button("应用设置", Icon.SETTINGS, desktop::settings);
        settings.setId("welcome-settings");
        theme.setId("welcome-theme");
        theme.setOnAction(e -> desktop.themeProperty().set(
                desktop.themeProperty().get() == Theme.LIGHT ? Theme.DARK : Theme.LIGHT));
        var quit = Ui.button("退出", Icon.CLOSE, desktop::quit);
        for (var button : List.of(settings, theme, quit)) button.getStyleClass().add("flat");
        String version = version();
        var flex = new Region();
        VBox.setVgrow(flex, Priority.ALWAYS);
        var side = new VBox(10, brand, create, open, new Separator(), new VBox(0, sample, hint), flex,
                Ui.row(2, settings, Ui.spacer(), theme), new Separator(),
                Ui.row(2, Ui.label(version == null ? "" : version, "muted"), Ui.spacer(), quit));
        side.getStyleClass().add("launcher");
        side.setMinHeight(Region.USE_PREF_SIZE);
        var scroll = new ScrollPane(side);
        scroll.getStyleClass().add("launcher-scroll");
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.prefWidthProperty().bind(Bindings.max(240, Bindings.min(308, root.widthProperty().multiply(.32))));
        scroll.setMinWidth(Region.USE_PREF_SIZE);
        return scroll;
    }

    private void reflect(Theme value) {
        boolean light = value == Theme.LIGHT;
        theme.setGraphic((light ? Icon.MOON : Icon.SUN).node());
        theme.setText(light ? "深色模式" : "浅色模式");
    }

    private VBox library() {
        var pending = Ui.button("核对操作", Icon.HISTORY, desktop::checkPending);
        pending.getStyleClass().add("flat");
        var refresh = Ui.icon(Icon.REFRESH, "刷新最近项目", this::refresh);
        var title = Ui.row(8, Ui.label("最近项目", "headline"), count, Ui.spacer(), pending, refresh);

        search.setId("recent-search");
        search.setPromptText("按项目名称搜索");
        search.setAccessibleText("按项目名称搜索");
        search.setMinWidth(0);
        HBox.setHgrow(search, Priority.ALWAYS);
        search.textProperty().addListener((p, old, next) -> filter());
        search.setOnAction(e -> open(recent.getSelectionModel().getSelectedItem()));
        var clear = Ui.icon(Icon.CLOSE, "清除搜索", () -> {
            search.clear();
            search.requestFocus();
        });
        clear.visibleProperty().bind(search.textProperty().isNotEmpty());
        var field = Ui.row(4, Icon.SEARCH.node(), search, clear);
        field.getStyleClass().add("welcome-search");
        field.setOnMouseClicked(e -> search.requestFocus());

        recent.getStyleClass().add("recent-projects");
        recent.setAccessibleText("最近项目");
        recent.setCellFactory(list -> new ProjectRow());
        recent.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) {
                open(recent.getSelectionModel().getSelectedItem());
                event.consume();
            }
        });
        recent.setMinHeight(78);
        VBox.setVgrow(recent, Priority.ALWAYS);
        notice.setWrapText(true);
        notice.setVisible(false);
        notice.managedProperty().bind(notice.visibleProperty());
        notice.setMinHeight(Region.USE_PREF_SIZE);
        var list = new VBox(14, title, field, recent, notice);
        list.setMinWidth(0);
        list.getStyleClass().add("welcome-projects");
        return list;
    }

    void busy(boolean value) { root.setDisable(value); }

    void message(String text) {
        notice.setText(text);
        notice.setVisible(text != null && !text.isBlank());
    }

    void refresh() {
        if (closed) return;
        var window = root.getScene() == null ? null : root.getScene().getWindow();
        if (window != null && !window.isShowing()) search.clear();
        long ticket = ++revision;
        loading = true;
        failed = false;
        if (projects.isEmpty()) filter();
        runtime.recentEntries().whenCompleteAsync((result, error) -> {
            if (closed || revision != ticket) return;
            loading = false;
            failed = error != null || result.status() != Status.OK;
            if (failed) {
                message("未能读取最近项目，请刷新重试。");
            } else {
                projects = result.value();
                var names = new HashSet<String>();
                repeated.clear();
                for (var row : projects) if (!names.add(row.name())) repeated.add(row.name());
            }
            filter();
            recent.refresh();
        }, Platform::runLater);
    }

    private void filter() {
        String key = search.getText().strip().toLowerCase(Locale.ROOT);
        var found = projects.stream().filter(row -> row.name().toLowerCase(Locale.ROOT).contains(key)).toList();
        var selected = recent.getSelectionModel().getSelectedItem();
        recent.getItems().setAll(found);
        count.setText(projects.isEmpty() ? "" : String.valueOf(found.size()));
        if (!found.isEmpty()) {
            var retained = found.stream().filter(row -> selected != null && row.id().equals(selected.id())
                    && row.directory().equals(selected.directory())).findFirst().orElse(null);
            if (retained != null) recent.getSelectionModel().select(retained);
            else if (!key.isEmpty()) recent.getSelectionModel().selectFirst();
            return;
        }
        String title = loading ? "正在读取最近项目…" : failed ? "最近项目读取失败"
                : key.isEmpty() ? "还没有最近项目" : "找不到匹配的项目";
        var empty = new VBox(6, (key.isEmpty() ? Icon.FOLDER : Icon.SEARCH).node(30), Ui.label(title, "section"));
        if (!loading && !failed) empty.getChildren().add(Ui.label(key.isEmpty()
                ? "新建项目，或打开示例《潮汐邮局》" : "试试其他名称，或清除搜索条件", "muted"));
        empty.setAlignment(Pos.CENTER);
        recent.setPlaceholder(empty);
    }

    private void open(Recent row) {
        if (row != null && !closed && !root.isDisabled()) desktop.open(row.id(), row.directory());
    }

    private void locate(Recent row) {
        var picker = new DirectoryChooser();
        picker.setTitle("重新定位「" + row.name() + "」的项目目录");
        var target = picker.showDialog(root.getScene().getWindow());
        // Open checks the original ID before updating the local catalog.
        if (target != null) desktop.open(row.id(), target.toPath());
    }

    private void forget(Recent row) {
        busy(true);
        runtime.forget(row.id(), row.directory()).whenCompleteAsync((result, error) -> {
            if (closed) return;
            busy(false);
            message(error == null && result.status() == Status.OK
                    ? "已从最近项目移除，本机项目文件仍保留。" : "移除失败，请刷新列表后重试。");
            refresh();
        }, Platform::runLater);
    }

    private static MenuItem option(String label, Icon icon, Runnable action) {
        var item = new MenuItem(label, icon.node());
        item.setOnAction(e -> action.run());
        return item;
    }

    private final class ProjectRow extends ListCell<Recent> {
        private final Label name = Ui.label("", "project-name");
        private final Label id = Ui.label("", "badge");
        private final Label detail = Ui.label("", "muted");
        private final Label path = Ui.label("", "muted");
        private final Button action = new Button();
        private final HBox content;

        ProjectRow() {
            name.setMinWidth(0);
            id.managedProperty().bind(id.visibleProperty());
            id.setMinWidth(Region.USE_PREF_SIZE);
            path.setMinWidth(0);
            path.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
            detail.setMinWidth(0);
            detail.setWrapText(true);
            detail.setTextAlignment(javafx.scene.text.TextAlignment.RIGHT);
            var text = new VBox(3, Ui.row(6, name, id), path);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            action.getStyleClass().add("flat");
            action.setMinWidth(Region.USE_PREF_SIZE);
            action.setFocusTraversable(false);
            action.setOnMouseClicked(MouseEvent::consume);
            action.setOnAction(e -> {
                if (getItem().problem() == null) open(getItem());
                else locate(getItem());
            });
            var more = Ui.describe(new Button("", Icon.MORE.node()), "更多项目操作");
            more.getStyleClass().add("icon-button");
            more.setFocusTraversable(false);
            more.setOnMouseClicked(MouseEvent::consume);
            more.setOnAction(e -> {
                recent.getSelectionModel().select(getItem());
                getContextMenu().show(more, Side.BOTTOM, 0, 0);
            });
            var actions = Ui.row(0, action, more);
            actions.setAlignment(Pos.CENTER_RIGHT);
            var metadata = new VBox(0, detail, actions);
            metadata.setAlignment(Pos.CENTER_RIGHT);
            metadata.setMinWidth(126);
            metadata.setMaxWidth(146);
            content = Ui.row(12, Icon.FOLDER.node(22), text, metadata);
            content.setMinWidth(0);
            // Keep long paths from forcing a horizontal scrollbar in VirtualFlow.
            content.prefWidthProperty().bind(recent.widthProperty().subtract(46));
            content.maxWidthProperty().bind(content.prefWidthProperty());
            setOnContextMenuRequested(e -> {
                if (!isEmpty()) recent.getSelectionModel().select(getItem());
            });
            setOnMouseClicked(e -> {
                if (!isEmpty() && e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2) open(getItem());
            });
        }

        @Override protected void updateItem(Recent item, boolean empty) {
            super.updateItem(item, empty);
            if (getContextMenu() != null) getContextMenu().hide();
            if (item == null || empty) {
                setGraphic(null);
                setContextMenu(null);
                setAccessibleText(null);
                return;
            }
            String identity = item.id().value().toString();
            name.setText(item.name());
            name.setTooltip(new Tooltip(item.name() + "  /  " + identity));
            id.setText(identity.substring(0, 8));
            id.setVisible(repeated.contains(item.name()));
            path.setText(item.directory().toString());
            path.setTooltip(new Tooltip(path.getText()));
            boolean unavailable = item.problem() != null;
            detail.getStyleClass().remove("warning");
            if (unavailable) detail.getStyleClass().add("warning");
            detail.setText(unavailable ? item.problem() : item.opened() == null ? "" : OPENED.format(item.opened()));
            detail.setTooltip(detail.getText().isEmpty() ? null : new Tooltip(
                    (unavailable ? "" : "上次打开  ") + detail.getText()));
            action.setText(unavailable ? "重新定位…" : "打开");
            setContextMenu(new ContextMenu(option("打开项目", Icon.FOLDER, () -> open(item)),
                    option("在文件管理器中显示", Icon.LOCATE, () -> desktop.reveal(item.directory())),
                    option("复制项目路径", Icon.FILE, () -> desktop.copyPath(item.directory())),
                    option("重新定位并打开…", Icon.REFRESH, () -> locate(item)),
                    new SeparatorMenuItem(), option("从最近项目移除", Icon.CLOSE, () -> forget(item))));
            setAccessibleText(item.name() + "  " + path.getText() + "  " + detail.getText());
            setGraphic(content);
        }
    }

    @Override public void close() {
        closed = true;
        revision++;
        desktop.themeProperty().removeListener(themeChanged);
    }
}

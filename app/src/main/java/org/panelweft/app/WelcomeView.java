package org.panelweft.app;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import javafx.animation.PauseTransition;
import javafx.util.Duration;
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
import org.panelweft.api.ProjectId;
import org.panelweft.api.Status;
import org.panelweft.app.ProjectRuntime.Recent;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Theme;
import org.panelweft.ui.Ui;

/** Local project launcher. A recent row is always addressed by project ID and directory together. */
final class WelcomeView implements AutoCloseable {
    private static final String UNREADABLE = "未能读取最近项目，请刷新重试。";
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
    private final LauncherRecovery recovery;
    private final Button retry = new Button("重试", Icon.REFRESH.node());
    private final PauseTransition dismiss = new PauseTransition(Duration.seconds(3));
    private final Map<ProjectId, String> failures = new HashMap<>();
    private Map<ProjectId, String> hints = Map.of();
    private ProjectId working;
    private String progress;
    private List<Recent> projects = List.of();
    private long revision;
    private boolean closed;
    private boolean loading;
    private boolean failed;

    WelcomeView(Desktop desktop, ProjectRuntime runtime) {
        this.desktop = desktop;
        this.runtime = runtime;
        recovery = new LauncherRecovery(runtime, this::refresh,
                pending -> desktop.open(pending.key().project(), pending.directory()));
        dismiss.setOnFinished(event -> message(""));
        root.getStylesheets().add(WelcomeView.class.getResource("projects.css").toExternalForm());
        root.getStyleClass().add("welcome");
        var side = actions();
        var list = library();
        HBox.setHgrow(list, Priority.ALWAYS);
        root.getChildren().setAll(side, list);
        root.widthProperty().addListener((p, before, next) -> {
            if (next.doubleValue() < 910) {
                if (!root.getStyleClass().contains("narrow")) root.getStyleClass().add("narrow");
            } else root.getStyleClass().remove("narrow");
        });
        desktop.themeProperty().addListener(themeChanged);
        reflect(desktop.themeProperty().get());
    }

    Parent root() { return root; }

    private static String version() {
        var version = WelcomeView.class.getPackage().getImplementationVersion();
        if (version != null) return version.replace("-SNAPSHOT", " 预览版");
        // Test launchers can define the package before the application jar is loaded.
        try (var input = WelcomeView.class.getResourceAsStream("/META-INF/maven/org.panelweft/app/pom.properties")) {
            if (input == null) return "";
            var props = new java.util.Properties();
            props.load(input);
            return props.getProperty("version", "").replace("-SNAPSHOT", " 预览版");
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
        var sample = Ui.button("体验示例项目", Icon.BOOK, desktop::sample);
        sample.setId("sample-project");
        var hint = Ui.label("", "sample-hint");
        hint.setMaxWidth(Double.MAX_VALUE);
        hint.setWrapText(true);
        hint.setMinHeight(Region.USE_PREF_SIZE);
        hint.textProperty().bind(Bindings.when(root.widthProperty().lessThan(850))
                .then("通过《潮汐邮局》了解\n资产依赖与版本管理").otherwise("通过《潮汐邮局》了解资产依赖与版本管理"));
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
        var side = new VBox(10, brand, create, open, new VBox(5, sample, hint), flex,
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
        var refresh = Ui.icon(Icon.REFRESH, "刷新最近项目", () -> {
            failures.clear();
            message("");
            refresh();
        });
        refresh.setId("recent-refresh");
        var title = Ui.row(8, Ui.label("最近项目", "headline"), count, Ui.spacer(), refresh);

        search.setId("recent-search");
        search.setPromptText("按项目名称搜索");
        search.setAccessibleText("按项目名称搜索");
        search.setMinWidth(0);
        HBox.setHgrow(search, Priority.ALWAYS);
        search.textProperty().addListener((p, old, next) -> {
            clearFlash();
            filter();
        });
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
            if (event.getTarget() == recent && event.getCode() == KeyCode.ENTER) {
                open(recent.getSelectionModel().getSelectedItem());
                event.consume();
            }
        });
        recent.setOnContextMenuRequested(event -> {
            if (!event.isKeyboardTrigger() || event.isConsumed()) return;
            var item = recent.getSelectionModel().getSelectedItem();
            if (item == null) return;
            var target = recent.lookupAll(".list-cell").stream()
                    .filter(n -> n instanceof ListCell<?> cell && item.equals(cell.getItem())).findFirst();
            menu(item).show(target.orElse(recent), Side.BOTTOM, 0, 0);
            event.consume();
        });
        recent.setMinHeight(78);
        recent.setPrefHeight(104);
        VBox.setVgrow(recent, Priority.ALWAYS);
        notice.setWrapText(true);
        notice.setVisible(false);
        notice.managedProperty().bind(notice.visibleProperty());
        notice.setMinHeight(Region.USE_PREF_SIZE);
        notice.setId("welcome-notice");
        notice.setMinWidth(0);
        HBox.setHgrow(notice, Priority.ALWAYS);
        retry.setId("welcome-retry");
        retry.setVisible(false);
        retry.managedProperty().bind(retry.visibleProperty());
        retry.setMinWidth(Region.USE_PREF_SIZE);
        var feedback = Ui.row(8, notice, retry);
        feedback.visibleProperty().bind(notice.visibleProperty());
        feedback.managedProperty().bind(feedback.visibleProperty());
        var list = new VBox(12, title, field, recovery, feedback, recent);
        list.setMinWidth(0);
        list.getStyleClass().add("welcome-projects");
        return list;
    }

    private void clearFlash() {
        if (dismiss.getStatus() == javafx.animation.Animation.Status.RUNNING) message("");
    }

    void message(String text) {
        dismiss.stop();
        retry.setVisible(false);
        retry.setOnAction(null);
        notice.setGraphic(null);
        notice.setText(text);
        notice.setVisible(text != null && !text.isBlank());
    }

    void flash(String text) {
        message(text);
        notice.setGraphic(Icon.CHECK.node());
        dismiss.playFromStart();
    }

    private void problem(String text, Runnable action) {
        message(text);
        notice.setGraphic(Icon.WARNING.node());
        retry.setText("重试");
        retry.setOnAction(e -> action.run());
        retry.setVisible(true);
    }

    private ProjectId match(ProjectId expected, Path directory) {
        return projects.stream().filter(row -> expected == null ? row.directory().equals(directory)
                : row.id().equals(expected)).map(Recent::id).findFirst().orElse(null);
    }

    void begin(ProjectId expected, Path directory, String text) {
        working = match(expected, directory);
        progress = text;
        failures.remove(working);
        message(working == null ? text : "");
        recent.refresh();
        root.setDisable(true);
    }

    void end() {
        root.setDisable(false);
        working = null;
        progress = null;
        message("");
        recent.refresh();
    }

    void failed(ProjectId expected, Path directory, String reason, boolean wrongProject) {
        var id = expected == null ? null : match(expected, directory);
        if (id == null) {
            if (wrongProject) {
                problem(reason, () -> locate(expected, "请选择原项目文件夹"));
                retry.setText("重新选择…");
            } else problem(reason, () -> desktop.open(expected, directory));
        } else {
            failures.put(id, reason);
            if (recent.getItems().stream().noneMatch(item -> item.id().equals(id))) search.clear();
            recent.refresh();
            for (var item : recent.getItems()) {
                if (item.id().equals(id)) {
                    recent.getSelectionModel().select(item);
                    recent.scrollTo(item);
                    break;
                }
            }
        }
    }

    void hidden() {
        revision++;
        recovery.clear();
        failures.clear();
        message("");
    }

    void refresh() {
        if (closed) return;
        var window = root.getScene() == null ? null : root.getScene().getWindow();
        if (window != null && !window.isShowing()) search.clear();
        clearFlash();
        recovery.refresh();
        long ticket = ++revision;
        loading = true;
        failed = false;
        if (projects.isEmpty()) filter();
        runtime.recentEntries().whenCompleteAsync((result, error) -> {
            if (closed || revision != ticket) return;
            loading = false;
            failed = error != null || result.status() != Status.OK;
            if (failed) {
                problem(UNREADABLE, this::refresh);
            } else {
                if (UNREADABLE.equals(notice.getText())) message("");
                projects = result.value();
                hints = RecentNames.hints(projects);
                recovery.names(projects);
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
                ? "新建项目，或体验示例项目" : "试试其他名称，或清除搜索条件", "muted"));
        empty.setAlignment(Pos.CENTER);
        recent.setPlaceholder(empty);
    }

    private void open(Recent row) {
        if (row == null || closed || root.isDisabled()) return;
        clearFlash();
        if (row.relocate()) {
            locate(row.id(), "请选择「" + row.name() + "」现在所在的项目文件夹");
        } else desktop.open(row.id(), row.directory());
    }

    private void locate(ProjectId expected, String title) {
        var picker = new DirectoryChooser();
        picker.setTitle(title);
        var target = picker.showDialog(root.getScene().getWindow());
        // Never substitute a newly discovered identity for the original project.
        if (target != null) desktop.open(expected, target.toPath());
    }

    private void forget(Recent row) {
        if (closed || root.isDisabled()) return;
        begin(row.id(), row.directory(), "正在移除…");
        runtime.forget(row.id(), row.directory()).whenCompleteAsync((result, error) -> {
            if (closed) return;
            end();
            refresh();
            if (error == null && result.status() == Status.OK) {
                flash("已从最近项目移除，本地文件仍然保留。");
            } else problem("移除失败，请检查记录后重试。", this::refresh);
        }, Platform::runLater);
    }

    private static MenuItem option(String label, Icon icon, Runnable action) {
        var item = new MenuItem(label, icon.node());
        item.setOnAction(e -> action.run());
        return item;
    }

    private ContextMenu menu(Recent row) {
        var menu = new ContextMenu();
        menu.getStyleClass().add("recent-menu");
        var items = menu.getItems();
        if (row.relocate()) {
            items.add(option("重新定位…", Icon.FOLDER, () -> open(row)));
        } else {
            items.add(option(desktop.hasWindow(row) ? "切换至窗口" : "打开项目", Icon.FOLDER, () -> open(row)));
        }
        items.add(new SeparatorMenuItem());
        if (!row.relocate()) {
            items.add(option(RecentNames.revealLabel(System.getProperty("os.name", "")), Icon.LOCATE,
                    () -> desktop.reveal(row.directory())));
        }
        items.addAll(option("复制项目路径", Icon.STACK, () -> desktop.copyPath(row.directory())),
                new SeparatorMenuItem(), option("从最近项目移除", Icon.MINUS, () -> forget(row)));
        menu.setOnShowing(e -> {
            clearFlash();
            recent.getSelectionModel().select(row);
        });
        return menu;
    }

    private final class ProjectRow extends ListCell<Recent> {
        private final Label name = Ui.label("", "project-name");
        private final Label hint = Ui.label("", "recent-hint");
        private final Label detail = Ui.label("", "muted");
        private final Label path = Ui.label("", "muted");
        private final Label problem = Ui.label("", "warning");
        private final Button action = new Button();
        private final Button remove = new Button("移除记录");
        private final HBox content;

        ProjectRow() {
            name.setMinWidth(0);
            hint.setMinWidth(0);
            hint.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
            hint.managedProperty().bind(hint.visibleProperty());
            path.getStyleClass().add("recent-path");
            path.setMinWidth(0);
            path.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
            problem.getStyleClass().add("recent-problem");
            problem.setGraphic(Icon.WARNING.node(14));
            problem.setWrapText(true);
            problem.setMinHeight(Region.USE_PREF_SIZE);
            problem.setMinWidth(0);
            problem.managedProperty().bind(problem.visibleProperty());
            var title = Ui.row(6, name, hint);
            title.setMinWidth(0);
            hint.maxWidthProperty().bind(title.widthProperty().multiply(.55));
            var text = new VBox(4, title, path, problem);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            action.getStyleClass().add("recent-action");
            action.setOnAction(e -> open(getItem()));
            remove.getStyleClass().add("recent-remove");
            remove.setOnAction(e -> forget(getItem()));
            remove.managedProperty().bind(remove.visibleProperty());
            var more = Ui.describe(new Button("", Icon.MORE.node()), "更多项目操作");
            more.getStyleClass().addAll("icon-button", "recent-more");
            for (var button : List.of(action, remove, more)) {
                button.getStyleClass().add("flat");
                button.setMinWidth(Region.USE_PREF_SIZE);
                button.setOnMouseClicked(MouseEvent::consume);
            }
            more.setOnAction(e -> {
                if (!isEmpty()) getContextMenu().show(more, Side.BOTTOM, 0, 0);
            });
            setOnContextMenuRequested(e -> {
                if (isEmpty()) return;
                e.consume();
                if (e.isKeyboardTrigger()) getContextMenu().show(this, Side.BOTTOM, 0, 0);
                else getContextMenu().show(this, e.getScreenX(), e.getScreenY());
            });
            detail.managedProperty().bind(detail.visibleProperty());
            var actions = Ui.row(0, action, more);
            actions.setAlignment(Pos.CENTER_RIGHT);
            var metadata = new VBox(2, detail, actions, remove);
            metadata.setAlignment(Pos.CENTER_RIGHT);
            metadata.setMinWidth(Region.USE_PREF_SIZE);
            content = Ui.row(10, Icon.FOLDER.node(22), text, metadata);
            content.setMinWidth(0);
            content.prefWidthProperty().bind(recent.widthProperty().subtract(46));
            content.maxWidthProperty().bind(content.prefWidthProperty());
            setOnMouseClicked(e -> {
                if (!isEmpty() && e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2) open(getItem());
            });
        }

        @Override protected void updateItem(Recent item, boolean empty) {
            var previous = getItem();
            super.updateItem(item, empty);
            boolean keepMenu = getContextMenu() != null && getContextMenu().isShowing()
                    && !empty && item != null && item.equals(previous);
            if (!keepMenu && getContextMenu() != null) getContextMenu().hide();
            if (item == null || empty) {
                setGraphic(null);
                setContextMenu(null);
                setAccessibleText(null);
                return;
            }
            name.setText(item.name());
            name.setTooltip(new Tooltip(item.name()));
            hint.setText(hints.getOrDefault(item.id(), ""));
            hint.setTooltip(new Tooltip(hint.getText()));
            hint.setVisible(!hint.getText().isBlank());
            path.setText(item.directory().toString());
            path.setTooltip(new Tooltip(path.getText()));

            boolean current = desktop.hasWindow(item);
            boolean running = item.id().equals(working);
            String reason = running ? null : failures.getOrDefault(item.id(), item.problem());
            problem.setText(reason);
            problem.setVisible(reason != null);
            detail.setText(current ? "已打开" : item.opened() == null ? "" : OPENED.format(item.opened()));
            detail.setVisible(reason == null && !running && !detail.getText().isEmpty());
            detail.setTooltip(current || item.opened() == null ? null : new Tooltip("上次打开  " + detail.getText()));
            action.setText(running ? progress : item.relocate() ? "重新定位…" :
                    current ? "切换至窗口" : reason != null ? "重试" : "打开");
            remove.setVisible(item.relocate() && !running);
            if (!keepMenu) setContextMenu(menu(item));
            setAccessibleText(String.join("  ", item.name(), hint.getText(), path.getText(),
                    reason == null ? detail.getText() : reason, action.getText()));
            setGraphic(content);
        }
    }

    @Override public void close() {
        closed = true;
        hidden();
        desktop.themeProperty().removeListener(themeChanged);
    }
}

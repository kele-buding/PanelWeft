package org.panelweft.app;

import java.util.LinkedHashMap;
import java.util.Map;
import javafx.beans.property.BooleanProperty;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Motion;
import org.panelweft.ui.Ui;

/** The selected workspace and the visible explorer are independent states. */
final class ActivityBar extends VBox implements AutoCloseable {
    private final BooleanProperty compact;
    private final ChangeListener<Boolean> modeChanged = (p, old, next) -> applyMode();
    private final VBox main = new VBox();
    private final Map<String, Button> entries = new LinkedHashMap<>();
    private final ContextMenu menu = new ContextMenu();

    ActivityBar(BooleanProperty compact, Runnable jobs, Runnable settings, Runnable toggleTheme) {
        this.compact = compact;
        getStyleClass().add("navigation");
        var scroll = new ScrollPane(main);
        scroll.setFitToWidth(true);
        scroll.setFocusTraversable(false);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinHeight(0);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        var background = item("jobs", "后台任务", Icon.CLOCK);
        background.setOnAction(e -> jobs.run());
        var preferences = item("settings", "设置", Icon.SETTINGS);
        preferences.setOnAction(e -> settings.run());
        var theme = item("theme", "切换主题", Icon.MOON);
        theme.setOnAction(e -> toggleTheme.run());
        getChildren().setAll(scroll, new Separator(), background, preferences, theme);
        var mode = new MenuItem();
        mode.setOnAction(e -> toggleMode());
        menu.getItems().add(mode);
        setOnContextMenuRequested(e -> {
            mode.setText(compact.get() ? "标准导航栏（图标和文字）" : "紧凑导航栏（仅图标）");
            if (e.isKeyboardTrigger()) menu.show(this, Side.RIGHT, 0, 0);
            else menu.show(this, e.getScreenX(), e.getScreenY());
            e.consume();
        });
        heightProperty().addListener((p, old, next) -> {
            mark(this, "short", next.doubleValue() < 575);
            mark(this, "small", next.doubleValue() < 460);
        });
        compact.addListener(modeChanged);
        applyMode();
    }

    void toggleMode() { compact.set(!compact.get()); }
    void reset() { compact.set(false); }

    private void applyMode() {
        mark(this, "compact", compact.get());
        entries.values().forEach(this::display);
        setPrefWidth(compact.get() ? 48 : 76);
        setMinWidth(USE_PREF_SIZE);
        setMaxWidth(USE_PREF_SIZE);
    }

    private void display(Button b) {
        b.setContentDisplay(compact.get() ? ContentDisplay.GRAPHIC_ONLY : ContentDisplay.TOP);
    }

    private Button item(String id, String text, Icon icon) {
        var button = Ui.describe(new Button(text, icon.node(19)), text);
        button.getStyleClass().add("nav-item");
        button.setId("nav-" + id);
        button.setMaxWidth(Double.MAX_VALUE);
        button.setMinWidth(0);
        button.hoverProperty().addListener((p, old, over) -> {
            if (over && !button.isDisabled()) Motion.hover(button.getGraphic());
        });
        display(button);
        entries.put(id, button);
        return button;
    }

    void begin() {
        entries.keySet().removeIf(id -> !id.equals("settings") && !id.equals("jobs") && !id.equals("theme"));
        main.getChildren().clear();
    }

    void add(String id, String text, Icon icon, String description, Runnable action) {
        var b = item(id, text, icon);
        if (action == null) {
            Ui.describe(b, description + " · 对应模块尚未接入");
            // A disabled button cannot receive mouse events. Its parent owns the tooltip.
            var slot = new javafx.scene.layout.StackPane(b);
            javafx.scene.control.Tooltip.install(slot, b.getTooltip());
            main.getChildren().add(slot);
            b.setDisable(true);
        } else {
            main.getChildren().add(b);
            Ui.describe(b, description);
            b.setOnAction(e -> action.run());
        }
    }

    void select(String current) {
        entries.forEach((id, b) -> mark(b, "selected", id.equals(current)));
    }

    static void mark(Node node, String css, boolean on) {
        var classes = node.getStyleClass();
        if (on && !classes.contains(css)) classes.add(css);
        else if (!on) classes.remove(css);
    }

    @Override public void close() {
        menu.hide();
        compact.removeListener(modeChanged);
        entries.values().forEach(b -> Motion.cancel(b.getGraphic()));
    }
}

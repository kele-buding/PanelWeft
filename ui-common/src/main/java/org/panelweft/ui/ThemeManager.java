package org.panelweft.ui;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.EnumMap;
import java.util.Objects;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.ListChangeListener;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.PopupWindow;
import javafx.stage.Stage;
import javafx.stage.Window;

/** One theme per workbench, inherited by its owned dialogs, context menus and tooltip windows. */
public final class ThemeManager implements AutoCloseable {
    private static final String STYLES = Objects.requireNonNull(
            ThemeManager.class.getResource("controls.css")).toExternalForm();
    // A popup skin runs its first CSS pass before it enters Window.getWindows().
    // Supply the declarations in the owner's inherited stylesheet as well.
    private final EnumMap<Theme, String> sheets = new EnumMap<>(Theme.class);
    private final ReadOnlyObjectWrapper<Theme> theme = new ReadOnlyObjectWrapper<>();
    private final Parent root;
    private final ListChangeListener<Window> windows = change -> {
        while (change.next()) if (change.wasAdded()) change.getAddedSubList().forEach(this::apply);
    };

    public ThemeManager(Parent root, Theme initial) {
        this.root = root;
        for (Theme palette : Theme.values()) {
            String rule = ".root, .context-menu, .combo-box-popup, .tooltip, .dialog-pane { "
                    + palette.declarations() + " }";
            sheets.put(palette, "data:text/css;base64,"
                    + Base64.getEncoder().encodeToString(rule.getBytes(StandardCharsets.UTF_8)));
        }
        root.sceneProperty().addListener((p, old, scene) -> {
            if (scene != null) style(scene);
        });
        Window.getWindows().addListener(windows);
        set(initial);
    }

    public ReadOnlyObjectProperty<Theme> themeProperty() { return theme.getReadOnlyProperty(); }
    public Theme current() { return theme.get(); }
    public void set(Theme next) {
        theme.set(Objects.requireNonNull(next));
        if (root.getScene() != null) style(root.getScene());
        Window.getWindows().forEach(this::apply);
    }

    private void apply(Window window) {
        if (root.getScene() == null || window.getScene() == null) return;
        for (Window current = window; current != null; ) {
            if (current == root.getScene().getWindow()) {
                style(window.getScene());
                return;
            }
            if (current instanceof Stage dialog) current = dialog.getOwner();
            else if (current instanceof PopupWindow popup) current = popup.getOwnerWindow();
            else break;
        }
    }

    private void style(Scene scene) {
        var styles = scene.getStylesheets();
        if (!styles.contains(STYLES)) styles.add(0, STYLES);
        var palette = sheets.get(current());
        if (!styles.contains(palette)) {
            styles.removeAll(sheets.values());
            styles.add(0, palette);
        }
    }

    @Override public void close() { Window.getWindows().removeListener(windows); }
}

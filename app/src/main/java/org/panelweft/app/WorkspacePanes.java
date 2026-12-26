package org.panelweft.app;

import javafx.application.Platform;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TabPane;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import org.panelweft.ui.Theme;

/** Keep the central tabs mounted across resizes. Only the optional docks enter and leave the split. */
final class WorkspacePanes extends BorderPane {
    final VBox tools = new VBox();
    final StackPane properties = new StackPane();
    final StackPane preview = new StackPane();
    final SplitPane horizontal = new SplitPane();
    final SplitPane vertical = new SplitPane();
    private final Runnable changed;
    private final TabPane tabs;
    private double left, right, bottom;
    private boolean explorer, inspector, strip, dots;
    private boolean allowLeft, allowRight, allowStrip;
    private boolean positioned;
    private boolean forceLeft, forceRight, forceStrip;
    private Node dragging;

    WorkspacePanes(TabPane tabs, UiPreferences initial, Runnable changed) {
        this.tabs = tabs;
        this.changed = changed;
        tools.getStyleClass().add("tools");
        tools.setMinWidth(170);
        properties.setMinWidth(215);
        preview.setMinHeight(106);
        tabs.setMinSize(300, 225);
        vertical.setMinSize(300, 225);
        vertical.setOrientation(Orientation.VERTICAL);
        vertical.getItems().add(tabs);
        horizontal.getItems().add(vertical);
        SplitPane.setResizableWithParent(tools, false);
        SplitPane.setResizableWithParent(properties, false);
        SplitPane.setResizableWithParent(preview, false);
        setCenter(horizontal);
        restore(initial);
        widthProperty().addListener((p, old, n) -> adapt());
        heightProperty().addListener((p, old, n) -> adapt());
        addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            for (Node node = e.getPickResult().getIntersectedNode(); node != null; node = node.getParent()) {
                if (node.getStyleClass().contains("split-pane-divider")) {
                    if (node.getParent() == horizontal || node.getParent() == vertical) dragging = node.getParent();
                    break;
                }
            }
        });
        addEventFilter(MouseEvent.MOUSE_RELEASED, e -> {
            if (dragging == null) return;
            rememberSizes(dragging);
            dragging = null;
            changed.run();
        });
    }

    void rememberSizes(Node split) {
        if (split == horizontal) {
            if (leftShown()) left = Math.clamp(tools.getWidth(), 180, 440);
            if (rightShown()) right = Math.clamp(properties.getWidth(), 230, 480);
        } else if (stripShown()) bottom = Math.clamp(preview.getHeight(), 116, 340);
    }

    private void restore(UiPreferences prefs) {
        left = prefs.left(); right = prefs.right(); bottom = prefs.bottom();
        explorer = prefs.explorer(); inspector = prefs.inspector(); strip = prefs.strip(); dots = prefs.dots();
    }

    void reset() {
        restore(UiPreferences.DEFAULT);
        forceLeft = forceRight = forceStrip = false;
        adapt();
        changed.run();
    }

    UiPreferences preferences(Theme theme) {
        return new UiPreferences(theme, left, right, bottom, explorer, inspector, strip, dots);
    }

    boolean leftShown() { return horizontal.getItems().contains(tools); }
    boolean rightShown() { return horizontal.getItems().contains(properties); }
    boolean stripShown() { return vertical.getItems().contains(preview); }
    boolean dots() { return dots; }
    void dots(boolean show) { dots = show; changed.run(); }

    void left(boolean show) {
        forceLeft = explorer = show;
        if (show) forceRight = false;
        adapt();
        changed.run();
    }
    void right(boolean show) {
        forceRight = inspector = show;
        if (show) forceLeft = false;
        adapt();
        changed.run();
    }
    void strip(boolean show) {
        forceStrip = strip = show;
        adapt();
        changed.run();
    }

    void content(boolean leftAvailable, Node inspectorNode, Node previewNode) {
        allowLeft = leftAvailable;
        allowRight = inspectorNode != null;
        allowStrip = previewNode != null;
        if (!allowRight) properties.getChildren().clear();
        else if (!properties.getChildren().contains(inspectorNode)) properties.getChildren().setAll(inspectorNode);
        if (!allowStrip) preview.getChildren().clear();
        else if (!preview.getChildren().contains(previewNode)) preview.getChildren().setAll(previewNode);
        adapt();
    }

    private void adapt() {
        double w = getWidth() > 0 ? getWidth() : 1300;
        boolean showRight = allowRight && inspector && (w >= 780 || forceRight) && !(w < 950 && forceLeft);
        boolean showLeft = allowLeft && explorer && (forceLeft || w >= (showRight ? 950 : 735));
        boolean showBottom = allowStrip && strip && (forceStrip || getHeight() >= 570);
        if (leftShown() != showLeft) {
            if (showLeft) horizontal.getItems().add(0, tools);
            else horizontal.getItems().remove(tools);
        }
        if (rightShown() != showRight) {
            if (showRight) horizontal.getItems().add(properties);
            else horizontal.getItems().remove(properties);
        }
        if (stripShown() != showBottom) {
            if (showBottom) vertical.getItems().add(preview);
            else vertical.getItems().remove(preview);
        }
        if (positioned) return;
        positioned = true;
        Platform.runLater(() -> {
            positioned = false;
            double width = getWidth(), height = getHeight();
            if (width <= 0 || height <= 0 || dragging != null) return;
            double sides = (leftShown() ? left : 0) + (rightShown() ? right : 0);
            double factor = Math.min(1, Math.max(360, width - 535) / Math.max(1, sides));
            int i = 0;
            if (leftShown()) horizontal.setDividerPosition(i++, Math.max(174, left * factor) / width);
            if (rightShown()) horizontal.setDividerPosition(i, 1 - Math.max(218, right * factor) / width);
            if (stripShown()) vertical.setDividerPosition(0, 1 - Math.min(bottom, height * .35) / height);
        });
    }
}

package org.panelweft.app;

import java.util.HashSet;
import java.util.Set;
import javafx.application.Platform;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TabPane;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import org.panelweft.ui.Motion;
import org.panelweft.ui.Theme;

/** Keep the central tabs mounted across resizes. Only the optional docks enter and leave the split. */
final class WorkspacePanes extends BorderPane {
    final VBox tools = new VBox();
    final StackPane properties = new StackPane();
    final StackPane preview = new StackPane();
    final SplitPane horizontal = new SplitPane();
    final SplitPane vertical = new SplitPane();
    private final Runnable changed;
    private final Set<Node> collapsing = new HashSet<>();
    private Runnable visibilityChanged = () -> {};
    private double left, right, bottom;
    private boolean explorer, inspector, strip, dots;
    private boolean allowLeft, allowRight, allowStrip;
    private boolean positioned;
    private boolean forceLeft, forceRight, forceStrip;
    private Node dragging;

    WorkspacePanes(TabPane tabs, UiPreferences initial, Runnable changed) {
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

    void onVisibilityChange(Runnable handler) { visibilityChanged = handler; }

    void restore(UiPreferences prefs) {
        left = prefs.left(); right = prefs.right(); bottom = prefs.bottom();
        explorer = prefs.explorer(); inspector = prefs.inspector(); strip = prefs.strip(); dots = prefs.dots();
        forceLeft = forceRight = forceStrip = false;
        adapt();
    }

    void reset() {
        restore(UiPreferences.DEFAULT);
        changed.run();
    }

    UiPreferences preferences(Theme theme) {
        return new UiPreferences(theme, left, right, bottom, explorer, inspector, strip, dots);
    }

    boolean leftShown() { return horizontal.getItems().contains(tools) && !collapsing.contains(tools); }
    boolean rightShown() { return horizontal.getItems().contains(properties) && !collapsing.contains(properties); }
    boolean stripShown() { return vertical.getItems().contains(preview) && !collapsing.contains(preview); }
    boolean dots() { return dots; }
    void dots(boolean show) { dots = show; changed.run(); }

    void revealTools() {
        allowLeft = true;
        left(true);
    }

    void left(boolean show) {
        forceLeft = explorer = show;
        if (show) forceRight = false;
        adapt(true);
        changed.run();
    }
    void right(boolean show) {
        forceRight = inspector = show;
        if (show) forceLeft = false;
        adapt(true);
        changed.run();
    }
    void strip(boolean show) {
        forceStrip = strip = show;
        adapt(true);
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

    private void adapt() { adapt(false); }

    private void adapt(boolean animate) {
        double w = getWidth() > 0 ? getWidth() : 1300;
        boolean showRight = allowRight && inspector && (w >= 780 || forceRight) && !(w < 950 && forceLeft);
        boolean showLeft = allowLeft && explorer && (forceLeft || w >= (showRight ? 950 : 735));
        boolean showBottom = allowStrip && strip && (forceStrip || getHeight() >= 570);
        // A narrow workspace may have room for just one side. Swap it in the same pulse.
        dock(horizontal, tools, showLeft, animate && (showLeft || !showRight || w >= 950));
        dock(horizontal, properties, showRight, animate && (showRight || !showLeft || w >= 950));
        dock(vertical, preview, showBottom, animate);
        visibilityChanged.run();
        position();
    }

    private void dock(SplitPane split, Node node, boolean show, boolean animate) {
        var items = split.getItems();
        boolean mounted = items.contains(node);
        if (show && mounted && !collapsing.contains(node) || !show && !mounted) return;
        if (!show && animate && collapsing.contains(node)) return;
        collapsing.remove(node);
        node.setMouseTransparent(false);
        if (show) {
            if (!mounted) items.add(node == tools ? 0 : items.size(), node);
            if (animate) Motion.expand(node);
            else Motion.cancel(node);
        } else if (animate) {
            collapsing.add(node);
            node.setMouseTransparent(true);
            Motion.collapse(node, () -> {
                collapsing.remove(node);
                node.setMouseTransparent(false);
                items.remove(node);
                position();
            });
        } else {
            Motion.cancel(node);
            items.remove(node);
        }
    }

    private void position() {
        if (positioned) return;
        positioned = true;
        Platform.runLater(() -> {
            positioned = false;
            double width = getWidth(), height = getHeight();
            if (width <= 0 || height <= 0 || dragging != null || !collapsing.isEmpty()) return;
            double sides = (leftShown() ? left : 0) + (rightShown() ? right : 0);
            double factor = Math.min(1, Math.max(360, width - 535) / Math.max(1, sides));
            int i = 0;
            if (leftShown()) horizontal.setDividerPosition(i++, Math.max(174, left * factor) / width);
            if (rightShown()) horizontal.setDividerPosition(i, 1 - Math.max(218, right * factor) / width);
            if (stripShown()) vertical.setDividerPosition(0, 1 - Math.min(bottom, height * .35) / height);
        });
    }
}

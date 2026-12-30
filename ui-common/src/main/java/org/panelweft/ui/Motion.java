package org.panelweft.ui;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.Node;
import javafx.util.Duration;

/** FX thread only. Each animated node owns at most one transition. No focus or layout changes. */
public final class Motion {
    private static final BooleanProperty REDUCED = new SimpleBooleanProperty(Boolean.getBoolean("panelweft.reduceMotion"));
    private static final Object CURRENT = new Object();
    private static final Duration HOVER = Duration.millis(90);
    private static final Duration CONTENT = Duration.millis(125);
    private static final Duration PANEL = Duration.millis(165);

    private Motion() {}

    public static BooleanProperty reducedProperty() { return REDUCED; }

    public static void fade(Node node) { play(node, CONTENT, .84, 1, null); }
    public static void image(Node node) { play(node, CONTENT, .30, 1, null); }
    public static void hover(Node node) { play(node, HOVER, .72, 1, null); }
    public static void expand(Node node) { play(node, PANEL, .3, 1, null); }
    public static void collapse(Node node, Runnable remove) { play(node, PANEL, 1, 0, remove); }

    public static void cancel(Node node) {
        if (node.hasProperties() && node.getProperties().remove(CURRENT) instanceof FadeTransition previous) {
            previous.stop();
            if (!node.opacityProperty().isBound()) node.setOpacity(1);
        }
    }

    private static void play(Node node, Duration duration, double from, double to, Runnable finish) {
        if (node.hasProperties() && node.getProperties().containsKey(CURRENT)) from = node.getOpacity();
        cancel(node);
        // A contributed view may own its opacity. Never replace the module's binding or value.
        if (REDUCED.get() || node.opacityProperty().isBound() || node.getOpacity() != 1) {
            if (finish != null) finish.run();
            return;
        }
        var animation = new FadeTransition(duration, node);
        node.getProperties().put(CURRENT, animation);
        animation.setInterpolator(Interpolator.EASE_OUT);
        animation.setFromValue(from);
        animation.setToValue(to);
        animation.setOnFinished(event -> {
            if (!node.getProperties().remove(CURRENT, animation)) return;
            node.setOpacity(1);
            if (finish != null) finish.run();
        });
        node.setOpacity(from);
        animation.play();
    }
}

package org.panelweft.app;

import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import javafx.animation.PauseTransition;
import javafx.geometry.Rectangle2D;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;

/** Outer bounds are in JavaFX logical pixels. Keep the last normal rectangle while maximized. */
record WindowPlacement(double x, double y, double width, double height, boolean maximized) {
    static WindowPlacement initial(boolean welcome) {
        return new WindowPlacement(Double.NaN, Double.NaN, welcome ? 960 : 1280, welcome ? 620 : 800, false);
    }

    static WindowPlacement read(Properties values) {
        try {
            return new WindowPlacement(Double.parseDouble(values.getProperty("x", "NaN")),
                    Double.parseDouble(values.getProperty("y", "NaN")),
                    Double.parseDouble(values.getProperty("width", "1280")),
                    Double.parseDouble(values.getProperty("height", "800")),
                    Boolean.parseBoolean(values.getProperty("maximized")));
        } catch (IllegalArgumentException invalid) {
            return initial(false);
        }
    }

    void put(Properties p) {
        p.setProperty("x", Double.toString(x));
        p.setProperty("y", Double.toString(y));
        p.setProperty("width", Double.toString(width));
        p.setProperty("height", Double.toString(height));
        p.setProperty("maximized", Boolean.toString(maximized));
    }

    private double intersection(Rectangle2D screen) {
        if (!Double.isFinite(x) || !Double.isFinite(y)) return 0;
        return Math.max(0, Math.min(screen.getMaxX(), x + width) - Math.max(screen.getMinX(), x))
             * Math.max(0, Math.min(screen.getMaxY(), y + height) - Math.max(screen.getMinY(), y));
    }

    WindowPlacement fit(List<Rectangle2D> screens, Rectangle2D primary) {
        var area = screens.stream().filter(s -> intersection(s) > 0)
                .max(Comparator.comparingDouble(this::intersection)).orElse(primary);
        double w = Math.min(area.getWidth(), Double.isFinite(width) ? Math.max(720, width) : 1280);
        double h = Math.min(area.getHeight(), Double.isFinite(height) ? Math.max(480, height) : 800);
        boolean center = !(intersection(area) > 0);
        double left = center ? area.getMinX() + (area.getWidth() - w) / 2 : Math.clamp(x, area.getMinX(), area.getMaxX() - w);
        double top = center ? area.getMinY() + (area.getHeight() - h) / 2 : Math.clamp(y, area.getMinY(), area.getMaxY() - h);
        return new WindowPlacement(left, top, w, h, maximized);
    }

    WindowPlacement apply(Stage stage) {
        var fitted = fit(Screen.getScreens().stream().map(Screen::getVisualBounds).toList(),
                Screen.getPrimary().getVisualBounds());
        stage.setMinWidth(Math.min(720, fitted.width));
        stage.setMinHeight(Math.min(480, fitted.height));
        stage.setWidth(fitted.width);
        stage.setHeight(fitted.height);
        stage.setX(fitted.x);
        stage.setY(fitted.y);
        return fitted;
    }

    static final class Tracker {
        private WindowPlacement normal;
        private final Stage stage;
        private final PauseTransition settled = new PauseTransition(Duration.millis(180));

        Tracker(Stage stage, WindowPlacement initial) {
            this.stage = stage;
            normal = initial.apply(stage);
            settled.setOnFinished(e -> measure());
            for (var value : List.of(stage.widthProperty(), stage.heightProperty(), stage.xProperty(), stage.yProperty())) {
                value.addListener(o -> settled.playFromStart());
            }
        }

        void show() {
            boolean maximize = normal.maximized;
            stage.show();
            // On macOS the initial native size notification can overwrite a pre-show zoom.
            if (maximize) javafx.application.Platform.runLater(() -> {
                if (stage.isShowing()) stage.setMaximized(true);
            });
        }

        private void measure() {
            if (stage.isShowing() && !stage.isMaximized() && !stage.isFullScreen() && !stage.isIconified()) {
                normal = new WindowPlacement(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight(), false);
            }
        }

        WindowPlacement snapshot() {
            settled.stop();
            measure();
            return new WindowPlacement(normal.x, normal.y, normal.width, normal.height, stage.isMaximized());
        }
    }
}

package org.panelweft.app;

import java.io.IOException;
import java.nio.file.*;
import java.util.Properties;
import org.panelweft.ui.Theme;

/** Global appearance and per-project dock geometry, stored outside every project and never included in migrations. */
record UiPreferences(Theme theme, double left, double right, double bottom,
                     boolean explorer, boolean inspector, boolean strip, boolean dots) {
    static final UiPreferences DEFAULT = new UiPreferences(Theme.LIGHT, 264, 268, 164, true, false, false, true);

    static UiPreferences read(Path home) {
        return from(LocalState.read(home.resolve("workspace.properties")));
    }

    static UiPreferences from(Properties props) {
        try {
            return new UiPreferences(Theme.valueOf(props.getProperty("theme", "LIGHT")),
                    size(props, "left", 264, 180, 440), size(props, "right", 268, 230, 480),
                    size(props, "bottom", 164, 116, 340), flag(props, "explorer"),
                    Boolean.parseBoolean(props.getProperty("inspector")),
                    Boolean.parseBoolean(props.getProperty("strip")), flag(props, "dots"));
        } catch (IllegalArgumentException unreadable) {
            return DEFAULT;
        }
    }

    private static boolean flag(Properties p, String name) {
        return !"false".equals(p.getProperty(name));
    }

    private static double size(Properties p, String name, int initial, int min, int max) {
        double n = Double.parseDouble(p.getProperty(name, String.valueOf(initial)));
        return Double.isFinite(n) ? Math.clamp(n, min, max) : initial;
    }

    void save(Path home) throws IOException {
        LocalState.write(home.resolve("workspace.properties"), properties());
    }

    Properties properties() {
        var data = new Properties();
        data.setProperty("theme", theme.name());
        data.setProperty("left", Double.toString(left));
        data.setProperty("right", Double.toString(right));
        data.setProperty("bottom", Double.toString(bottom));
        data.setProperty("explorer", Boolean.toString(explorer));
        data.setProperty("inspector", Boolean.toString(inspector));
        data.setProperty("strip", Boolean.toString(strip));
        data.setProperty("dots", Boolean.toString(dots));
        return data;
    }
}

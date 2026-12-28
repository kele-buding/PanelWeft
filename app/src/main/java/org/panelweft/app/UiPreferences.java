package org.panelweft.app;

import java.io.IOException;
import java.nio.file.*;
import java.util.Properties;
import org.panelweft.ui.Theme;

/** Per-installation view state, stored outside every project and never included in migrations. */
record UiPreferences(Theme theme, double left, double right, double bottom,
                     boolean explorer, boolean inspector, boolean strip, boolean dots) {
    static final UiPreferences DEFAULT = new UiPreferences(Theme.LIGHT, 220, 268, 144, true, true, true, true);

    static UiPreferences read(Path home) {
        var props = new Properties();
        try (var in = Files.newInputStream(home.resolve("workspace.properties"), LinkOption.NOFOLLOW_LINKS)) {
            props.load(in);
            return new UiPreferences(Theme.valueOf(props.getProperty("theme", "LIGHT")),
                    size(props, "left", 220, 180, 440), size(props, "right", 268, 230, 480),
                    size(props, "bottom", 144, 116, 340), flag(props, "explorer"),
                    flag(props, "inspector"), flag(props, "strip"), flag(props, "dots"));
        } catch (IOException | IllegalArgumentException | SecurityException unreadable) {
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
        Files.createDirectories(home);
        var data = new Properties();
        data.setProperty("theme", theme.name());
        data.setProperty("left", Double.toString(left));
        data.setProperty("right", Double.toString(right));
        data.setProperty("bottom", Double.toString(bottom));
        data.setProperty("explorer", Boolean.toString(explorer));
        data.setProperty("inspector", Boolean.toString(inspector));
        data.setProperty("strip", Boolean.toString(strip));
        data.setProperty("dots", Boolean.toString(dots));
        var temp = Files.createTempFile(home, ".layout-", ".tmp");
        try {
            try (var stream = Files.newOutputStream(temp)) { data.store(stream, "PanelWeft"); }
            var target = home.resolve("workspace.properties");
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unavailable) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}

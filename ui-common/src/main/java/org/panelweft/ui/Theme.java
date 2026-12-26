package org.panelweft.ui;

import javafx.scene.paint.Color;

/** Looked-up colors for the scene and the equivalent JavaFX Canvas paints. */
public enum Theme {
    LIGHT("ffffff", "f5f6f9", "fafbfc", "e9ebf0", "dce0e7", "252a33", "616b7b",
            "365fd0", "e5ecff", "b55214", "bb3444", "24764c", "d8dee8", "9da8b8"),
    DARK("282a2e", "202125", "191a1d", "35373b", "3c3e44", "e6e8ee", "aab0bd",
            "93acff", "353f58", "ffb373", "ff94a0", "79d6a7", "32343a", "787f8e");

    public final Color paper, panel, canvas, hover, line, ink, muted, accent, selected,
            warning, danger, success, dot, edge;
    private final String declarations;

    Theme(String... values) {
        String[] names = {"paper", "panel", "canvas", "hover", "line", "ink", "muted",
                "accent", "selected", "warning", "danger", "success", "dot", "edge"};
        var text = new StringBuilder();
        var colors = new Color[names.length];
        for (int i = 0; i < names.length; i++) {
            colors[i] = Color.web("#" + values[i]);
            text.append("-pw-").append(names[i]).append(": #").append(values[i]).append("; ");
        }
        declarations = text.toString();
        paper = colors[0]; panel = colors[1]; canvas = colors[2]; hover = colors[3];
        line = colors[4]; ink = colors[5]; muted = colors[6]; accent = colors[7];
        selected = colors[8]; warning = colors[9]; danger = colors[10]; success = colors[11];
        dot = colors[12]; edge = colors[13];
    }

    String declarations() {
        return declarations + Typography.css();
    }
}

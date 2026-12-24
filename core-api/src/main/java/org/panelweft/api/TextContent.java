package org.panelweft.api;

import java.util.Objects;

public record TextContent(String text, String action, String dialogue) implements Content {
    public TextContent {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(dialogue, "dialogue");
    }

    @Override
    public String toString() {
        return "TextContent[redacted]";
    }
}

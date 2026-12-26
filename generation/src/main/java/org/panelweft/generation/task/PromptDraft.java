package org.panelweft.generation.task;

import java.util.List;
import java.util.Objects;

/** Traceable composition of submitted context and the user's final addition. */
public record PromptDraft(String prompt, List<PromptSegment> segments, String userPrompt) {
    public PromptDraft {
        Objects.requireNonNull(prompt, "prompt");
        segments = List.copyOf(segments);
        Objects.requireNonNull(userPrompt, "userPrompt");
        if (prompt.isBlank() || segments.isEmpty()) {
            throw new IllegalArgumentException("empty prompt");
        }
    }

    @Override
    public String toString() {
        return "PromptDraft[redacted]";
    }
}

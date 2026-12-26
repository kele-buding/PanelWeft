package org.panelweft.core;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.panelweft.api.Kind;
import org.panelweft.api.TextContent;

/** A fixed, versioned wire type. Project data never names a Java class. */
record TextSnapshot(int format, TextContent content) {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    static String encode(TextContent value) {
        try {
            return JSON.writeValueAsString(new TextSnapshot(1, value));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot encode text snapshot");
        }
    }

    static TextContent decode(String json) {
        try {
            var snapshot = JSON.readValue(json, TextSnapshot.class);
            if (snapshot == null || snapshot.format != 1 || snapshot.content == null) {
                throw new IllegalStateException("Unknown text snapshot format");
            }
            return snapshot.content;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid text snapshot");
        }
    }

    static boolean accepts(Kind kind, TextContent text) {
        return switch (kind) {
            case CHARACTER, SCENE, PROP, CHAPTER -> text.action().isEmpty() && text.dialogue().isEmpty();
            case SCRIPT -> !text.text().isBlank() || !text.action().isBlank() || !text.dialogue().isBlank();
            case SHOT -> true;
            default -> false;
        };
    }
}

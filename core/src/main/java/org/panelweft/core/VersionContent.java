package org.panelweft.core;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.panelweft.api.*;

import java.util.UUID;

/** Keep the D2 text format. Original image identity and novel membership live in SQL. */
final class VersionContent {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String IMAGE = "{\"format\":1,\"type\":\"image\"}";
    private static final String NOVEL = "{\"format\":1,\"type\":\"novel\"}";
    private record LayoutSnapshot(int format, PageLayout page) {}

    private VersionContent() {}

    static String encode(Content content) {
        try {
            return switch (content) {
                case TextContent text -> TextSnapshot.encode(text);
                case ImageContent ignored -> IMAGE;
                case NovelContent ignored -> NOVEL;
                case PageLayout page -> JSON.writeValueAsString(new LayoutSnapshot(1, page));
            };
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Cannot encode layout");
        }
    }

    // Only a known-format, local decoding failure is recoverable. Unknown schemas and conflicting
    // projections remain fatal to opening the project.
    static boolean localFailure(Kind kind, String json) {
        try {
            var node = JSON.readTree(json);
            if (node == null || !node.path("format").isInt() || node.path("format").asInt() != 1) return false;
            return switch (kind) {
                case NOVEL -> false;
                case IMAGE, FRAME -> !node.hasNonNull("type");
                case PAGE -> !node.has("type") && !node.has("content");
                default -> !node.has("type") && !node.has("page");
            };
        } catch (JsonProcessingException invalid) {
            return false;
        }
    }

    static Content read(Kind kind, Ref exact, String json, String resource) {
        return switch (kind) {
            case IMAGE, FRAME -> {
                if (!IMAGE.equals(json)) throw new IllegalStateException("Unsupported image snapshot");
                yield new ImageContent(new ResourceId(UUID.fromString(resource)));
            }
            case PAGE -> layout(json);
            case NOVEL -> {
                if (!NOVEL.equals(json)) throw new IllegalStateException("Unsupported novel snapshot");
                yield StructureOperations.novel(exact);
            }
            default -> {
                var text = TextSnapshot.decode(json);
                if (!TextSnapshot.accepts(kind, text)) throw new IllegalStateException("Wrong text type");
                yield text;
            }
        };
    }

    static PageLayout layout(String json) {
        try {
            var value = JSON.readValue(json, LayoutSnapshot.class);
            if (value == null || value.format() != 1 || value.page() == null || !PageOperations.valid(value.page())) {
                throw new IllegalStateException("Unsupported layout");
            }
            return value.page();
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid layout");
        }
    }
}

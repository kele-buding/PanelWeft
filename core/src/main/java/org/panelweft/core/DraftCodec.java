package org.panelweft.core;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.panelweft.api.*;

/** Only these fixed wire names can select a draft type in a project file. */
record DraftCodec(int format,
                  @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
                  @JsonSubTypes({
                          @JsonSubTypes.Type(value = AssetEdit.class, name = "asset"),
                          @JsonSubTypes.Type(value = NovelEdit.class, name = "novel"),
                          @JsonSubTypes.Type(value = ShotOrder.class, name = "shots"),
                          @JsonSubTypes.Type(value = PageOrder.class, name = "pages"),
                          @JsonSubTypes.Type(value = PageEdit.class, name = "page"),
                          @JsonSubTypes.Type(value = Swap.class, name = "swap")
                  }) Edit edit) {
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = TextContent.class, name = "text"),
            @JsonSubTypes.Type(value = ImageContent.class, name = "image")
    })
    private interface AssetContent {}

    private static final ObjectMapper JSON = new ObjectMapper().addMixIn(Content.class, AssetContent.class)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    static String encode(Edit edit) {
        try {
            return JSON.writeValueAsString(new DraftCodec(1, edit));
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Cannot encode draft");
        }
    }

    static Edit decode(String body) {
        try {
            var data = JSON.readValue(body, DraftCodec.class);
            if (data == null || data.format != 1 || data.edit == null) {
                throw new IllegalStateException("Unknown draft format");
            }
            return data.edit;
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Invalid draft");
        }
    }

    static Kind kind(Edit edit) {
        return switch (edit) {
            case AssetEdit asset -> asset.kind();
            case NovelEdit ignored -> Kind.NOVEL;
            case ShotOrder ignored -> Kind.SHOT;
            case Swap ignored -> Kind.PAGE;
            case PageOrder ignored -> Kind.PAGE;
            case PageEdit ignored -> Kind.PAGE;
        };
    }

    static Ref base(Edit edit) {
        return switch (edit) {
            case AssetEdit asset -> asset.base();
            case NovelEdit novel -> novel.base();
            case ShotOrder ignored -> null;
            case Swap swap -> swap.page();
            case PageOrder ignored -> null;
            case PageEdit page -> page.base();
        };
    }

    static Edit persistent(Edit edit) {
        if (!(edit instanceof AssetEdit asset) || asset.preparation() == null) return edit;
        return new AssetEdit(asset.kind(), asset.base(), asset.baseLinkRevision(), asset.name(),
                asset.content(), asset.inputs(), null, asset.sourceNote(), asset.changeNote());
    }
}

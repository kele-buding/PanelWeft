package org.panelweft.editor.model;

import java.util.Objects;
import org.panelweft.api.AssetId;
import org.panelweft.api.DraftId;
import org.panelweft.api.Ref;
import org.panelweft.api.Span;

/**
 * Immutable chapter row of the novel editor. M is the chapter version locked by the
 * book combination, B the edit base of this chapter, C the chapter asset's independent
 * current version. New chapters have assetId/baseM/baseB/currentC = null.
 */
public record ChapterDraft(DraftId local, AssetId assetId, Ref baseM, Ref baseB, Ref currentC,
                           String title, String body, Span original) {
    public ChapterDraft {
        Objects.requireNonNull(local, "local");
        title = title == null ? "" : title;
        body = body == null ? "" : body;
    }

    public ChapterDraft withTitle(String value) {
        return new ChapterDraft(local, assetId, baseM, baseB, currentC, value, body, original);
    }

    public ChapterDraft withBody(String value) {
        return new ChapterDraft(local, assetId, baseM, baseB, currentC, title, value, original);
    }

    public ChapterDraft withBaseB(Ref value) {
        return new ChapterDraft(local, assetId, baseM, value, currentC, title, body, original);
    }

    public ChapterDraft withCurrentC(Ref value) {
        return new ChapterDraft(local, assetId, baseM, baseB, value, title, body, original);
    }

    public ChapterDraft withBaseM(Ref value) {
        return new ChapterDraft(local, assetId, value, baseB, currentC, title, body, original);
    }

    public ChapterDraft withAsset(AssetId newAsset, Ref m, Ref b, Ref c) {
        return new ChapterDraft(local, newAsset, m, b, c, title, body, original);
    }

    public ChapterDraft withoutOriginal() {
        return new ChapterDraft(local, assetId, baseM, baseB, currentC, title, body, null);
    }

    public boolean isNew() { return assetId == null; }
}

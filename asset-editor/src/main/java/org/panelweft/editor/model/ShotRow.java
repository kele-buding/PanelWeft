package org.panelweft.editor.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.AssetId;
import org.panelweft.api.Detail;
import org.panelweft.api.DraftId;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Ref;
import org.panelweft.api.TextContent;
import org.panelweft.api.Use;

/**
 * One row of the project's unique SHOTS order. Existing rows keep their current Ref as
 * base and edit content through a separate content draft (contentDraftId == local); new
 * or copied rows only carry a local DraftId and live in the ShotOrder draft until saved.
 */
public record ShotRow(DraftId local, DraftId contentDraftId, AssetId assetId, Ref base, Ref copiedFrom,
                      String name, String description, String action, String dialogue,
                      Ref scriptRef, List<LinkSlot> references, boolean newOrCopied, boolean dirty,
                      boolean detailLoaded, Long baseLinkRevision, Link scriptLink) {
    public ShotRow {
        Objects.requireNonNull(local, "local");
        contentDraftId = contentDraftId == null ? local : contentDraftId;
        name = name == null ? "" : name;
        description = description == null ? "" : description;
        action = action == null ? "" : action;
        dialogue = dialogue == null ? "" : dialogue;
        references = references == null ? List.of() : List.copyOf(references);
        if (newOrCopied && assetId != null) throw new IllegalArgumentException("new row cannot have asset");
    }

    public boolean isNew() { return assetId == null; }

    public static ShotRow existing(DraftId contentDraftId, AssetId assetId, Ref base, String name) {
        return new ShotRow(contentDraftId, contentDraftId, assetId, base, null, name, "", "", "",
                null, List.of(), false, false, false, null, null);
    }

    public static ShotRow fresh(DraftId local, Ref copiedFrom, String name) {
        return new ShotRow(local, local, null, null, copiedFrom, name, "", "", "",
                null, List.of(), true, true, true, null, null);
    }

    /** Typing or adding a separate reference keeps the same target for an open picker. */
    public boolean sameBasis(ShotRow other) {
        return other != null && other.detailLoaded && local.equals(other.local)
                && Objects.equals(base, other.base) && Objects.equals(baseLinkRevision, other.baseLinkRevision);
    }

    public ShotRow withName(String value) {
        return new ShotRow(local, contentDraftId, assetId, base, copiedFrom, value, description, action,
                dialogue, scriptRef, references, newOrCopied, true, detailLoaded, baseLinkRevision, scriptLink);
    }

    public ShotRow withDescription(String value) {
        return new ShotRow(local, contentDraftId, assetId, base, copiedFrom, name, value, action,
                dialogue, scriptRef, references, newOrCopied, true, detailLoaded, baseLinkRevision, scriptLink);
    }

    public ShotRow withAction(String value) {
        return new ShotRow(local, contentDraftId, assetId, base, copiedFrom, name, description, value,
                dialogue, scriptRef, references, newOrCopied, true, detailLoaded, baseLinkRevision, scriptLink);
    }

    public ShotRow withDialogue(String value) {
        return new ShotRow(local, contentDraftId, assetId, base, copiedFrom, name, description, action,
                value, scriptRef, references, newOrCopied, true, detailLoaded, baseLinkRevision, scriptLink);
    }

    public ShotRow withScriptRef(Ref value) {
        Link link = value == null ? null
                : value.equals(scriptRef) && scriptLink != null && value.equals(scriptLink.input()) ? scriptLink
                : new Link(value, Use.SCRIPT, "script", null, null, null);
        return new ShotRow(local, contentDraftId, assetId, base, copiedFrom, name, description, action,
                dialogue, value, references, newOrCopied, true, detailLoaded, baseLinkRevision, link);
    }

    public ShotRow withReferences(List<LinkSlot> value) {
        return new ShotRow(local, contentDraftId, assetId, base, copiedFrom, name, description, action,
                dialogue, scriptRef, List.copyOf(value), newOrCopied, true, detailLoaded, baseLinkRevision, scriptLink);
    }

    /** Install all fields and the effective links from one exact-version read. */
    public ShotRow withDetail(Detail detail) {
        if (dirty || !detail.info().ref().equals(base) || detail.kind() != Kind.SHOT
                || !(detail.content() instanceof TextContent text)) {
            throw new IllegalArgumentException("分镜详情与当前行不匹配");
        }
        Link script = null;
        var refs = new ArrayList<LinkSlot>();
        for (Link link : detail.effective()) {
            if (link.use() == Use.SCRIPT) script = link;
            else refs.add(new LinkSlot(link.position(), link.input(), link.use(), link.note(), "", 0, link));
        }
        return new ShotRow(local, contentDraftId, assetId, base, null, detail.name(),
                text.text(), text.action(), text.dialogue(), script == null ? null : script.input(), refs,
                false, false, true, detail.linkRevision(), script);
    }

    public ShotRow withDirty(boolean value) {
        return new ShotRow(local, contentDraftId, assetId, base, copiedFrom, name, description, action,
                dialogue, scriptRef, references, newOrCopied, value, detailLoaded, baseLinkRevision, scriptLink);
    }

    /** Only a confirmed binding may carry newer edits across versions. */
    public ShotRow afterSave(Detail saved, boolean newer) {
        Ref ref = saved.info().ref();
        if (!newer) return existing(local, ref.asset(), ref, saved.name()).withDetail(saved);
        return new ShotRow(local, local, ref.asset(), ref, null, name, description, action,
                dialogue, scriptRef, references, false, true, true, saved.linkRevision(), scriptLink);
    }

    public boolean blank() {
        return description.isBlank() && action.isBlank() && dialogue.isBlank();
    }

    public TextContent content() {
        return new TextContent(description, action, dialogue);
    }

    /** Builds the complete link list: optional SCRIPT association first, then references. */
    public List<Link> links() {
        var links = new ArrayList<Link>();
        if (scriptRef != null) links.add(scriptLink != null && scriptRef.equals(scriptLink.input())
                ? new Link(scriptRef, Use.SCRIPT, scriptLink.position(), scriptLink.note(),
                scriptLink.sourceNovel(), scriptLink.chapterIndex())
                : new Link(scriptRef, Use.SCRIPT, "script", null, null, null));
        for (LinkSlot slot : references) {
            if (!slot.removalPending()) links.add(slot.toLink());
        }
        return links;
    }

    /** Formal content edit for this row; new/copied rows have no base. */
    public AssetEdit edit() {
        String stripped = name == null ? "" : name.strip();
        if (newOrCopied) {
            return new AssetEdit(Kind.SHOT, null, null, stripped, content(), links(), null, null, null);
        }
        return new AssetEdit(Kind.SHOT, base, baseLinkRevision, stripped, content(), links(), null, null, null);
    }
}

package org.panelweft.editor.model;

import java.util.Objects;
import org.panelweft.api.Ref;

/** A reference-image slot in the settings editor. Removing is staged until save. */
public final class ReferenceSlot {
    private final String position;
    private final Ref ref;
    private final String displayName;
    private final long versionNumber;
    private final org.panelweft.api.Link sourceLink;
    private boolean removalPending;

    public ReferenceSlot(String position, Ref ref, String displayName, long versionNumber) {
        this(position, ref, displayName, versionNumber, null);
    }

    public ReferenceSlot(String position, Ref ref, String displayName, long versionNumber,
                         org.panelweft.api.Link sourceLink) {
        this.position = Objects.requireNonNull(position, "position");
        this.ref = Objects.requireNonNull(ref, "ref");
        this.displayName = displayName == null ? "" : displayName;
        this.versionNumber = versionNumber;
        this.sourceLink = sourceLink;
    }

    public String position() { return position; }
    public Ref ref() { return ref; }
    public String displayName() { return displayName; }
    public long versionNumber() { return versionNumber; }
    /** The full original Link (including note and source fields) when restored from Core/draft. */
    public org.panelweft.api.Link sourceLink() { return sourceLink; }
    public boolean removalPending() { return removalPending; }
    public void toggleRemoval() { removalPending = !removalPending; }

    /** Builds the link submitted for this slot; unchanged slots keep the complete original Link. */
    public org.panelweft.api.Link toLink() {
        if (sourceLink == null) {
            return new org.panelweft.api.Link(ref, org.panelweft.api.Use.REFERENCE_IMAGE, position,
                    null, null, null);
        }
        return new org.panelweft.api.Link(ref, sourceLink.use(), sourceLink.position(), sourceLink.note(),
                sourceLink.sourceNovel(), sourceLink.chapterIndex());
    }
}

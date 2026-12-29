package org.panelweft.editor.model;

import java.util.Objects;
import org.panelweft.api.Link;
import org.panelweft.api.Ref;
import org.panelweft.api.Use;

/**
 * One exact-version reference slot in a script or shot editor. Removal is staged until the
 * formal save succeeds; unchanged slots keep their complete original Link.
 */
public final class LinkSlot {
    private final String position;
    private final Ref ref;
    private final Use use;
    private final String note;
    private final String displayName;
    private final long versionNumber;
    private final Link sourceLink;
    private boolean removalPending;

    public LinkSlot(String position, Ref ref, Use use, String note, String displayName,
                    long versionNumber, Link sourceLink) {
        this.position = Objects.requireNonNull(position, "position");
        this.ref = Objects.requireNonNull(ref, "ref");
        this.use = Objects.requireNonNull(use, "use");
        this.note = note;
        this.displayName = displayName == null ? "" : displayName;
        this.versionNumber = versionNumber;
        this.sourceLink = sourceLink;
    }

    public LinkSlot(String position, Ref ref, Use use, String note, String displayName,
                    long versionNumber) {
        this(position, ref, use, note, displayName, versionNumber, null);
    }

    public LinkSlot(String position, Ref ref, Use use, String displayName, long versionNumber) {
        this(position, ref, use, null, displayName, versionNumber, null);
    }

    public String position() { return position; }
    public Ref ref() { return ref; }
    public Use use() { return use; }
    public String note() { return note; }
    public String displayName() { return displayName; }
    public long versionNumber() { return versionNumber; }
    public Link sourceLink() { return sourceLink; }
    public boolean removalPending() { return removalPending; }
    public void toggleRemoval() { removalPending = !removalPending; }

    public Link toLink() {
        if (sourceLink != null) return sourceLink;
        return new Link(ref, use, position, note, null, null);
    }
}

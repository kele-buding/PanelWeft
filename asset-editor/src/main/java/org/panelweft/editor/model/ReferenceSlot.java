package org.panelweft.editor.model;

import java.util.Objects;
import org.panelweft.api.Ref;

/** A reference-image slot in the settings editor. Removing is staged until save. */
public final class ReferenceSlot {
    private final String position;
    private final Ref ref;
    private final String displayName;
    private final long versionNumber;
    private boolean removalPending;

    public ReferenceSlot(String position, Ref ref, String displayName, long versionNumber) {
        this.position = Objects.requireNonNull(position, "position");
        this.ref = Objects.requireNonNull(ref, "ref");
        this.displayName = displayName == null ? "" : displayName;
        this.versionNumber = versionNumber;
    }

    public String position() { return position; }
    public Ref ref() { return ref; }
    public String displayName() { return displayName; }
    public long versionNumber() { return versionNumber; }
    public boolean removalPending() { return removalPending; }
    public void toggleRemoval() { removalPending = !removalPending; }
}

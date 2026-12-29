package org.panelweft.editor.model;

/** Editor-facing state of the formal save pipeline. */
public enum SaveStatus {
    CLEAN, DIRTY, DRAFT_SAVED, SAVING, CHECK, FAILED, AWAITING_VERIFY, SAVED
}

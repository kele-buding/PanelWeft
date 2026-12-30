package org.panelweft.editor.model;

/** Result of comparing a draft read-back with the snapshot expected after a formal save. */
public enum DraftReconcile {
    MATCH, DIFFERENT_CONTENT, NONE, READ_FAILED
}

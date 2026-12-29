package org.panelweft.editor.model;

/** Lifecycle of one row in a serial image-import batch. */
public enum ImportPhase {
    WAITING,
    PREPARING,
    WAITING_FORMAT,
    SUBMITTING,
    SUCCESS,
    NEEDS_CONFIRM,
    FAILED,
    UNKNOWN,
    NOT_STARTED
}

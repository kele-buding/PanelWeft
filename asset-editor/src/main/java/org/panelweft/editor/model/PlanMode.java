package org.panelweft.editor.model;

/**
 * Local context of a manual plan step handed to an editor through {@code Location.plan/step}.
 * Only an explicit user start moves LOCATED to ACTIVE; every other state blocks formal saves
 * (except NONE and EXITED, which are independent saves with no step).
 */
public enum PlanMode {
    NONE, LOCATED, STARTING, ACTIVE, RESTORING, BLOCKED, EXITED, FEEDBACK_UNKNOWN
}

package org.panelweft.editor.model;

/** Outcome of rebinding a newer local draft snapshot after a formal save succeeded. */
public enum DraftRebase {
    /** No newer input or no stored draft; the caller schedules the normal autosave. */
    NONE,
    /** The stored draft already matches the rebound snapshot exactly. */
    REUSED,
    /** The stored draft had an older basis for the same content; a new sequence was allocated. */
    REBASED,
    /** A higher sequence or different same-sequence content exists; local input is kept and blocked. */
    CONFLICT,
    /** The stored draft could not be read; keep input and retry the original receipt later. */
    READ_FAILED
}

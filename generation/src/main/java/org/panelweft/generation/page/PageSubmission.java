package org.panelweft.generation.page;

import org.panelweft.api.Action;
import org.panelweft.api.OpKey;
import org.panelweft.api.PageEdit;
import org.panelweft.api.Write;

/** Frozen before any asynchronous work. Never obtain the submitted sequence from form again. */
record PageSubmission(PageEditing form, Write write, PageEdit edit) {
    OpKey key() {
        return new OpKey(write.session().project(), Action.SAVE_PAGE, write.id());
    }
}

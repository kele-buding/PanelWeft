package org.panelweft.editor.ui.contribution;

import java.util.Optional;
import org.panelweft.api.Session;
import org.panelweft.ui.Location;
import org.panelweft.ui.NavigationContribution;
import org.panelweft.ui.View;

/** Global project entry; visible with or without an open project session. */
public final class ProjectNavigation implements NavigationContribution {
    public static final String KEY = "asset-editor.projects";

    @Override public String key() { return KEY; }
    @Override public String label() { return "项目"; }
    @Override public boolean visible(Optional<Session> session) { return true; }

    @Override
    public Location destination(Optional<Session> session) {
        return new Location(View.PROJECTS, session == null ? null : session.orElse(null),
                null, null, null, null, null, null, null, null, null, null);
    }
}

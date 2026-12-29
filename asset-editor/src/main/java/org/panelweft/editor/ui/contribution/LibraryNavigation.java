package org.panelweft.editor.ui.contribution;

import java.util.Optional;
import org.panelweft.api.Session;
import org.panelweft.ui.Location;
import org.panelweft.ui.NavigationContribution;
import org.panelweft.ui.View;

/** Library entry; visible only while a project session is active. */
public final class LibraryNavigation implements NavigationContribution {
    public static final String KEY = "asset-editor.library";

    @Override public String key() { return KEY; }
    @Override public String label() { return "资料库"; }

    @Override
    public boolean visible(Optional<Session> session) {
        return session != null && session.isPresent();
    }

    @Override
    public Location destination(Optional<Session> session) {
        return new Location(View.LIBRARY, session == null ? null : session.orElse(null),
                null, null, null, null, null, null, null, null, null, null);
    }
}

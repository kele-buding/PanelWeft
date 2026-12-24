package org.panelweft.ui;

import java.util.Optional;
import org.panelweft.api.Session;

public interface NavigationContribution {
    String key();
    String label();
    boolean visible(Optional<Session> session);
    Location destination(Optional<Session> session);
}

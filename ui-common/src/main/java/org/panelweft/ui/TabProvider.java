package org.panelweft.ui;

import java.util.Set;

public interface TabProvider {
    Set<View> views();
    WorkspaceTab create(Location target);
}

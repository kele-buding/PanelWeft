package org.panelweft.ui;

public interface ToolPaneProvider {
    String key();
    boolean supports(Location target);
    PaneHandle create(Location target);
}

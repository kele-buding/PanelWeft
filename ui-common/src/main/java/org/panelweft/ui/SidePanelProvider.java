package org.panelweft.ui;

/** Opt in to a project-scoped activity instead of following the active editor's lifecycle. */
public interface SidePanelProvider extends ToolPaneProvider {
    /** View of the navigation destination, e.g. TASK for AI generation, PAGE for layout. */
    View activity();
    @Override SidePanelHandle create(Location destination);
}

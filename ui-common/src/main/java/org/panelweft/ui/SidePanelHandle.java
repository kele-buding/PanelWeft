package org.panelweft.ui;

import java.util.List;
import javafx.scene.Node;

/** One instance per project window. All callbacks run on the FX thread. */
public interface SidePanelHandle extends PaneHandle {
    /** Compact commands for the shared header. The shell owns the title. */
    default List<Node> actions() { return List.of(); }
    /** Called on reveal, after the initial context. */
    default void activate() {}
    /** A hidden panel keeps its controls and local selection until close(). */
    default void deactivate() {}
    /** The active editor's location, or null for an empty editor area. Never a tree selection. */
    default void context(Location location) {}
}

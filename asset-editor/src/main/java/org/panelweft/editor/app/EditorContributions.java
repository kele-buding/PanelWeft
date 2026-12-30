package org.panelweft.editor.app;

import java.util.List;
import java.util.Objects;
import org.panelweft.ui.NavigationContribution;
import org.panelweft.ui.TabProvider;
import org.panelweft.ui.ToolPaneProvider;

/** The immutable set of workbench contributions owned by module A. */
public record EditorContributions(
        List<NavigationContribution> navigation,
        List<ToolPaneProvider> toolPanes,
        List<TabProvider> tabs) {
    public EditorContributions {
        navigation = List.copyOf(Objects.requireNonNull(navigation, "navigation"));
        toolPanes = List.copyOf(Objects.requireNonNull(toolPanes, "toolPanes"));
        tabs = List.copyOf(Objects.requireNonNull(tabs, "tabs"));
    }
}

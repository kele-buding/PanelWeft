package org.panelweft.generation.page;

import java.util.Objects;
import java.util.Set;

import org.panelweft.api.AssetQueryService;
import org.panelweft.api.ResourceService;
import org.panelweft.ui.TabProvider;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;
import org.panelweft.ui.WorkspaceTab;

/**
 * Registration surface for the B page editor. The app constructs this provider with its shared
 * services and workbench; B never owns the app shell or the project runtime.
 */
public final class PageTabProvider implements TabProvider {
    private final PageEditService editor;
    private final AssetQueryService queries;
    private final ResourceService resources;
    private final Workbench workbench;

    public PageTabProvider(PageEditService editor, AssetQueryService queries,
                           ResourceService resources, Workbench workbench) {
        this.editor = Objects.requireNonNull(editor, "editor");
        this.queries = Objects.requireNonNull(queries, "queries");
        this.resources = Objects.requireNonNull(resources, "resources");
        this.workbench = Objects.requireNonNull(workbench, "workbench");
    }

    @Override
    public Set<View> views() {
        return Set.of(View.PAGE);
    }

    @Override
    public WorkspaceTab create(org.panelweft.ui.Location target) {
        return new PageTab(target, editor, queries, resources, workbench);
    }
}

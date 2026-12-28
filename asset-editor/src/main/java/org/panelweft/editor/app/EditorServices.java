package org.panelweft.editor.app;

import java.util.Objects;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.DependencyService;
import org.panelweft.api.DraftService;
import org.panelweft.api.EventBus;
import org.panelweft.api.ProjectService;
import org.panelweft.api.ResourceService;
import org.panelweft.api.StructureService;
import org.panelweft.api.TaskManager;
import org.panelweft.api.UpdatePlanService;

/**
 * The public services injected by the app. This is only a constructor argument bundle,
 * not a service locator: every controller still lists the interfaces it actually uses.
 */
public record EditorServices(
        ProjectService projects,
        AssetQueryService queries,
        AssetCommandService commands,
        StructureService structures,
        DraftService drafts,
        ResourceService resources,
        DependencyService dependencies,
        UpdatePlanService plans,
        TaskManager tasks,
        EventBus events) {
    public EditorServices {
        Objects.requireNonNull(projects, "projects");
        Objects.requireNonNull(queries, "queries");
        Objects.requireNonNull(commands, "commands");
        Objects.requireNonNull(structures, "structures");
        Objects.requireNonNull(drafts, "drafts");
        Objects.requireNonNull(resources, "resources");
        Objects.requireNonNull(dependencies, "dependencies");
        Objects.requireNonNull(plans, "plans");
        Objects.requireNonNull(tasks, "tasks");
        Objects.requireNonNull(events, "events");
    }
}

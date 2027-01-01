package org.panelweft.generation.page;

import java.util.Objects;
import java.util.Set;

import org.panelweft.api.AssetQueryService;
import org.panelweft.api.ResourceService;
import org.panelweft.generation.plan.PlanWorkflow;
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
    private final PageTools tools;
    private final PlanWorkflow plans;
    private final long pauseMillis;
    private final long continuousMillis;

    public PageTabProvider(PageEditService editor, AssetQueryService queries,
                           ResourceService resources, Workbench workbench) {
        this(editor, queries, resources, workbench, null, 800, 5000);
    }

    /** Supply the same autosave policy as the other workbench editors. */
    public PageTabProvider(PageEditService editor, AssetQueryService queries,
                           ResourceService resources, Workbench workbench, PageTools tools,
                           long pauseMillis, long continuousMillis) {
        this(editor, queries, resources, workbench, tools, pauseMillis, continuousMillis, null);
    }

    /** Plan routes are isolated from ordinary, potentially dirty page editors. */
    public PageTabProvider(PageEditService editor, AssetQueryService queries,
                           ResourceService resources, Workbench workbench, PageTools tools,
                           long pauseMillis, long continuousMillis, PlanWorkflow plans) {
        this.plans = plans;
        if (plans != null && (tools == null || tools.projects() == null)) {
            throw new IllegalArgumentException("计划换图需要页面命令与项目回执服务");
        }
        if (pauseMillis <= 0 || continuousMillis < pauseMillis) throw new IllegalArgumentException("暂存间隔无效");
        this.tools = tools;
        this.pauseMillis = pauseMillis;
        this.continuousMillis = continuousMillis;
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
        if (target.plan() != null && plans != null) {
            return new PlanPageTab(target, plans, tools, queries, resources, workbench);
        }
        return new PageTab(target, editor, queries, resources, workbench, tools, pauseMillis, continuousMillis,
                plans == null ? null : plans.pageWrites());
    }
}

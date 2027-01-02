package org.panelweft.app;

import java.util.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;
import org.panelweft.generation.page.*;
import org.panelweft.generation.plan.PlanWorkflow;
import org.panelweft.editor.app.AssetEditorModule;
import org.panelweft.editor.ui.contribution.LibraryNavigation;
import org.panelweft.editor.ui.contribution.ProjectToolPaneProvider;

final class EvidenceViews implements TabProvider, NavigationContribution {
    private final ProjectRuntime runtime;
    private final FxWorkbench host;

    static void install(ProjectRuntime runtime, FxWorkbench host) {
        var evidence = new EvidenceViews(runtime, host);
        var module = new AssetEditorModule(runtime.editorServices(host.tasks()), host);
        try {
            var bundle = module.contributions();
            var library = bundle.navigation().stream().filter(n -> LibraryNavigation.KEY.equals(n.key()))
                    .findFirst().orElseThrow();
            var panels = new ArrayList<>(evidence.panels());
            bundle.toolPanes().stream().filter(p -> !ProjectToolPaneProvider.KEY.equals(p.key())).forEach(panels::add);
            var tabs = new ArrayList<TabProvider>(List.of(new StartViews(runtime, host), evidence));
            for (var provider : bundle.tabs()) tabs.add(withoutProjects(provider));
            var navigation = new ArrayList<>(evidence.navigation(library));
            runtime.workspace(host).ifPresent(studio -> {
                studio.plans().useReadyCheck(runtime.plans()::generationReady);
                studio.plans().useFeedbackCheck(runtime.plans()::checkFeedback);
                studio.plans().pageWrites().useHistory(runtime.plans()::replacementProgress);
                studio.plans().pageWrites().useResumeCheck(runtime.plans()::resumeReplacement);
                navigation.replaceAll(entry -> "generation.tasks".equals(entry.key()) ? studio.navigation() : entry);
                panels.add(studio.panel());
                panels.add(panel("generation.layout", View.PAGE, scope -> new PagesPanel(runtime, host, scope)));
                tabs.add(studio);
                tabs.add(evidence.pages(studio.plans()));
                host.bind(studio);
            });
            host.register(navigation, panels, tabs);
            host.onDispose(module::dispose);
        } catch (RuntimeException failure) {
            module.dispose();
            throw failure;
        }
    }

    private PageTabProvider pages(PlanWorkflow plans) {
        var editor = new PageEditService(runtime.queries(), runtime.structures(), runtime.commands(), runtime.drafts());
        var tools = new PageTools(
                new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands()),
                new PageOrderService(runtime.structures(), runtime.drafts()),
                new ExportPreflightService(runtime.queries(), runtime.resources()),
                new ExportService(runtime.platform(), runtime.resources()), runtime.commands(),
                runtime.drafts(), runtime.projects());
        return new PageTabProvider(editor, runtime.queries(), runtime.resources(), host, tools, 800, 5000, plans);
    }

    private static TabProvider withoutProjects(TabProvider provider) {
        var views = EnumSet.noneOf(View.class);
        views.addAll(provider.views());
        views.remove(View.PROJECTS);
        return restrict(provider, Set.copyOf(views));
    }

    List<NavigationContribution> navigation() {
        return navigation(new LibraryNavigation());
    }

    private List<NavigationContribution> navigation(NavigationContribution library) {
        return List.of(library,
                new ProjectEntry("app.graph", "依赖关系", View.TRACE), this,
                new ProjectEntry("app.plan", "更新计划", View.PLAN),
                new ProjectEntry("generation.tasks", "AI 生成", View.TASK),
                new ProjectEntry("generation.pages", "漫画排版", View.PAGE),
                StartViews.navigation().getFirst());
    }

    /** Keep the legacy module bundle signature. Only the application owns project entry. */
    static void install(ProjectRuntime runtime, FxWorkbench host, NavigationContribution projects,
                        NavigationContribution library, NavigationContribution tasks, NavigationContribution pages,
                        NavigationContribution settings, List<ToolPaneProvider> tools, List<TabProvider> providers) {
        var evidence = new EvidenceViews(runtime, host);
        var navigation = List.of(library, new ProjectEntry("app.graph", "依赖关系", View.TRACE),
                evidence, new ProjectEntry("app.plan", "更新计划", View.PLAN),
                tasks, pages, settings);
        var panes = new ArrayList<>(tools);
        panes.removeIf(tool -> ProjectToolPaneProvider.KEY.equals(tool.key()));
        panes.addAll(0, evidence.panels());
        var tabs = new ArrayList<TabProvider>();
        var start = new StartViews(runtime, host);
        tabs.add(evidence);
        tabs.add(restrict(start, Set.of(View.PROJECTS)));
        for (var provider : providers) {
            var filtered = withoutProjects(provider);
            if (!filtered.views().isEmpty()) tabs.add(filtered);
        }
        requireAllViews(tabs);
        host.register(navigation, panes, tabs);
    }

    static TabProvider restrict(TabProvider delegate, Set<View> routes) {
        return new TabProvider() {
            @Override public Set<View> views() { return routes; }
            @Override public WorkspaceTab create(Location target) {
                if (!routes.contains(target.view())) throw new IllegalArgumentException("未注册的视图");
                return delegate.create(target);
            }
        };
    }

    static void requireAllViews(List<TabProvider> providers) {
        var missing = EnumSet.allOf(View.class);
        for (var provider : providers) missing.removeAll(provider.views());
        if (!missing.isEmpty()) throw new IllegalArgumentException("联合装配缺少视图 " + missing);
    }

    private record ProjectEntry(String key, String label, View view) implements NavigationContribution {
        @Override public boolean visible(Optional<Session> session) { return session.isPresent(); }
        @Override public Location destination(Optional<Session> session) { return at(view, session.orElseThrow(), null); }
    }

    EvidenceViews(ProjectRuntime runtime, FxWorkbench host) {
        this.runtime = runtime;
        this.host = host;
    }

    static Location at(View view, Session session, Ref exact) {
        return new Location(view, session, exact == null ? null : exact.asset(), exact, null, null,
                null, null, null, null, null, null);
    }

    @Override public String key() { return "app.impact"; }
    @Override public String label() { return "变更清单"; }
    @Override public boolean visible(Optional<Session> session) { return session.isPresent(); }
    @Override public Location destination(Optional<Session> session) { return at(View.IMPACT, session.orElseThrow(), null); }
    @Override public Set<View> views() { return Set.of(View.TRACE, View.IMPACT, View.HISTORY, View.COMPARE, View.PLAN); }

    @Override public WorkspaceTab create(Location target) {
        return switch (target.view()) {
            case TRACE -> new TraceTab(runtime, host, target);
            case IMPACT -> new ImpactTab(runtime, host, target);
            case HISTORY -> new HistoryTab(runtime, host, target);
            case COMPARE -> new CompareTab(runtime, host, target);
            case PLAN -> new PlanTab(runtime, host, target);
            default -> throw new IllegalArgumentException("Unsupported view");
        };
    }

    static Location plan(Session session, UUID plan, UUID step) {
        return new Location(View.PLAN, session, null, null, null, null, null, null, null, null, plan, step);
    }

    static String kind(Kind kind) {
        return switch (kind) {
            case NOVEL -> "原文";
            case CHAPTER -> "章节";
            case CHARACTER -> "角色";
            case SCENE -> "场景";
            case PROP -> "道具";
            case SCRIPT -> "脚本";
            case SHOT -> "分镜";
            case IMAGE -> "图片";
            case FRAME -> "画格";
            case PAGE -> "页面";
        };
    }

    static String position(String text) {
        if (text.matches("text-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) return "设定文字";
        if (text.matches("shot(-[0-9]+)?")) return "来源分镜";
        return switch (text) {
            case "TOP" -> "上格";
            case "BOTTOM" -> "下格";
            case "FULL" -> "整格";
            default -> text;
        };
    }

    List<ToolPaneProvider> panels() {
        return List.of(
                panel("app.resources", View.LIBRARY, s -> new ResourcesTree(runtime, host, s)),
                panel("app.dependencies", View.TRACE, s -> new DependencyPanel(runtime, host, s)),
                panel("app.changes", View.IMPACT, s -> new ChangesPanel(runtime, host, s)),
                panel("app.plans", View.PLAN, s -> new PlansPanel(runtime, host, s)));
    }

    private static SidePanelProvider panel(String key, View activity,
                                           java.util.function.Function<Session, SidePanelHandle> factory) {
        return new SidePanelProvider() {
            @Override public String key() { return key; }
            @Override public View activity() { return activity; }
            @Override public boolean supports(Location target) { return target.session() != null; }
            @Override public SidePanelHandle create(Location target) { return factory.apply(target.session()); }
        };
    }
}

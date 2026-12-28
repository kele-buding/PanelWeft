package org.panelweft.app;

import java.util.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

final class EvidenceViews implements TabProvider, NavigationContribution {
    private final ProjectRuntime runtime;
    private final FxWorkbench host;

    static void install(ProjectRuntime runtime, FxWorkbench host) {
        var evidence = new EvidenceViews(runtime, host);
        var navigation = new ArrayList<>(StartViews.navigation());
        navigation.add(1, new ProjectEntry("asset-editor.library", "资产库", View.LIBRARY));
        navigation.add(2, evidence);
        navigation.add(3, new ProjectEntry("app.plan", "更新计划", View.PLAN));
        navigation.add(4, new ProjectEntry("generation.tasks", "AI 生成", View.TASK));
        navigation.add(5, new ProjectEntry("generation.pages", "漫画排版", View.PAGE));
        host.register(navigation, List.of(evidence.picker()),
                List.of(new StartViews(runtime, host), evidence));
    }

    /** Keep the legacy module bundle signature. Only the application owns project entry. */
    static void install(ProjectRuntime runtime, FxWorkbench host, NavigationContribution projects,
                        NavigationContribution library, NavigationContribution tasks, NavigationContribution pages,
                        NavigationContribution settings, List<ToolPaneProvider> tools, List<TabProvider> providers) {
        var evidence = new EvidenceViews(runtime, host);
        var navigation = List.of(library, evidence, new ProjectEntry("app.plan", "更新计划", View.PLAN),
                tasks, pages, settings);
        var panes = new ArrayList<>(tools);
        panes.addFirst(evidence.picker());
        var tabs = new ArrayList<TabProvider>();
        var start = new StartViews(runtime, host);
        tabs.add(evidence);
        tabs.add(restrict(start, Set.of(View.PROJECTS)));
        for (var provider : providers) {
            var views = EnumSet.noneOf(View.class);
            views.addAll(provider.views());
            views.remove(View.PROJECTS);
            if (!views.isEmpty()) tabs.add(restrict(provider, Set.copyOf(views)));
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
        return switch (text) {
            case "TOP" -> "上格";
            case "BOTTOM" -> "下格";
            case "FULL" -> "整格";
            default -> text;
        };
    }

    ToolPaneProvider picker() {
        return new ToolPaneProvider() {
            @Override public String key() { return "app.resources"; }
            @Override public boolean supports(Location target) { return target.session() != null; }
            @Override public PaneHandle create(Location target) {
                return new ResourcesTree(runtime, host, target.session(), target.exact());
            }
        };
    }
}

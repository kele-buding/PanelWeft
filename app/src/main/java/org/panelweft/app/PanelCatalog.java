package org.panelweft.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.panelweft.api.Session;
import org.panelweft.ui.*;

/** Resolve navigation once per session. Merely discovering an activity never opens its destination. */
record PanelCatalog(String id, String label, String title, Icon icon, Location destination,
                    SidePanelProvider provider, List<ToolPaneProvider> tools, boolean link) {
    boolean enabled() { return provider != null || link || !tools.isEmpty(); }

    static List<PanelCatalog> resolve(ViewRegistry registry, Session session) {
        var result = new ArrayList<PanelCatalog>();
        var scope = Optional.of(session);
        record Entry(NavigationContribution source, Location target) {}
        var entries = new ArrayList<>(registry.entries().stream().filter(e -> e.visible(scope))
                .map(e -> new Entry(e, e.destination(scope)))
                .filter(e -> session.equals(e.target().session())).toList());
        record Slot(String id, String label, String title, Icon icon, View view) {}
        var slots = List.of(new Slot("library", "资产库", "资产库", Icon.FOLDER, View.LIBRARY),
                new Slot("graph", "依赖", "依赖关系", Icon.GRAPH, View.TRACE),
                new Slot("impact", "变更", "变更管理", Icon.REVIEW, View.IMPACT),
                new Slot("plan", "计划", "更新计划", Icon.PLAN, View.PLAN),
                new Slot("generate", "AI 生成", "AI 生成", Icon.GENERATE, View.TASK),
                new Slot("page", "排版", "漫画排版", Icon.PAGE, View.PAGE));
        for (var slot : slots) {
            var entry = entries.stream().filter(e -> {
                var view = e.target().view();
                return view == slot.view() || slot.view() == View.TASK && view == View.GENERATE;
            }).findFirst().orElse(null);
            entries.remove(entry);
            var target = entry == null ? EvidenceViews.at(slot.view(), session, null) : entry.target();
            result.add(resolve(registry, slot.id(), slot.label(), slot.title(), slot.icon(), target, entry != null));
        }
        for (var entry : entries) {
            var at = entry.target();
            if (at.view() == View.PROJECTS || at.view() == View.SETTINGS) continue;
            result.add(resolve(registry, "extra-" + entry.source().key(), entry.source().label(), entry.source().label(),
                    FxWorkbench.icon(at.view()), at, true));
        }
        return List.copyOf(result);
    }

    private static PanelCatalog resolve(ViewRegistry registry, String id, String label, String title,
                                        Icon icon, Location target, boolean hasEntry) {
        if (!hasEntry) return new PanelCatalog(id, label, title, icon, target, null, List.of(), false);
        var panel = registry.panel(target.view());
        if (panel != null && !panel.supports(target)) panel = null;
        // Also host unmodified module tools that support the navigation destination itself.
        var legacy = registry.panes().stream().filter(p -> !(p instanceof SidePanelProvider))
                .filter(p -> p.supports(target)).toList();
        boolean link = registry.provider(target.view()) != null
                && (panel == null || target.view() == View.LIBRARY);
        return new PanelCatalog(id, label, title, icon, target, panel, legacy, link);
    }
}

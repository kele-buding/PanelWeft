package org.panelweft.app;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.panelweft.generation.page.PageTab;
import org.panelweft.ui.Location;
import org.panelweft.ui.NavigationContribution;
import org.panelweft.ui.SidePanelProvider;
import org.panelweft.ui.TabProvider;
import org.panelweft.ui.ToolPaneProvider;
import org.panelweft.ui.View;
import org.panelweft.ui.WorkspaceTab;

/** Validates the complete contribution set before installing any of its routes. */
final class ViewRegistry {
    private List<NavigationContribution> entries = List.of();
    private List<ToolPaneProvider> panes = List.of();
    private Map<View, SidePanelProvider> activities = Map.of();
    private Map<View, TabProvider> routes;

    void register(List<NavigationContribution> navigation, List<ToolPaneProvider> tools,
                  List<TabProvider> tabs) {
        if (routes != null) {
            throw new IllegalStateException("工作台已注册");
        }
        var keys = new HashSet<String>();
        var providers = new EnumMap<View, TabProvider>(View.class);
        var newEntries = List.copyOf(navigation);
        var newPanes = List.copyOf(tools);
        newEntries.forEach(e -> checkKey(keys, e.key()));
        var panels = new EnumMap<View, SidePanelProvider>(View.class);
        for (var pane : newPanes) {
            checkKey(keys, pane.key());
            if (pane instanceof SidePanelProvider panel && panels.putIfAbsent(panel.activity(), panel) != null) {
                throw new IllegalArgumentException("重复的工具面板 " + panel.activity());
            }
        }
        for (var provider : tabs) {
            for (var view : provider.views()) {
                if (providers.putIfAbsent(view, provider) != null) {
                    throw new IllegalArgumentException("重复的工作区视图 " + view);
                }
            }
        }
        entries = newEntries;
        panes = newPanes;
        activities = Map.copyOf(panels);
        routes = Map.copyOf(providers);
    }

    private static void checkKey(Set<String> keys, String key) {
        if (key == null || key.isBlank() || !keys.add(key)) {
            throw new IllegalArgumentException("工作台扩展标识为空或重复");
        }
    }

    List<NavigationContribution> entries() {
        return entries;
    }

    List<ToolPaneProvider> panes() {
        return panes;
    }

    SidePanelProvider panel(View activity) { return activities.get(activity); }

    TabProvider provider(View view) {
        return routes.get(view);
    }

    // A second slot or reference on the same version only moves focus.
    static Location identity(Location target) {
        var asset = target.exact() == null ? target.asset() : target.exact().asset();
        if (target.view() == View.LIBRARY) return EvidenceViews.at(View.LIBRARY, target.session(), null);
        // RouteChecks has already verified any supplied plan and attempt. The task owns that
        // binding, so entering the same review from the task browser must keep unsaved fields.
        if (target.task() != null && (target.view() == View.TASK || target.view() == View.CANDIDATE)) {
            return new Location(target.view(), target.session(), null, null, null, null, null, null,
                    target.task(), target.candidate(), null, null);
        }
        if (editing(target)) {
            // Binding a new draft moves its editor onto the asset key. Steps are focus context only.
            return new Location(target.view(), target.session(), asset, null, null,
                    asset == null ? target.draft() : null, null, null, null, null, null, null);
        }
        return new Location(target.view(), target.session(), asset, target.exact(),
                target.compareWith(), target.draft(), null, null, target.task(),
                target.candidate(), target.plan(), target.view() == View.PLAN ? null : target.step());
    }

    static boolean sameTab(WorkspaceTab existing, Location target) {
        if (existing instanceof PageTab page && page.discarded()) return false;
        if (existing instanceof PageTab page && target.view() == View.PAGE && target.plan() == null
                && target.draft() == null && target.exact() == null) {
            return target.session().equals(page.location().session()) && page.acceptsLiveLink(target.asset());
        }
        return sameTab(existing.location(), target);
    }

    static boolean sameTab(Location current, Location target) {
        if (current.draft() != null && target.draft() != null && !current.draft().equals(target.draft())) return false;
        // A restored off-current draft may publish its pinned base only once the form has loaded.
        if (current.view() == View.PAGE && target.view() == View.PAGE && current.plan() == null && target.plan() == null
                && current.draft() != null && current.draft().equals(target.draft())
                && current.session().equals(target.session())) {
            return (current.asset() == null || target.asset() == null || current.asset().equals(target.asset()))
                    && (current.exact() == null || target.exact() == null || current.exact().equals(target.exact()));
        }
        if (current.task() != null && current.plan() != null && target.plan() != null
                && (!current.plan().equals(target.plan()) || !java.util.Objects.equals(current.step(), target.step()))) return false;
        if (identity(current).equals(identity(target))) return true;
        return editing(current) && editing(target) && current.view() == target.view()
                && current.session().equals(target.session()) && current.draft() != null
                && current.draft().equals(target.draft()) && (current.asset() == null || target.asset() == null);
    }

    private static boolean editing(Location target) {
        return target.exact() == null && (target.view() == View.EDIT
                || target.view() == View.PAGE && target.plan() == null);
    }
}

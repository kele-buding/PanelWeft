package org.panelweft.app;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.scene.control.Tab;
import org.panelweft.api.*;
import org.panelweft.ui.*;

/** A per-project allowlist of read-only entry points. No command, session or module state is serialized. */
record WorkspaceHistory(List<Entry> tabs, int active, int skipped, UiPreferences panes,
                        String panel, List<Ref> recent, boolean blank) {
    record Entry(Location location, boolean graph) {}
    private static final int LIMIT = 200;
    private static final Set<View> SAFE = Set.of(View.PROJECTS, View.LIBRARY, View.HISTORY, View.COMPARE,
            View.TRACE, View.IMPACT, View.PLAN, View.SETTINGS);

    static Path file(Path home, ProjectId project) {
        return home.resolve("workspaces").resolve(project.value() + ".properties");
    }

    static Properties capture(FxWorkbench host, Session scope) {
        var data = host.panes().preferences(host.themes().current()).properties();
        var pane = host.tabs();
        var entries = new ArrayList<Entry>();
        int active = -1;
        for (var tab : pane.getTabs()) {
            var page = (WorkspaceTab) tab.getUserData();
            var at = switch (page) {
                case HistoryTab history -> history.resumeAt();
                case PlanTab plan -> plan.resumeAt();
                default -> page.location();
            };
            if (!SAFE.contains(at.view()) || at.session() != null && !scope.equals(at.session())) continue;
            if (pane.getSelectionModel().getSelectedItem() == tab) active = entries.size();
            entries.add(new Entry(at, page instanceof GraphTab));
        }
        if (pane.getTabs().isEmpty()) data.setProperty("blank", "true");
        encodePanels(data, host.currentPanel(), host.recentGraphs());
        encode(data, scope.project(), entries, active);
        return data;
    }

    static void encodePanels(Properties data, String id, List<Ref> recent) {
        if (id != null) data.setProperty("panel", id);
        int index = 0;
        for (var ref : recent) {
            var key = "recent." + index++ + ".";
            data.setProperty(key + "asset", ref.asset().value().toString());
            data.setProperty(key + "version", ref.version().value().toString());
            if (index == RecentGraphs.LIMIT) break;
        }
    }

    private static List<Ref> recent(Properties data) {
        var refs = new LinkedHashSet<Ref>();
        for (int i = 0; i < RecentGraphs.LIMIT; i++) {
            String key = "recent." + i + ".";
            try {
                UUID asset = uuid(data, key + "asset"), version = uuid(data, key + "version");
                if (asset != null && version != null) refs.add(new Ref(new AssetId(asset), new VersionId(version)));
            } catch (IllegalArgumentException invalid) {
                // Isolate an invalid recent item from the usable editor routes.
            }
        }
        return List.copyOf(refs);
    }

    static void encode(Properties data, ProjectId project, List<Entry> entries, int active) {
        data.setProperty("project", project.value().toString());
        data.setProperty("active", String.valueOf(active));
        data.setProperty("count", String.valueOf(entries.size()));
        for (int i = 0; i < entries.size(); i++) {
            String key = i + ".";
            var entry = entries.get(i);
            Location at = entry.location();
            data.setProperty(key + "view", entry.graph() ? "GRAPH" : at.view().name());
            AssetId asset = at.exact() == null ? at.asset() : at.exact().asset();
            if (asset != null) data.setProperty(key + "asset", asset.value().toString());
            if (at.exact() != null) data.setProperty(key + "version", at.exact().version().value().toString());
            if (at.compareWith() != null) data.setProperty(key + "other", at.compareWith().version().value().toString());
            if (at.plan() != null) data.setProperty(key + "plan", at.plan().toString());
            if (at.step() != null) data.setProperty(key + "step", at.step().toString());
            if (at.position() != null) data.setProperty(key + "slot", at.position().name());
            if (at.linkPosition() != null) data.setProperty(key + "link", at.linkPosition());
        }
    }

    private static UUID uuid(Properties data, String key) {
        return data.containsKey(key) ? UUID.fromString(data.getProperty(key)) : null;
    }

    private static Entry entry(Properties p, String k, Session scope) {
        String name = p.getProperty(k + "view", "");
        boolean graph = name.equals("GRAPH");
        var view = graph ? View.TRACE : View.valueOf(name);
        if (!SAFE.contains(view)) throw new IllegalArgumentException();
        UUID id = uuid(p, k + "asset"), version = uuid(p, k + "version"), other = uuid(p, k + "other");
        UUID plan = uuid(p, k + "plan"), step = uuid(p, k + "step");
        var slot = p.containsKey(k + "slot") ? Position.valueOf(p.getProperty(k + "slot")) : null;
        String link = p.getProperty(k + "link");
        if (version != null && id == null || (view == View.COMPARE) != (other != null)
                || view != View.PLAN && plan != null || step != null && plan == null
                || (view == View.HISTORY || view == View.TRACE || view == View.COMPARE) && version == null
                || id != null && !Set.of(View.LIBRARY, View.HISTORY, View.TRACE, View.COMPARE, View.IMPACT).contains(view)
                || id != null && version == null || (slot != null || link != null) && version == null) {
            throw new IllegalArgumentException();
        }
        var asset = id == null ? null : new AssetId(id);
        Ref exact = version == null ? null : new Ref(asset, new VersionId(version));
        Ref compare = other == null ? null : new Ref(asset, new VersionId(other));
        return new Entry(new Location(view, view == View.SETTINGS ? null : scope, asset, exact, compare,
                null, slot, link, null, null, plan, step), graph);
    }

    static WorkspaceHistory decode(Properties data, Session scope) {
        List<Entry> tabs = new ArrayList<>();
        if (data.isEmpty()) return new WorkspaceHistory(List.of(), -1, 0, null, "library", List.of(), false);
        int index = -1, skipped = 0;
        try {
            if (!scope.project().value().equals(uuid(data, "project"))) throw new IllegalArgumentException();
            int active = Integer.parseInt(data.getProperty("active", "-1"));
            int count = Integer.parseInt(data.getProperty("count", "-1"));
            if (count < 0) throw new IllegalArgumentException();
            skipped = Math.max(0, count - LIMIT);
            for (int i = 0; i < Math.min(LIMIT, count); i++) {
                try {
                    var next = entry(data, i + ".", scope);
                    if (i == active) index = tabs.size();
                    tabs.add(next);
                } catch (IllegalArgumentException invalidRoute) {
                    skipped++;
                }
            }
        } catch (IllegalArgumentException corrupt) {
            return new WorkspaceHistory(List.of(), -1, 1, null, "library", List.of(), false);
        }
        return new WorkspaceHistory(List.copyOf(tabs), index, skipped, UiPreferences.from(data),
                data.getProperty("panel", "library"), recent(data),
                tabs.isEmpty() && skipped == 0 && Boolean.parseBoolean(data.getProperty("blank")));
    }

    /** Route checks are sequential because a newer user choice supersedes an in-flight workbench route. */
    CompletionStage<Integer> restore(FxWorkbench host, Session scope) {
        var restored = new HashMap<Integer, Tab>();
        CompletionStage<Void> tail = CompletableFuture.completedFuture(null);
        for (int i = 0; i < tabs.size(); i++) {
            int index = i;
            var entry = tabs.get(i);
            tail = tail.thenComposeAsync(ignored -> {
                var target = entry.location();
                var call = entry.graph() ? host.openGraph(target) : host.open(target);
                return call.thenAcceptAsync(result -> {
                    if (result.status() == Status.OK) restored.put(index, host.tabs().getSelectionModel().getSelectedItem());
                }, Platform::runLater);
            }, Platform::runLater).exceptionally(error -> null);
        }
        return tail.thenComposeAsync(ignored -> {
            int missed = skipped + tabs.size() - restored.size();
            if (restored.isEmpty() && !blank) {
                return host.open(StartViews.overview(scope)).thenApply(result -> {
                    if (result.status() != Status.OK) throw new IllegalStateException("概览不可用");
                    return missed;
                });
            }
            if (restored.containsKey(active)) {
                host.tabs().getSelectionModel().select(restored.get(active));
            }
            return CompletableFuture.completedFuture(missed);
        }, Platform::runLater).thenComposeAsync(missed -> {
            if (panes == null) return CompletableFuture.completedFuture(missed);
            // Opening the tabs above is replay, not a new sequence of user visits.
            return host.restorePanels(scope, panel, panes, recent).thenApply(done -> missed);
        }, Platform::runLater);
    }
}

package org.panelweft.app;

import java.util.*;
import java.util.function.Consumer;
import javafx.scene.Node;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.panelweft.api.Session;
import org.panelweft.ui.*;

/** One lazily materialized panel per activity, owned by exactly one project session. */
final class SidePanels implements AutoCloseable {
    private final Session session;
    private final WorkspacePanes panes;
    private final Consumer<Location> open;
    private final Map<String, PanelCatalog> catalog = new LinkedHashMap<>();
    private final Map<String, Mounted> cache = new HashMap<>();
    private final List<PaneHandle> contextual = new ArrayList<>();
    private Location context;
    private String current;
    private Mounted visible;

    private record Mounted(VBox body, SidePanelHandle primary, List<PaneHandle> handles) {
        void close() { handles.forEach(PaneHandle::close); }
    }

    SidePanels(Session session, ViewRegistry registry, ActivityBar bar, WorkspacePanes panes, Consumer<Location> open) {
        this.session = session;
        this.panes = panes;
        this.open = open;
        for (var item : PanelCatalog.resolve(registry, session)) {
            bar.add(item.id(), item.label(), item.icon(), item.title(), item.enabled() ? () -> toggle(item.id()) : null);
            if (item.enabled()) catalog.put(item.id(), item);
        }
        current = catalog.keySet().stream().findFirst().orElse(null);
    }

    String current() { return current; }
    boolean available() { return current != null; }

    void toggle(String id) {
        if (panes.leftShown() && Objects.equals(current, id)) panes.left(false);
        else show(id);
    }

    void show(String id) {
        if (!catalog.containsKey(id)) return;
        current = id;
        panes.revealTools();
    }

    void restore(String id, UiPreferences layout) {
        current = catalog.containsKey(id) ? id : catalog.keySet().stream().findFirst().orElse(null);
        panes.restore(layout);
    }

    ResourcesTree library() {
        show("library");
        return visible != null && visible.primary() instanceof ResourcesTree tree ? tree : null;
    }

    /** Also runs for adaptive collapse. Switching activities never touches a tab or a graph. */
    void sync() {
        var next = current == null || !panes.leftShown() ? null : cache.computeIfAbsent(current, this::build);
        if (visible == next) return;
        if (visible != null && visible.primary() != null) visible.primary().deactivate();
        visible = next;
        if (next == null) return;
        panes.tools.getChildren().setAll(next.body());
        if (next.primary() != null) {
            next.primary().context(context);
            next.primary().activate();
        }
    }

    void context(Location at) {
        context = at != null && session.equals(at.session()) ? at : null;
        if (visible != null && visible.primary() != null) visible.primary().context(context);
    }

    /** Existing tab-specific contributions stay reachable in the inspector, independently of activity. */
    Node inspect(ViewRegistry registry, Location at, Node inspector) {
        releaseContextual();
        if (at == null || !session.equals(at.session()) || at.view() == View.PROJECTS) return inspector;
        for (var tool : registry.panes()) {
            if (tool instanceof SidePanelProvider || catalog.values().stream().anyMatch(p -> p.tools().contains(tool))) continue;
            if (tool.supports(at)) contextual.add(tool.create(at));
        }
        if (contextual.isEmpty()) return inspector;
        var box = new VBox();
        if (inspector != null) {
            box.getChildren().add(inspector);
            VBox.setVgrow(inspector, Priority.ALWAYS);
        }
        contextual.forEach(h -> box.getChildren().add(h.node()));
        return box;
    }

    private void releaseContextual() {
        contextual.forEach(PaneHandle::close);
        contextual.clear();
    }

    private Mounted build(String id) {
        var item = catalog.get(id);
        var body = new VBox();
        body.setId("side-" + id);
        body.setMinSize(0, 0);
        VBox.setVgrow(body, Priority.ALWAYS);
        var heading = Ui.label(item.title(), "side-title");
        var header = Ui.row(2, heading, Ui.spacer());
        header.getStyleClass().add("side-header");
        body.getChildren().add(header);
        var handles = new ArrayList<PaneHandle>();
        SidePanelHandle primary = null;
        try {
            if (item.provider() != null) {
                primary = item.provider().create(item.destination());
                handles.add(primary);
                header.getChildren().addAll(primary.actions());
                var content = primary.node();
                VBox.setVgrow(content, Priority.ALWAYS);
                body.getChildren().add(content);
            }
            if (item.link()) {
                var link = Ui.button(item.destination().view() == View.LIBRARY ? "资产管理" : "打开" + item.title(), item.icon(), () -> open.accept(item.destination()));
                link.getStyleClass().add("side-row");
                link.setMaxWidth(Double.MAX_VALUE);
                body.getChildren().add(link);
            }
            for (var tool : item.tools()) {
                var handle = tool.create(item.destination());
                handles.add(handle);
                body.getChildren().add(handle.node());
            }
            return new Mounted(body, primary, handles);
        } catch (RuntimeException unavailable) {
            handles.forEach(PaneHandle::close);
            body.getChildren().setAll(heading, Ui.label("面板暂时不可用", "error"));
            return new Mounted(body, null, List.of());
        }
    }

    @Override public void close() {
        if (visible != null && visible.primary() != null) visible.primary().deactivate();
        visible = null;
        releaseContextual();
        cache.values().forEach(Mounted::close);
        cache.clear();
        panes.tools.getChildren().clear();
        context = null;
    }
}

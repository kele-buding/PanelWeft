package org.panelweft.app;

import java.nio.file.*;
import java.util.*;
import javafx.application.Platform;
import org.panelweft.api.*;
import org.panelweft.ui.View;

import static org.panelweft.app.EvidenceProbe.*;

/** Run against the packaged application dependencies on a real display or Xvfb. */
public final class GraphProbe {
    private final ProjectRuntime runtime;
    private final EvidenceProbe window;

    private GraphProbe(ProjectRuntime runtime) throws Exception {
        this.runtime = runtime;
        window = fx(() -> new EvidenceProbe(runtime));
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private GraphTab graph(Ref center, Issue issue) throws Exception {
        var tab = fx(() -> {
            window.host.graph(center, issue);
            return (GraphTab) window.active();
        });
        until(tab::ready);
        return tab;
    }

    private void configure(GraphTab tab, int direction, int depth, int limit) throws Exception {
        fx(() -> { tab.configure(direction, depth, limit); return null; });
        until(tab::ready);
    }

    private void click(GraphTab tab, Ref ref) throws Exception {
        fx(() -> {
            var point = tab.geometry.positions().get(ref);
            var canvas = tab.canvas;
            canvas.click(canvas.screenX(point.x() + 12), canvas.screenY(point.y() + 12), false);
            check(tab.selected.equals(ref), "Version selection");
            return null;
        });
    }

    private void showcase(DemoProject story, Path out) throws Exception {
        var session = story.session();
        var all = ok(runtime.dependencies().impacts(new Window(new Query(session, UUID.randomUUID()), 0, 100, null), null));
        var issues = all.items().stream().flatMap(item -> item.causes().stream()).toList();
        var issue = issues.stream().filter(i -> i.id().equals(story.issue())).findFirst().orElseThrow();
        var disabled = issues.stream().filter(i -> i.kind() == IssueKind.DISABLED).findFirst().orElseThrow();
        window.open(EvidenceViews.at(View.TRACE, session, story.page()));
        var frame = graph(story.frame(), null);
        configure(frame, 0, 2, 100);
        window.capture(out.resolve("overview.png"));
        var page = graph(story.page(), null);
        check(fx(() -> page.scene.nodes().get(story.role()) != null), "Missing old version");
        window.capture(out.resolve("convergence.png"));
        int count = fx(() -> window.tabs().getTabs().size());
        window.open(EvidenceViews.at(View.IMPACT, session, null));
        var marked = graph(story.page(), issue);
        check(marked == page && count + 1 == fx(() -> window.tabs().getTabs().size()), "Duplicate diagram");
        check(fx(() -> page.marked.size() == 4 && page.scene.edges().containsAll(page.marked)), "Incomplete diamond");
        window.capture(out.resolve("highlight.png"));
        click(page, story.role());
        window.capture(out.resolve("detail.png"));
        var offline = graph(disabled.output(), disabled);
        check(fx(() -> !offline.scene.nodes().get(disabled.actual()).caption().active()), "Disabled link");
        click(offline, disabled.actual());
        window.capture(out.resolve("disabled.png"));
        fx(() -> {
            var point = offline.geometry.positions().get(disabled.actual());
            var canvas = offline.canvas;
            canvas.click(canvas.screenX(point.x() + 12), canvas.screenY(point.y() + 12), true);
            check(window.active() == offline && window.host.root().lookupAll(".label").stream()
                    .anyMatch(n -> n instanceof javafx.scene.control.Label label
                            && label.getText() != null && label.getText().contains("对应编辑器尚未接入")),
                    "Unavailable editor must keep the selected diagram and provide feedback");
            return null;
        });
        var selected = graph(story.page(), null);
        configure(selected, 1, 1, 100);
        check(fx(() -> selected.scene.nodes().size()) == 3, "Depth one");
        click(selected, story.frame());
        fx(() -> { selected.expand(); return null; });
        until(selected::ready);
        check(fx(() -> selected.scene.nodes().size()) > 3, "Expansion");
        fx(() -> { selected.collapse(); return null; });
        until(selected::ready);
        check(fx(() -> selected.scene.nodes().size()) == 3, "Collapse");
        var after = ok(runtime.dependencies().impacts(new Window(all.query(), 0, 100, null), null));
        check(all.equals(after), "Graph changed the review history");
        check(ok(runtime.pending(runtime.session())).isEmpty(), "Graph created journal entries");
        ok(runtime.close(session));
        until(() -> window.tabs().getTabs().isEmpty());
        check(fx(() -> selected.scene == null && selected.geometry == null), "Graph not released");
        System.out.println("Read-only, selection, drill-down, two paths, collapse, tab reuse and disposal passed");
    }

    private void measure(Path base, int size) throws Exception {
        var center = GraphSample.seed(runtime, base.resolve("network-" + size), size);
        Session session = runtime.session().orElseThrow();
        var tab = graph(center, null);
        check(fx(() -> tab.scene.nodes().size() <= 100), "Unbounded opening view");
        configure(tab, 2, 3, size);
        check(fx(() -> tab.scene.nodes().size() == size && tab.scene.edges().size() == size - 1
                && !tab.scene.truncated()), "Unexpected network size");
        var leaf = fx(() -> tab.scene.edges().getLast().output());
        click(tab, leaf);
        fx(() -> {
            long start = System.nanoTime();
            var canvas = tab.canvas;
            canvas.center(leaf);
            double before = canvas.scale();
            canvas.zoomAt(1.25, 180, 200);
            check(canvas.scale() > before, "Zoom");
            double x = canvas.screenX(0);
            canvas.pan(60, -30);
            check(Math.abs(canvas.screenX(0) - x - 60) < .1, "Pan");
            canvas.fit();
            System.out.printf(Locale.ROOT, "nodes=%d edges=%d queryMs=%.3f layoutMs=%.3f fourCanvasCallsMs=%.3f%n",
                    size, tab.scene.edges().size(), tab.queryNanos / 1e6, tab.layoutNanos / 1e6,
                    (System.nanoTime() - start) / 1e6);
            tab.refresh();
            return null;
        });
        ok(runtime.close(session));
        until(() -> window.tabs().getTabs().isEmpty());
    }

    public static void main(String[] args) throws Exception {
        var base = Files.createTempDirectory("panelweft-graph-");
        var out = Files.createDirectories(Path.of(args[0]));
        Platform.startup(() -> {});
        try (var runtime = new ProjectRuntime(base.resolve("catalog"), List.of())) {
            var story = DemoProject.seed(runtime, base.resolve("潮汐邮局"));
            var probe = new GraphProbe(runtime);
            try {
                probe.showcase(story, out);
                for (int size : List.of(10, 100, 500)) probe.measure(base, size);
            } finally { probe.window.close(); }
        } finally { Platform.exit(); }
    }
}

package org.panelweft.app;

import java.nio.file.*;
import java.util.*;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.control.Tab;
import javafx.scene.paint.Color;
import org.panelweft.api.*;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.ui.Theme;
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
        until(() -> tab.ready() && tab.canvas.previewsReady());
        return tab;
    }

    private void configure(GraphTab tab, int direction, int depth, int limit) throws Exception {
        fx(() -> { tab.configure(direction, depth, limit); return null; });
        until(() -> tab.ready() && tab.canvas.previewsReady());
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
        check(fx(() -> page.canvas.loadedImages() == 3 && page.canvas.previewNanos() > 0),
                "Both original frames and the real page preview must load");
        System.out.printf(Locale.ROOT, "pageVisibleThumbnails=3 requestToCanvasCommandsMs=%.3f%n",
                fx(page.canvas::previewNanos) / 1e6);
        window.capture(out.resolve("convergence.png"));
        int count = fx(() -> window.tabs().getTabs().size());
        window.open(EvidenceViews.at(View.IMPACT, session, null));
        var marked = graph(story.page(), issue);
        check(marked == page && count + 1 == fx(() -> window.tabs().getTabs().size()), "Duplicate diagram");
        check(fx(() -> page.marked.size() == 4 && page.scene.edges().containsAll(page.marked)), "Incomplete diamond");
        window.capture(out.resolve("highlight.png"));
        verifyThemes(page);
        click(page, story.role());
        window.capture(out.resolve("detail.png"));
        var offline = graph(disabled.output(), disabled);
        check(fx(() -> !offline.scene.nodes().get(disabled.actual()).caption().active()), "Disabled link");
        click(offline, disabled.actual());
        window.capture(out.resolve("disabled.png"));
        // A missing exact version must keep the diagram and provide actionable feedback.
        var original = disabled.actual();
        fx(() -> {
            offline.open(View.EDIT, new Ref(original.asset(), new VersionId(UUID.randomUUID())));
            return null;
        });
        until(() -> window.active() == offline && window.host.root().lookupAll(".label").stream()
                .anyMatch(n -> n instanceof javafx.scene.control.Label label
                        && Feedback.describe(Code.VERSION_MISSING).equals(label.getText())));
        fx(() -> {
            var point = offline.geometry.positions().get(original);
            var canvas = offline.canvas;
            canvas.click(canvas.screenX(point.x() + 12), canvas.screenY(point.y() + 12), true);
            return null;
        });
        until(() -> window.tabs().getSelectionModel().getSelectedItem().getUserData() instanceof EditTab tab
                && tab.ready() && original.equals(tab.baseRef()));
        check(fx(() -> offline.selected.equals(original) && window.tabs().getTabs().stream()
                .anyMatch(tab -> tab.getUserData() == offline)), "Editor replaced the diagram");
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
        reopen(story.page());
        var after = ok(runtime.dependencies().impacts(new Window(all.query(), 0, 100, null), null));
        check(all.equals(after), "Graph changed the review history");
        check(ok(runtime.pending(runtime.session())).isEmpty(), "Graph created journal entries");
        ok(runtime.close(session));
        until(() -> window.tabs().getTabs().isEmpty());
        check(fx(() -> selected.scene == null && selected.geometry == null), "Graph not released");
        System.out.println("Read-only, selection, drill-down, two paths, collapse, tab reuse and disposal passed");
    }

    private static boolean same(Color actual, Color expected) {
        return Math.abs(actual.getRed() - expected.getRed()) < .02
                && Math.abs(actual.getGreen() - expected.getGreen()) < .02
                && Math.abs(actual.getBlue() - expected.getBlue()) < .02;
    }

    private void verifyThemes(GraphTab tab) throws Exception {
        fx(() -> {
            var themes = window.host.themes();
            var initial = themes.current();
            var geometry = tab.geometry;
            var selected = tab.selected;
            var canvas = tab.canvas;
            canvas.dots(false);
            try {
                for (var theme : List.of(initial == Theme.DARK ? Theme.LIGHT : Theme.DARK, initial)) {
                    long start = System.nanoTime();
                    themes.set(theme);
                    var shot = canvas.snapshot(null, null);
                    long elapsed = System.nanoTime() - start;
                    check(same(shot.getPixelReader().getColor(3, 3), theme.canvas), "Stale Canvas palette");
                    check(tab.geometry == geometry && selected.equals(tab.selected), "Theme changed graph selection");
                    check(canvas.loadedImages() == 3, "Theme invalidated visible thumbnails");
                    System.out.printf(Locale.ROOT, "theme=%s switchAndCanvasSnapshotMs=%.3f%n", theme, elapsed / 1e6);
                }
            } finally {
                themes.set(initial);
                canvas.dots(true);
            }
            return null;
        });
    }

    private void reopen(Ref page) throws Exception {
        long start = System.nanoTime();
        for (int i = 0; i < 3; i++) {
            var diagram = graph(page, null);
            fx(() -> {
                var tab = window.tabs().getSelectionModel().getSelectedItem();
                check(tab.getUserData() == diagram && diagram.canvas.loadedImages() > 0, "Missing reopened diagram");
                tab.getOnCloseRequest().handle(new Event(tab, tab, Tab.TAB_CLOSE_REQUEST_EVENT));
                return null;
            });
            until(() -> window.tabs().getTabs().stream().noneMatch(tab -> tab.getUserData() == diagram));
            check(fx(() -> diagram.scene == null && diagram.geometry == null && diagram.canvas.retainedPreviews() == 0),
                    "Closed diagram retained content");
        }
        System.out.printf(Locale.ROOT, "graphOpenCloseCycles=3 elapsedWithUiPollingMs=%.3f%n",
                (System.nanoTime() - start) / 1e6);
    }

    private void continuousInteraction(GraphTab tab, int size) throws Exception {
        var canvas = tab.canvas;
        var selected = fx(() -> tab.selected);
        double beforeX = fx(() -> canvas.screenX(0)), beforeY = fx(() -> canvas.screenY(0));
        double scale = fx(canvas::scale);
        long dispatch = 0, slowest = 0;
        for (int i = 0; i < 24; i++) {
            boolean forward = (i % 2) == 0;
            long elapsed = fx(() -> {
                long start = System.nanoTime();
                if (forward) {
                    canvas.zoomAt(1.08, 140, 110);
                    canvas.pan(12, -6);
                } else {
                    canvas.pan(-12, 6);
                    canvas.zoomAt(1 / 1.08, 140, 110);
                }
                return System.nanoTime() - start;
            });
            dispatch += elapsed;
            slowest = Math.max(slowest, elapsed);
        }
        check(fx(() -> Math.abs(canvas.screenX(0) - beforeX) < .01
                && Math.abs(canvas.screenY(0) - beforeY) < .01 && Math.abs(canvas.scale() - scale) < 1e-6
                && tab.selected.equals(selected)), "Pan/zoom drifted or changed selection");
        System.out.printf(Locale.ROOT, "nodes=%d zoomPanPairs=24 meanFxDispatchMs=%.3f maxFxDispatchMs=%.3f%n",
                size, dispatch / 24e6, slowest / 1e6);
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
        continuousInteraction(tab, size);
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
        Platform.startup(() -> Platform.setImplicitExit(false));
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

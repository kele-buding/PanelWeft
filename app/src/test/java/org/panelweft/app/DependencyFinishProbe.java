package org.panelweft.app;

import java.nio.file.Path;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.stage.Stage;
import org.panelweft.api.OperationId;
import org.panelweft.api.Ref;
import org.panelweft.api.Status;
import org.panelweft.api.Write;
import org.panelweft.api.Trace;
import org.panelweft.editor.ui.LibraryTab;
import org.panelweft.ui.Typography;
import org.panelweft.ui.View;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** W07/W08. Exercise the two real TRACE presentations with an independent offline project. */
public final class DependencyFinishProbe {
    private final LifecycleProbe windows;
    private final Desktop.ProjectWindow project;
    private final Stage stage;

    private DependencyFinishProbe(LifecycleProbe windows) throws Exception {
        this.windows = windows;
        ok(fx(() -> windows.desktop().sample(windows.root())));
        project = fx(() -> windows.desktop().windows().getFirst());
        stage = project.stage();
        pictures(stage);
        size(stage, 1280, 800);
    }

    private TreeView<?> tree() { return (TreeView<?>) node(stage, "#dependency-tree"); }
    private Tab tab() { return project.host().tabs().getSelectionModel().getSelectedItem(); }
    private TreeCell<?> cell(int row) {
        return tree().lookupAll(".tree-cell").stream().filter(n -> n instanceof TreeCell<?> c
                        && !c.isEmpty() && c.getIndex() == row)
                .map(TreeCell.class::cast).findFirst().orElse(null);
    }

    private void search(String term) throws Exception {
        input(stage, "dependency-search", term);
        // Both the chapter 一封潮信 and the prop 潮信 match. Choose the exact title.
        until(() -> {
            if (tree().isDisabled()) return false;
            for (int i = 0; i < tree().getExpandedItemCount(); i++) {
                var candidate = cell(i);
                if (candidate != null && candidate.lookup(".tree-asset") instanceof Label name
                        && name.getText().replace(" ", "").equals(term)) {
                    tree().getSelectionModel().select(i);
                    return true;
                }
            }
            return false;
        });
    }

    // JavaFX keeps inactive tab content in the Scene. Limit all commands and assertions to this editor.
    private Node trace(String selector) { return active(project).content().lookup(selector); }

    private void press(String selector) throws Exception {
        until(() -> trace(selector) instanceof ButtonBase button && !button.isDisabled() && button.isVisible());
        change(() -> ((ButtonBase) trace(selector)).fire());
    }

    private void empty(String text) throws Exception {
        until(() -> active(project) instanceof TraceTab
                && trace("#trace-message") instanceof Label label
                && label.isVisible() && text.equals(label.getText())
                && trace("#trace-detail") == null
                && trace("#trace-open") == null);
        check(fx(() -> ((TableView<?>) trace("#trace-paths")).getItems().isEmpty()), "Unexpected paths");
    }

    private void checkBadge() {
        var badge = (Label) node(stage, "#dependency-disabled");
        var version = (Label) node(stage, "#dependency-version");
        check(version.getText().equals("道具 · V1 · 当前版本") && !version.isWrapText()
                && !node(stage, "#dependency-historical").isVisible(), "Version metadata");
        var title = (Label) node(stage, "#dependency-title");
        var y = badge.localToScene(badge.getLayoutBounds());
        check(badge.isVisible() && badge.getText().equals("已停用") && !badge.isWrapText()
                && badge.getWidth() >= badge.prefWidth(-1) - 1
                && y.getMaxY() <= version.localToScene(version.getLayoutBounds()).getMinY()
                && Math.abs(y.getCenterY() - title.localToScene(title.getLayoutBounds()).getCenterY()) < 2,
                "Broken or misplaced status badge");
        var graph = (GraphTab) active(project);
        var canvas = graph.canvas;
        var point = graph.geometry.positions().get(graph.exact);
        check(canvas.scale() >= .85 && canvas.screenX(point.x()) >= 0
                && canvas.screenX(point.right()) <= canvas.getWidth(), "Unreadable or clipped centre");
        System.out.printf("Graph canvas %.0fx%.0f zoom=%.1f%%, centre=%.1f..%.1f%n", canvas.getWidth(),
                canvas.getHeight(), canvas.scale() * 100, canvas.screenX(point.x()), canvas.screenX(point.right()));
        if (graph.root.getWidth() < 600) {
            var menu = (MenuButton) graph.root.lookup("#graph-more");
            check(menu.getItems().stream().filter(MenuItem::isVisible).map(MenuItem::getText).toList()
                    .containsAll(java.util.List.of("定位所选", "自动布局", "刷新", "适应窗口")), "Missing graph command");
        }
    }

    private record Viewport(Ref selected, double zoom, double x, double y) {
        Viewport(GraphTab graph) {
            this(graph.selected, graph.canvas.scale(), graph.canvas.screenX(0), graph.canvas.screenY(0));
        }
    }

    private void pathAndReturn(Tab graphTab, Tab traceTab, Viewport view) throws Exception {
        var split = fx(() -> (SplitPane) trace(".trace-split"));
        var paths = fx(() -> (TableView<?>) trace("#trace-paths"));
        var first = fx(() -> (Trace) paths.getItems().getFirst());
        var last = fx(() -> (Trace) paths.getItems().getLast());
        check(first.path().size() == 1 && last.path().size() == 2 && first.path().getFirst().equals(last.path().getFirst())
                && TraceScope.status(first).equals("仍在引用") && TraceScope.status(last).equals("间接使用中"),
                "Direct and indirect references were conflated");
        check(fx(() -> ((Label) trace("#trace-asset-state")).getText().equals("已停用")
                && paths.getColumns().getLast().getText().equals("引用状态")), "Asset vs reference status");
        var shortHeight = fx(() -> trace("#trace-detail").getLayoutBounds().getHeight());
        check(shortHeight > 0 && shortHeight <= 130, "Oversized short path " + shortHeight);
        change(() -> paths.getSelectionModel().selectLast());
        until(() -> trace("#trace-detail").getLayoutBounds().getHeight() > shortHeight + 35
                && ((ListView<?>) trace(".evidence-paths")).getItems().equals(last.path().reversed()));
        windows.pair(stage, "indirect-path");
        size(stage, 865, 592);
        windows.pair(stage, "indirect-path-865");
        size(stage, 1280, 800);
        var before = fx(() -> split.getDividerPositions()[0]);
        RedesignProbe.drag(split, true);
        var resized = fx(() -> split.getDividerPositions()[0]);
        check(Math.abs(resized - before) > .01, "Cannot drag path divider");
        press("#trace-fold");
        until(() -> trace("#trace-detail") == null && trace("#trace-expand").isVisible());
        windows.pair(stage, "path-collapsed");
        press("#trace-expand");
        until(() -> trace("#trace-detail") != null && Math.abs(split.getDividerPositions()[0] - resized) < .01);
        change(() -> paths.getSelectionModel().selectFirst());
        check(fx(() -> Math.abs(split.getDividerPositions()[0] - resized) < .01), "Manual path height lost");
        press("#trace-edit-selected");
        var frame = first.path().getFirst().output();
        until(() -> active(project).location().view() == View.FRAME && frame.equals(active(project).location().exact()));
        press("#frame-library");
        until(() -> active(project) instanceof LibraryTab library && library.controller().detail().detail() != null
                && frame.equals(library.controller().detail().detail().info().ref()));
        change(() -> project.host().tabs().getSelectionModel().select(graphTab));
        until(() -> active(project) instanceof GraphTab g && g.ready() && g.canvas.previewsReady());
        check(fx(() -> view.equals(new Viewport((GraphTab) active(project)))), "Lost graph selection or viewport");
        windows.pair(stage, "return-to-graph");
        change(() -> project.host().tabs().getSelectionModel().select(traceTab));
        until(() -> trace("#trace-detail") != null && Math.abs(split.getDividerPositions()[0] - resized) < .01);
        System.out.println("E direct/indirect, status, drag, collapse, frame preview, graph viewport and selection passed");
    }

    private void run(Path out) throws Exception {
        var home = fx(this::tab);
        click(stage, "#nav-graph");
        until(() -> stage.getScene().lookup("#dependency-tree") != null && cell(0) != null
                && cell(0).lookup(".tree-group") instanceof Label group && group.getText().equals("潮汐邮局")
                && group.getGraphic() != null && cell(0).getTooltip().getText().equals(group.getText()));
        change(() -> {
            var root = tree().getTreeItem(0);
            check(root.isExpanded() && root.getChildren().size() > 1 && tab() == home, "Project root");
            root.setExpanded(false);
            check(tree().getExpandedItemCount() == 1, "Cannot collapse project root");
            root.setExpanded(true);
        });
        search("潮信");
        change(() -> key(tree(), KeyCode.ENTER));
        until(() -> active(project) instanceof GraphTab graph && graph.ready()
                && tab().getText().equals("潮信 V1 · 依赖图")
                && node(stage, "#dependency-current").isVisible()
                && node(stage, "#dependency-disabled").isVisible());
        var graphTab = fx(this::tab);
        Ref exact = fx(() -> active(project).location().exact());
        input(stage, "dependency-search", "");
        until(() -> tree().getExpandedItemCount() > 2 && !tree().isDisabled());
        for (var dimensions : new int[][]{{1280, 800}, {865, 592}, {1024, 768}, {1440, 900}}) {
            int width = dimensions[0], height = dimensions[1];
            size(stage, width, height);
            if (fx(() -> stage.getScene().getWidth() != width || stage.getScene().getHeight() != height)) {
                System.out.println("NOT RUN native Scene " + width + "x" + height + " exceeds available display");
                WorkbenchProbe.liveRoot(project, out, width, height, "-dependency", this::checkBadge);
                continue;
            }
            change(this::checkBadge);
            windows.pair(stage, "dependency-" + width);
        }
        size(stage, 865, 592);
        var graph = fx(() -> (GraphTab) active(project));
        change(() -> {
            var menu = (MenuButton) graph.root.lookup("#graph-more");
            menu.getItems().stream().filter(item -> item.isVisible() && item.getText().equals("适应窗口"))
                    .findFirst().orElseThrow().fire();
            check(graph.canvas.scale() < .85, "Explicit fit was limited by auto zoom floor");
            graph.canvas.zoomAt(.8, 200, 150);
            check(graph.canvas.scale() < .7, "Manual zoom did not shrink graph");
        });
        size(stage, 1280, 800);
        var view = fx(() -> {
            var neighbor = graph.scene.edges().getFirst().output();
            var point = graph.geometry.positions().get(neighbor);
            graph.canvas.center(neighbor);
            graph.canvas.pan(21, -8);
            graph.canvas.click(graph.canvas.screenX(point.centerX()), graph.canvas.screenY(point.centerY()), false);
            check(graph.selected.equals(neighbor) && !graph.selected.equals(exact), "Incorrect transformed hit");
            var before = new Viewport(graph);
            graph.refresh();
            return before;
        });
        until(graph::ready);
        check(fx(() -> view.equals(new Viewport(graph))), "Ordinary refresh changed the viewport");
        click(stage, "#dependency-trace");
        empty("该资产没有上游来源");
        var traceTab = fx(this::tab);
        check(fx(() -> traceTab.getText().equals("潮信 V1 · 追溯")
                && exact.equals(active(project).location().exact())), "Trace version mismatch");
        windows.pair(stage, "empty-inputs");
        press("#trace-alternate");
        until(() -> trace("#trace-detail") != null
                && ((TableView<?>) trace("#trace-paths")).getItems().size() >= 2);
        windows.pair(stage, "letter-users");
        pathAndReturn(graphTab, traceTab, view);
        press("#trace-upstream");
        empty("该资产没有上游来源");
        click(stage, "#dependency-graph");
        until(() -> tab() == graphTab && graph.ready());
        click(stage, "#dependency-trace");
        until(() -> tab() == traceTab);
        empty("该资产没有上游来源");

        // A single direct user lets us distinguish an empty filtered result from an empty query.
        search("丙·回声");
        change(() -> ((Button) cell(tree().getSelectionModel().getSelectedIndex()).lookup(".button")).fire());
        until(() -> active(project) instanceof TraceTab && tab().getText().contains("丙")
                && trace("#trace-detail") != null);
        press("#trace-downstream");
        until(() -> trace("#trace-detail") != null
                && ((TableView<?>) trace("#trace-paths")).getItems().size() == 1);
        change(() -> ((ComboBox<?>) trace("#trace-scope")).getSelectionModel().select(2));
        empty("当前筛选条件下没有匹配的依赖关系");
        windows.pair(stage, "empty-filter");
        press("#trace-alternate");
        check(fx(() -> ((ComboBox<?>) trace("#trace-scope")).getValue() == TraceScope.ALL), "Clear filter");
        until(() -> trace("#trace-open") != null && !trace("#trace-open").isDisabled());
        var target = fx(() -> ((Trace) ((TableView<?>) trace("#trace-paths")).getItems().getFirst())
                .path().getLast().output());
        press("#trace-open");
        until(() -> active(project) instanceof TraceTab && target.equals(active(project).location().exact())
                && trace("#trace-detail") != null);
        press("#trace-downstream");
        empty("暂无其他资产使用此版本");
        input(stage, "dependency-search", "");
        until(() -> tree().getExpandedItemCount() > 2 && !tree().isDisabled());
        windows.pair(stage, "empty-users");
        check(fx(() -> selected(stage, "graph") && project.host().tabs().getTabs().containsAll(
                java.util.List.of(home, graphTab, traceTab))), "Lost independent panels or tabs");
        // Commit through the real version service while each dependency view is active.
        change(() -> project.host().tabs().getSelectionModel().select(graphTab));
        until(graph::ready);
        activeState(exact, true);
        until(() -> graph.ready() && graph.scene.nodes().get(exact).caption().active()
                && node(stage, "#dependency-current").isVisible() && !node(stage, "#dependency-disabled").isVisible());
        check(fx(() -> view.equals(new Viewport(graph))), "Event refresh moved the graph");
        change(() -> project.host().tabs().getSelectionModel().select(traceTab));
        empty("该资产没有上游来源");
        press("#trace-downstream");
        until(() -> trace("#trace-detail") != null && !trace("#trace-asset-state").isVisible());
        activeState(exact, false);
        until(() -> trace("#trace-detail") != null && trace("#trace-asset-state").isVisible()
                && ((Label) trace("#trace-asset-state")).getText().equals("已停用")
                && node(stage, "#dependency-current").isVisible() && node(stage, "#dependency-disabled").isVisible());
        System.out.println("Session events updated both active views and the explorer, preserving the viewport");
        check(close(windows.desktop(), project), "Could not close sample");
        System.out.println("W07 project root, disabled asset, exact graph/trace reuse, directions and empty states passed");
    }

    private void activeState(Ref ref, boolean active) {
        var runtime = project.runtime();
        var query = query(project);
        var usage = ok(runtime.dependencies().usage(query, ref.asset()));
        var write = new Write(query.session(), new OperationId(java.util.UUID.randomUUID()), null, null, null);
        var receipt = ok(runtime.versions().setActive(write, ref, !active, active, usage.revision()));
        ok(runtime.acknowledge(runtime.session(), receipt.key(), Status.OK));
    }

    public static void main(String[] args) throws Exception {
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        var out = Path.of(args[0]);
        var windows = new LifecycleProbe(out);
        try {
            windows.start();
            new DependencyFinishProbe(windows).run(out);
        } finally {
            try { windows.stop(); }
            finally { Platform.exit(); }
        }
    }
}

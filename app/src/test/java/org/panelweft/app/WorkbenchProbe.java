package org.panelweft.app;

import java.nio.file.Path;
import java.util.*;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** UI-01B desktop acceptance. Every write targets a new offline sample under the probe's temp directory. */
public final class WorkbenchProbe {
    private static final List<String> ACTIVITIES = List.of("library", "graph", "impact", "plan", "generate", "page");
    private final LifecycleProbe windows;
    private final Path out;
    private final Desktop desktop;
    private Desktop.ProjectWindow sample;
    private Stage stage;
    private FxWorkbench host;
    private Ref page, frame, old, current;
    private UUID plan;

    private WorkbenchProbe(LifecycleProbe windows, Path out) {
        this.windows = windows;
        this.out = out;
        desktop = windows.desktop();
    }

    private void use(Desktop.ProjectWindow project) {
        sample = project;
        stage = project.stage();
        host = project.host();
    }

    private List<Issue> causes(Ref output) {
        return ok(sample.runtime().dependencies().impacts(new Window(query(sample), 0, 100, null), output))
                .items().stream().flatMap(i -> i.causes().stream()).toList();
    }

    private void open() throws Exception {
        ok(fx(() -> desktop.sample(windows.root())));
        use(fx(() -> desktop.windows().getFirst()));
        var snapshot = ok(sample.runtime().overview().load(query(sample)));
        page = snapshot.pages().stream().filter(p -> p.caption().name().contains("岸与桥"))
                .findFirst().orElseThrow().caption().ref();
        frame = snapshot.frames().stream().filter(p -> p.caption().name().contains("远眺"))
                .findFirst().orElseThrow().caption().ref();
        old = causes(page).stream().filter(i -> i.kind() == IssueKind.CHANGED).findFirst().orElseThrow().actual();
        current = ok(sample.runtime().queries().summary(query(sample), old.asset())).current();
        check(!old.equals(current), "Sample needs both versions of 林遥");
        size(stage, 1280, 800);
        pictures(stage);
    }

    private void pair(String name) throws Exception { windows.pair(stage, name); }

    private void activityStyles() throws Exception {
        for (var theme : Theme.values()) {
            change(() -> {
                desktop.themeProperty().set(theme);
                var next = (Button) node(stage, "#nav-graph");
                var current = (Button) node(stage, "#nav-library");
                var disabled = (Button) node(stage, "#nav-generate");
                check(!disabled.isDisabled(), "Generation must be available");
                disabled.setDisable(true); // Exercise fallback styling even in the fully assembled window.
                var hover = javafx.css.PseudoClass.getPseudoClass("hover");
                var previous = next.getPseudoClassStates().contains(hover);
                try {
                    next.pseudoClassStateChanged(hover, true);
                    host.root().applyCss();
                    check(next.getBackground().getFills().stream().anyMatch(f -> f.getFill().equals(theme.hover))
                            && current.getBackground().getFills().stream().anyMatch(f -> f.getFill().equals(theme.selected))
                            && current.getBorder().getInsets().getLeft() > current.getBorder().getInsets().getRight()
                            && disabled.isDisabled() && disabled.getOpacity() < current.getOpacity(),
                            "Hover, active and disabled activity styles " + theme);
                } finally {
                    disabled.setDisable(false);
                    next.pseudoClassStateChanged(hover, previous);
                }
            });
        }
        change(() -> desktop.themeProperty().set(Theme.LIGHT));
        System.out.println("W15 light and dark activity hover CSS, active marker and disabled style passed");
    }

    private void press(String id) throws Exception {
        until(() -> stage.getScene().lookup("#" + id) instanceof ButtonBase b && b.isVisible() && !b.isDisabled());
        click(stage, "#" + id);
    }

    private void panel(String id) throws Exception {
        until(() -> host.panes().leftShown() == (id != null)
                && (id == null || stage.getScene().lookup("#side-" + id) != null));
        change(() -> ACTIVITIES.forEach(key -> check(selected(stage, key) == key.equals(id),
                "Active panel " + id + ", wrong highlight on " + key)));
    }

    private void switchTo(String id) throws Exception {
        var before = fx(() -> active(sample));
        press("nav-" + id);
        panel(id);
        check(fx(() -> active(sample) == before), "Changing panel replaced the active tab");
    }

    private Tab selectedTab() { return host.tabs().getSelectionModel().getSelectedItem(); }
    private void select(Tab tab) throws Exception { change(() -> host.tabs().getSelectionModel().select(tab)); }
    private TreeView<?> tree(String id) { return (TreeView<?>) node(stage, "#" + id + "-tree"); }
    private String search(String id) { return ((TextField) node(stage, "#" + id + "-search")).getText(); }

    private static TreeCell<?> cell(TreeView<?> tree, int index) {
        return tree.lookupAll(".tree-cell").stream()
                .filter(n -> n instanceof TreeCell<?> c && !c.isEmpty() && c.getIndex() == index)
                .map(TreeCell.class::cast).findFirst().orElse(null);
    }

    private static void singleClick(Node node) {
        node.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 5, 5, 5, 5, MouseButton.PRIMARY, 1,
                false, false, false, false, false, false, false, false, false, true, null));
    }

    private void asset(String text) throws Exception {
        input(stage, "asset-search", text);
        until(() -> tree("asset").getExpandedItemCount() == 3 && cell(tree("asset"), 2) != null
                && cell(tree("asset"), 2).lookup(".tree-asset") instanceof Label label
                && label.getText().replace(" ", "").contains(text.replace(" ", "")));
        change(() -> tree("asset").getSelectionModel().select(2));
    }

    private GraphTab graph(Ref ref) throws Exception {
        until(() -> active(sample) instanceof GraphTab tab && tab.ready() && ref.equals(tab.exact)
                && tab.canvas.previewsReady());
        return fx(() -> (GraphTab) active(sample));
    }

    private void navigation() throws Exception {
        var home = fx(this::selectedTab);
        panel("library");
        change(() -> {
            check(home.getUserData() instanceof OverviewTab && host.tabs().getTabs().size() == 1, "Initial editor");
            check(!host.panes().rightShown() && !host.panes().stripShown(), "Unexpected initial docks");
            var project = (Button) node(stage, "#project-home");
            check(project.getGraphic() != null && project.getText().equals(sample.context().project().name())
                    && project.getTooltip().getText().contains("返回项目概览"), "Missing project entry");
            check(stage.getScene().lookup("#nav-overview") == null && stage.getScene().lookup("#nav-theme") != null,
                    "Legacy activity");
            for (var id : List.of("generate", "page")) {
                var b = (Button) node(stage, "#nav-" + id);
                check(!b.isDisabled() && !b.getTooltip().getText().contains("未接入"), "Unregistered module " + id);
            }
        });
        activityStyles();
        pair("overview");
        press("nav-library");
        panel(null);
        pair("collapsed");
        press("toggle-left");
        panel("library");
        asset("甲·远眺");
        var tree = fx(() -> tree("asset"));
        var row = fx(() -> tree.getSelectionModel().getSelectedItem());
        for (String id : List.of("graph", "impact", "plan", "generate", "page", "library")) switchTo(id);
        check(fx(() -> selectedTab() == home && tree("asset") == tree && search("asset").equals("甲·远眺")
                && row == tree.getSelectionModel().getSelectedItem()), "Lost tree state or overview");
        switchTo("graph");
        until(() -> tree("dependency").getExpandedItemCount() > 1);
        pair("dependency");
        input(stage, "dependency-search", "没有这项资产");
        until(() -> tree("dependency").getExpandedItemCount() == 0
                && host.panes().tools.lookupAll(".label").stream()
                .anyMatch(n -> n instanceof Label label && "没有匹配的资产".equals(label.getText())));
        check(fx(() -> selectedTab() == home), "No results should leave the active editor unchanged");
        input(stage, "dependency-search", "乙·岸与桥");
        until(() -> tree("dependency").getExpandedItemCount() == 1 && cell(tree("dependency"), 0) != null);
        press("nav-graph");
        panel(null);
        press("nav-graph");
        panel("graph");
        until(() -> cell(tree("dependency"), 0) != null);
        change(() -> {
            check(search("dependency").equals("乙·岸与桥") && selectedTab() == home, "Dependency search reset");
            singleClick(cell(tree("dependency"), 0));
        });
        var diagram = graph(page);
        var pageTab = fx(this::selectedTab);
        panel("graph");
        change(() -> cell(tree("dependency"), 0).lookupAll(".button").stream().filter(Button.class::isInstance)
                .map(Button.class::cast).filter(b -> b.getAccessibleText() != null
                        && b.getAccessibleText().startsWith("依赖追溯")).findFirst().orElseThrow().fire());
        until(() -> active(sample) instanceof TraceTab tab && tab.exact.equals(page));
        select(pageTab);
        graph(page);
        input(stage, "dependency-search", "");
        until(() -> tree("dependency").getExpandedItemCount() > 1);
        pair("graph");
        System.out.println("W01–W04 initial state, independent activation, collapse, retained search and direct graph passed");
        sizes(diagram);
    }

    private record Viewport(double zoom, double x, double y, Ref selection) {
        static Viewport of(GraphTab graph) {
            return new Viewport(graph.canvas.scale(), graph.canvas.screenX(0), graph.canvas.screenY(0), graph.selected);
        }
    }

    private void current(String version, String status) throws Exception {
        until(() -> node(stage, "#dependency-current").isVisible()
                && stage.getScene().lookup("#dependency-title") instanceof Label title && title.getText().contains("林遥")
                && stage.getScene().lookup("#dependency-version") instanceof Label label
                && label.getText().contains(version)
                && (label.getText().contains(status) || node(stage, "#dependency-historical") instanceof Label badge
                && badge.isVisible() && badge.getText().contains(status)));
    }

    private void context() throws Exception {
        switchTo("library");
        asset("林遥");
        change(() -> key(tree("asset"), KeyCode.ENTER));
        until(() -> active(sample) instanceof org.panelweft.editor.ui.EditTab edit && edit.ready()
                && current.equals(edit.baseRef()) && !edit.isReadOnly());
        var edit = fx(this::selectedTab);
        change(() -> openMenu(cell(tree("asset"), 2), "查看版本历史"));
        until(() -> active(sample) instanceof HistoryTab h && current.equals(h.resumeAt().exact())
                && h.status.getText().contains("只读"));
        var history = fx(this::selectedTab);
        change(() -> javafx.event.Event.fireEvent(edit, new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT)));
        until(() -> !host.tabs().getTabs().contains(edit));
        asset("甲·远眺");
        switchTo("graph");
        current("V2", "当前");
        press("dependency-graph");
        var diagram = graph(current);
        var graphTab = fx(this::selectedTab);
        var geometry = fx(() -> diagram.geometry);
        var view = fx(() -> {
            diagram.canvas.zoomAt(1.2, 140, 120);
            diagram.canvas.pan(27, -15);
            return Viewport.of(diagram);
        });
        switchTo("impact");
        check(fx(() -> diagram.geometry == geometry && view.equals(Viewport.of(diagram))), "Panel relaid out the graph");
        press("changes-pending-" + frame.version().value());
        until(() -> active(sample) instanceof ImpactTab tab && frame.equals(tab.exact) && table() != null && !table().getItems().isEmpty());
        select(history);
        until(() -> active(sample) instanceof HistoryTab h && h.status.getText().contains("只读"));
        select(graphTab);
        graph(current);
        panel("impact");
        check(fx(() -> view.equals(Viewport.of(diagram))), "Tab switch lost graph zoom, pan or selection");
        select(history);
        until(() -> table() != null && table().getItems().size() == 2);
        change(() -> {
            var rows = table();
            for (int i = 0; i < rows.getItems().size(); i++) {
                if (((VersionInfo) rows.getItems().get(i)).ref().equals(old)) rows.getSelectionModel().select(i);
            }
        });
        switchTo("graph");
        current("V1", "历史");
        pair("history");
        press("dependency-graph");
        var previous = graph(old);
        change(() -> previous.select(previous.scene.nodes().keySet().stream()
                .filter(ref -> !old.equals(ref)).findFirst().orElseThrow(), false));
        current("V1", "历史");
        check(fx(() -> !old.equals(previous.selected)), "No distinct inspector selection");
        check(ok(sample.runtime().queries().summary(query(sample), old.asset())).current().equals(current), "Switched pointer");
        System.out.println("W05–W06 read-only V2, independent graph viewport, V1 route and inspector separation passed");
    }

    private void shortcuts() throws Exception {
        switchTo("library");
        asset("甲·远眺");
        // Right-click routes must use the clicked row even while the category has keyboard focus.
        change(() -> tree("asset").getSelectionModel().select(1));
        var actions = Map.of("查看依赖图", GraphTab.class, "依赖追溯", TraceTab.class,
                "查看版本历史", HistoryTab.class, "查看相关变更", ImpactTab.class);
        for (var name : List.of("查看依赖图", "依赖追溯", "查看版本历史", "查看相关变更")) {
            change(() -> openMenu(cell(tree("asset"), 2), name));
            until(() -> actions.get(name).isInstance(active(sample)) && frame.equals(active(sample).location().exact()));
            var tab = fx(this::selectedTab);
            press("project-home");
            change(() -> openMenu(cell(tree("asset"), 2), name));
            until(() -> selectedTab() == tab);
            panel("library");
        }
        for (var theme : Theme.values()) {
            change(() -> desktop.themeProperty().set(theme));
            var menu = fx(() -> {
                var cell = cell(tree("asset"), 2);
                var popup = cell.getContextMenu();
                popup.show(cell, javafx.geometry.Side.RIGHT, 0, 0);
                return popup;
            });
            until(menu::isShowing);
            change(() -> {
                menu.getScene().getRoot().applyCss();
                var label = (Label) menu.getScene().lookup(".menu-item .label");
                check(theme.ink.equals(label.getTextFill()), "Asset menu theme " + theme);
                menu.hide();
            });
        }
        change(() -> desktop.themeProperty().set(Theme.LIGHT));
        System.out.println("W07 exact asset context menu routes and tab reuse passed");
    }

    private TableView<?> table() { return (TableView<?>) active(sample).content().lookup(".table-view"); }
    private ComboBox<?> pick(String name) {
        return active(sample).content().lookupAll(".combo-box").stream().filter(ComboBox.class::isInstance)
                .map(n -> (ComboBox<?>) n).filter(b -> name.equals(b.getAccessibleText())).findFirst().orElseThrow();
    }

    private void command(String name) throws Exception {
        var button = fx(() -> active(sample).content().lookupAll(".button").stream().filter(Button.class::isInstance)
                .map(Button.class::cast).filter(b -> name.equals(b.getText())).findFirst().orElseThrow());
        until(() -> !button.isDisabled());
        change(button::fire);
    }

    private void review() throws Exception {
        var before = causes(null);
        // Keep the frame and page open for the two-step update scenario.
        var issue = before.stream().filter(i -> i.kind() == IssueKind.CHANGED
                && !i.output().equals(frame) && !i.output().equals(page)).findFirst().orElseThrow();
        switchTo("impact");
        press("changes-all");
        until(() -> active(sample) instanceof ImpactTab i && i.exact == null && table() != null && table().getItems().size() == before.size());
        pendingCount(before);
        pair("changes");
        press("changes-CHANGED");
        until(() -> table() != null && !table().getItems().isEmpty() && table().getItems().stream()
                .allMatch(i -> ((Issue) i).kind() == IssueKind.CHANGED));
        var version = issue.output().version().value();
        press("changes-pending-" + version);
        until(() -> active(sample) instanceof ImpactTab i && issue.output().equals(i.exact)
                && table() != null && table().getItems().contains(issue));
        change(() -> {
            table().getSelectionModel().select(table().getItems().indexOf(issue));
            ((TextField) active(sample).content().lookup(".text-field")).setText("角色背对镜头，沿用设定旧版");
            pick("复核决定").getSelectionModel().selectFirst();
        });
        command("确认本项");
        until(() -> !active(sample).dirty() && stage.getScene().lookup("#changes-pending-" + version) == null);
        var after = causes(null);
        pendingCount(after);
        var remaining = new HashSet<>(before.stream().map(Issue::id).toList());
        remaining.remove(issue.id());
        check(after.size() == before.size() - 1 && remaining.equals(new HashSet<>(after.stream().map(Issue::id).toList())),
                "Review lost other causes");
        press("project-home");
        change(() -> ((TitledPane) node(stage, "#changes-history")).setExpanded(true));
        press("changes-history-" + version);
        until(() -> active(sample) instanceof ImpactTab impact && issue.output().equals(impact.exact)
                && table() != null && table().getItems().stream().anyMatch(i -> i instanceof Issue row && row.id().equals(issue.id())
                && row.state() == IssueState.KEPT && !row.history().isEmpty()));
        check(ok(sample.runtime().pending(sample.runtime().session())).isEmpty(), "Review was not acknowledged");
        System.out.printf("W08 kept one cause, pending %d -> %d, history accessible%n", before.size(), after.size());
    }

    private void pendingCount(List<Issue> causes) throws Exception {
        var assets = causes.stream().map(i -> i.output().asset()).distinct().count();
        var expected = assets + " 个资产 · " + causes.size() + " 个原因";
        until(() -> node(stage, "#changes-pending") instanceof TitledPane group && group.getTooltip() != null
                && expected.equals(group.getTooltip().getText())
                && group.getContent().lookupAll(".label").stream()
                .anyMatch(n -> n instanceof Label label && expected.equals(label.getText())));
    }

    private void include(Ref output) throws Exception {
        until(() -> table().lookupAll(".table-row-cell").stream().anyMatch(n -> n instanceof TableRow<?> row
                && row.getItem() instanceof Issue issue && issue.output().equals(output) && n.lookup(".check-box") != null));
        change(() -> table().lookupAll(".table-row-cell").stream().filter(n -> n instanceof TableRow<?> row
                && row.getItem() instanceof Issue issue && issue.output().equals(output))
                .map(n -> (CheckBox) n.lookup(".check-box")).findFirst().orElseThrow().fire());
    }

    private void plans() throws Exception {
        int pending = causes(null).size();
        switchTo("plan");
        press("plans-new");
        until(() -> active(sample) instanceof ImpactTab tab && tab.exact == null && table() != null && table().getItems().size() == pending);
        include(page);
        include(frame);
        command("更新预案 (2)");
        until(() -> active(sample) instanceof PlanTab tab && tab.editor() != null && table() != null && table().getItems().size() == 2);
        var draft = fx(this::selectedTab);
        var choices = fx(() -> {
            pick("前置 TOP").getSelectionModel().selectLast();
            table().getSelectionModel().select(1);
            pick("处理方式").getSelectionModel().selectLast();
            pick("前置 左臂袖章").getSelectionModel().selectLast();
            return List.copyOf(table().getItems());
        });
        press("project-home");
        press("plans-draft");
        until(() -> selectedTab() == draft);
        check(fx(() -> table().getItems().equals(choices)), "Returning to draft lost inputs");
        pair("draft");
        command("预览顺序");
        command("确认创建");
        until(() -> active(sample) instanceof PlanTab tab && tab.location().plan() != null && table() != null && table().getItems().size() == 2);
        plan = fx(() -> active(sample).location().plan());
        var detail = fx(this::selectedTab);
        press("project-home");
        press("plans-" + plan);
        until(() -> selectedTab() == detail && !active(sample).dirty() && table() != null && table().getItems().size() == 2);
        pair("plan");
        var plans = ok(sample.runtime().plans().list(new Window(query(sample), 0, 40, null))).items();
        check(plans.size() == 1 && plans.getFirst().ordered().getFirst().state() == StepState.READY,
                "Duplicate plan or started execution");
        System.out.println("W09 preserved draft inputs, one explicit confirmation, plan reuse, no generation passed");
    }

    private void restore() throws Exception {
        switchTo("graph");
        press("project-home");
        press("project-home");
        pictures(stage);
        panel("graph");
        change(() -> {
            check(host.tabs().getTabs().stream().filter(t -> t.getUserData() instanceof OverviewTab).count() == 1,
                    "Duplicate home");
            var current = stage.getScene().lookup("#dependency-current");
            check(current == null || !current.isVisible(), "Stale dependency context");
            var menu = (MenuBar) node(stage, ".menu-bar");
            var home = menu.getMenus().stream().filter(m -> "视图".equals(m.getText())).flatMap(m -> m.getItems().stream())
                    .filter(i -> "项目概览".equals(i.getText())).findFirst().orElseThrow();
            check(KeyCombination.keyCombination("Shortcut+Shift+H").equals(home.getAccelerator()), "Missing shortcut");
            home.fire();
        });
        var before = fx(() -> host.panes().preferences(Theme.LIGHT).left());
        RedesignProbe.drag(host.panes().horizontal, false);
        var width = fx(() -> host.panes().preferences(Theme.LIGHT).left());
        check(Math.abs(before - width) > 10, "Divider drag lost");
        var previous = sample;
        var recent = fx(host::recentGraphs);
        check(recent.contains(old) && recent.contains(current) && new HashSet<>(recent).size() == recent.size(),
                "Missing exact or duplicate recent");
        press("nav-graph");
        panel(null);
        var expected = ok(sample.runtime().plans().get(query(sample), plan));
        var issues = causes(null);
        var count = fx(() -> host.tabs().getTabs().size());
        change(() -> desktop.restoreProperty().set(true));
        check(close(desktop, previous), "Close failed");
        ok(fx(() -> desktop.open(previous.id(), previous.context().project().directory())));
        use(fx(() -> desktop.windows().getFirst()));
        panel(null);
        press("toggle-left");
        panel("graph");
        until(() -> Math.abs(width - host.panes().tools.getWidth()) < 3);
        check(fx(() -> !sample.context().session().equals(previous.context().session())
                && active(sample) instanceof OverviewTab && host.tabs().getTabs().size() == count
                && recent.equals(host.recentGraphs())), "Failed to restore project state");
        check(expected.equals(ok(sample.runtime().plans().get(query(sample), plan)))
                && issues.equals(causes(null)) && ok(sample.runtime().pending(sample.runtime().session())).isEmpty(),
                "Restoring changed business data");
        System.out.printf("W10/W12 home, menu, retained panels and relaunch passed, left %.0f -> %.0f, %d tabs%n",
                before, width, count);
    }

    private void windows() throws Exception {
        input(stage, "dependency-search", "乙 ·岸与桥");
        until(() -> tree("dependency").getExpandedItemCount() == 1);
        change(() -> key(tree("dependency"), KeyCode.ENTER));
        var first = graph(page);
        ok(fx(() -> desktop.sample(windows.root())));
        var other = fx(() -> desktop.windows().getLast());
        var second = other.stage();
        pictures(second);
        input(second, "asset-search", "林遥");
        until(() -> ((TreeView<?>) node(second, "#asset-tree")).getExpandedItemCount() == 3);
        change(() -> {
            var tree = (TreeView<?>) node(second, "#asset-tree");
            tree.getSelectionModel().select(2);
            key(tree, KeyCode.ENTER);
        });
        until(() -> active(other) instanceof org.panelweft.editor.ui.EditTab edit && edit.ready() && !edit.isReadOnly());
        change(() -> openMenu(cell((TreeView<?>) node(second, "#asset-tree"), 2), "查看版本历史"));
        until(() -> active(other) instanceof HistoryTab h && h.status.getText().contains("只读"));
        check(fx(() -> host != other.host() && selected(second, "library") && selected(stage, "graph")
                && active(sample) == first && first.ready() && search("dependency").equals("乙 ·岸与桥")
                && !active(other).location().exact().equals(current) && other.host().recentGraphs().isEmpty()),
                "Projects shared a panel, reference, search or tab");
        click(second, "#nav-graph");
        until(() -> second.getScene().lookup("#dependency-current") != null && node(second, "#dependency-current").isVisible());
        click(second, "#dependency-graph");
        until(() -> active(other) instanceof GraphTab diagram && diagram.ready());
        check(fx(() -> Collections.disjoint(other.host().recentGraphs(), host.recentGraphs())), "Shared graph history");
        check(close(desktop, other), "Close other project");
        check(fx(() -> stage.isShowing() && active(sample) == first && first.ready() && desktop.windows().size() == 1),
                "Closing another project invalidated graph");
        System.out.println("W13 two simultaneous live sample windows with different selections and exact refs passed");
    }

    private void empty() throws Exception {
        while (fx(this::selectedTab) != null) {
            var tab = fx(this::selectedTab);
            change(() -> tab.getOnCloseRequest().handle(new javafx.event.Event(tab, tab, Tab.TAB_CLOSE_REQUEST_EVENT)));
            until(() -> !host.tabs().getTabs().contains(tab));
        }
        panel("graph");
        until(() -> stage.getScene().lookup("#empty-workspace") != null && node(stage, "#empty-workspace").isVisible());
        check(fx(() -> host.tabs().getTabs().isEmpty() && (stage.getScene().lookup("#dependency-current") == null
                || !node(stage, "#dependency-current").isVisible())), "Ghost tab or stale asset");
        input(stage, "dependency-search", "");
        until(() -> tree("dependency").getExpandedItemCount() > 1);
        pair("empty");
        var previous = sample;
        check(close(desktop, previous), "Close blank workspace");
        ok(fx(() -> desktop.open(previous.id(), previous.context().project().directory())));
        use(fx(() -> desktop.windows().getFirst()));
        panel("graph");
        check(fx(() -> host.tabs().getTabs().isEmpty() && node(stage, "#empty-workspace").isVisible()),
                "Relaunch opened a phantom tab");
        switchTo("plan");
        press("plans-" + plan);
        until(() -> active(sample) instanceof PlanTab tab && plan.equals(tab.location().plan()));
        check(close(desktop, sample), "Final close");
        System.out.println("W11 explicit last-tab close, blank guides and reopen passed");
    }

    private void dimensions(GraphTab graph) {
        var panes = host.panes();
        var tools = panes.tools.localToScene(panes.tools.getLayoutBounds());
        var editor = host.tabs().localToScene(host.tabs().getLayoutBounds());
        check(tools.getMaxX() <= editor.getMinX() && editor.getWidth() >= 300 && tools.getWidth() >= 180,
                "Overlapping or undersized docks");
        var title = (Label) node(stage, ".side-title");
        check(title.isVisible() && title.getWidth() >= title.prefWidth(-1) - 1, "Clipped panel heading");
        for (String id : ACTIVITIES) {
            var n = node(stage, "#nav-" + id);
            check(n.isVisible() && n.localToScene(n.getLayoutBounds()).getMaxY() <= host.root().getLayoutBounds().getHeight(),
                    "Hidden activity " + id);
        }
        var home = (Button) node(stage, "#project-home");
        check(home.isVisible() && home.getWidth() > 18, "Hidden home");
        if (graph.root.getWidth() < 600) {
            var more = (MenuButton) graph.root.lookup("#graph-more");
            var labels = more.getItems().stream().filter(MenuItem::isVisible).map(MenuItem::getText).toList();
            check(more.getScene() == stage.getScene() && more.isVisible() && !more.isDisabled()
                    && labels.containsAll(List.of("自动布局", "定位所选", "刷新")), "Missing compact graph commands");
        }
        var toolbar = (ToolBar) graph.root.lookup(".tool-bar");
        var overflow = toolbar.lookup(".tool-bar-overflow-button");
        if (toolbar.getItems().stream().anyMatch(n -> n.isManaged() && n.getScene() == null)) {
            check(overflow != null && overflow.isVisible() && !overflow.isDisabled(), "Inaccessible graph overflow");
        }
    }

    private void narrowDocks(GraphTab graph) throws Exception {
        var panes = host.panes();
        var original = fx(() -> panes.preferences(Theme.LIGHT));
        var tab = fx(this::selectedTab);
        press("toggle-right");
        panel(null);
        until(panes::rightShown);
        press("project-home");
        panel(null);
        select(tab);
        graph(page);
        panel(null);
        press("nav-jobs");
        until(() -> panes.stripShown() && node(stage, "#bottom-jobs") instanceof ToggleButton b && b.isSelected());
        var layout = fx(() -> panes.preferences(Theme.LIGHT));
        change(() -> panes.restore(layout));
        check(fx(() -> panes.rightShown() && panes.stripShown() && !panes.leftShown()), "Narrow restore");
        press("bottom-notices");
        press("bottom-images");
        until(() -> panes.preview.lookup(".filmstrip") != null);
        press("toggle-bottom");
        press("toggle-left");
        panel("graph");
        check(fx(() -> !panes.rightShown() && !panes.stripShown()), "Narrow docks overlapped");
        change(() -> panes.restore(new UiPreferences(Theme.LIGHT, 440, 268, 164, true, false, false, true)));
        until(() -> graph.root.getWidth() >= 340 && graph.root.getWidth() < 420);
        Thread.sleep(260);
        change(() -> {
            dimensions(graph);
            var menu = (MenuButton) graph.root.lookup("#graph-more");
            menu.requestFocus();
            menu.show();
            check(menu.isShowing(), "Cannot open the named graph actions");
            System.out.printf("Narrow graph %.0f, commands %s%n", graph.root.getWidth(),
                    menu.getItems().stream().filter(MenuItem::isVisible).map(MenuItem::getText).toList());
        });
        change(() -> {
            ((MenuButton) graph.root.lookup("#graph-more")).hide();
            panes.restore(original);
        });
        System.out.println("Narrow inspector, jobs, notifications, preview, visibility restoration and graph menu passed");
    }

    private void sizes(GraphTab graph) throws Exception {
        for (int[] target : new int[][]{{865,592},{880,640},{1024,768},{1280,800},{1440,900},{1920,1080}}) {
            int width = target[0], height = target[1];
            var bounds = fx(() -> javafx.stage.Screen.getPrimary().getVisualBounds());
            if (width <= bounds.getWidth() && height <= bounds.getHeight()) size(stage, width, height);
            if (fx(() -> stage.getScene().getWidth() == width && stage.getScene().getHeight() == height)) {
                change(() -> dimensions(graph));
                pair("graph-" + width);
                if (width == 865) narrowDocks(graph);
            } else {
                liveRoot(sample, out, width, height, "", () -> dimensions(graph));
            }
        }
        size(stage, 1280, 800);
        System.out.println("W14/W15 six layout targets and dual themes captured");
    }

    static void liveRoot(Desktop.ProjectWindow window, Path out, int width, int height, String prefix,
                         Runnable verify) throws Exception {
        liveRoot(window.host().desktop(), window.stage(), out, width, height, prefix, verify);
    }

    static void liveRoot(Desktop desktop, Stage stage, Path out, int width, int height, String prefix,
                         Runnable verify) throws Exception {
        // Some window managers clamp the Stage to the display. Keep the actual workbench mounted,
        // let JavaFX lay it out at full size and label the Node capture separately from Scene captures.
        var root = (Region) stage.getScene().getRoot();
        var wrapper = fx(() -> new Group());
        change(() -> {
            wrapper.setAutoSizeChildren(false);
            stage.getScene().setRoot(wrapper);
            wrapper.getChildren().add(root);
            root.resize(width, height);
        });
        try {
            for (var theme : Theme.values()) {
                change(() -> desktop.themeProperty().set(theme));
                Thread.sleep(350);
                var image = fx(() -> {
                    check(root.getWidth() == width && root.getHeight() == height && root.getScene() == stage.getScene(),
                            "Incorrect live root dimensions");
                    verify.run();
                    var params = new SnapshotParameters();
                    params.setViewport(new Rectangle2D(0, 0, width, height));
                    return raster(root.snapshot(params, null));
                });
                String name = theme.name().toLowerCase(Locale.ROOT) + prefix + "-root-" + width;
                ImageIO.write(image, "png", out.resolve(name + ".png").toFile());
                System.out.printf("%s live root %dx%d (exceeds native display)%n", name, width, height);
            }
        } finally {
            change(() -> {
                wrapper.getChildren().clear();
                stage.getScene().setRoot(root);
                desktop.themeProperty().set(Theme.LIGHT);
            });
        }
    }

    public static void main(String[] args) throws Exception {
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        var out = Path.of(args[0]);
        var windows = new LifecycleProbe(out);
        try {
            windows.start();
            var probe = new WorkbenchProbe(windows, out);
            probe.open();
            probe.navigation();
            probe.context();
            probe.shortcuts();
            probe.review();
            probe.plans();
            probe.restore();
            probe.windows();
            probe.empty();
        } finally {
            try { windows.stop(); }
            finally { Platform.exit(); }
        }
        System.out.println("Workbench probe passed");
    }
}

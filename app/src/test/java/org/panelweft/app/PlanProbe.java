package org.panelweft.app;

import java.nio.file.*;
import java.util.*;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import org.panelweft.api.*;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Real FX controls and SQLite. Only the generation participant, its image and its feedback are controlled. */
public final class PlanProbe {
    private final ProjectRuntime runtime;
    private final EvidenceProbe window;
    private final Path out;
    private final DemoProject demo;
    private final UpdateStory flow;

    private PlanProbe(ProjectRuntime runtime, CandidateFixture b, DemoProject demo, Path out) throws Exception {
        this.runtime = runtime;
        this.demo = demo;
        this.out = Files.createDirectories(out);
        flow = new UpdateStory(runtime, b, demo);
        window = fx(() -> new EvidenceProbe(runtime));
    }

    private Query query() { return new Query(demo.session(), UUID.randomUUID()); }
    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }

    private void size(int w, int h) throws Exception {
        var stage = window.stage;
        double minimum = fx(stage::getMinHeight);
        change(() -> {
            double frameHeight = stage.getHeight() - stage.getScene().getHeight();
            // Avoid macOS clamping the 800 px test scene to 799 px including the title bar.
            stage.setMinHeight(Math.max(minimum, h + frameHeight));
            stage.setWidth(w + stage.getWidth() - stage.getScene().getWidth());
            stage.setHeight(h + frameHeight);
        });
        until(() -> stage.getScene().getWidth() == w && stage.getScene().getHeight() == h);
        change(() -> stage.setMinHeight(minimum));
        System.out.println(w + "x" + h + ", scale " + fx(stage::getOutputScaleX));
    }

    private void pair(String name) throws Exception {
        for (var theme : Theme.values()) {
            change(() -> window.host.themes().set(theme));
            Thread.sleep(180);
            window.capture(out.resolve(theme.name().toLowerCase(Locale.ROOT) + "-" + name + ".png"));
        }
        System.out.println("Captured " + name);
    }

    private Button button(String label) {
        return window.active().root.lookupAll(".button").stream().filter(Button.class::isInstance)
                .map(Button.class::cast).filter(b -> label.equals(b.getText()) || label.equals(b.getAccessibleText()))
                .findFirst().orElseThrow(() -> new AssertionError(label));
    }

    private void press(String label) throws Exception {
        until(() -> !button(label).isDisabled());
        change(() -> button(label).fire());
    }

    private TableView<?> table() { return (TableView<?>) window.active().root.lookup(".table-view"); }
    private ComboBox<?> pick(String label) {
        return window.active().root.lookupAll(".combo-box").stream().filter(ComboBox.class::isInstance)
                .map(n -> (ComboBox<?>) n).filter(b -> label.equals(b.getAccessibleText())).findFirst().orElseThrow();
    }

    private void form() throws Exception {
        var list = EvidenceViews.at(View.IMPACT, demo.session(), null);
        window.open(list);
        until(() -> !table().getItems().isEmpty());
        var tree = fx(() -> (TreeView<?>) window.host.panes().tools.lookup(".tree-view"));
        until(() -> tree.getExpandedItemCount() > 5);
        var search = fx(() -> (TextField) window.host.panes().tools.lookup(".text-field"));
        change(() -> {
            var tab = window.active();
            var rows = table();
            for (int i = 0; i < rows.getItems().size(); i++) {
                if (((Issue) rows.getItems().get(i)).id().equals(demo.issue())) rows.getSelectionModel().select(i);
            }
            var reason = (TextField) tab.root.lookup(".text-field");
            reason.setText("保留上次核对依据");
            pick("复核决定").getSelectionModel().select(2);
            int before = rows.getSelectionModel().getSelectedIndex();
            rows.getSelectionModel().select(before == 0 ? 1 : 0);
            rows.getSelectionModel().select(before);
            check(reason.getText().equals("保留上次核对依据") && tab.dirty(), "Lost input");
            check(pick("复核决定").getSelectionModel().getSelectedIndex() == 2, "Lost decision");
            search.setText("岸与桥");
            search.fireEvent(new javafx.event.ActionEvent());
        });
        until(() -> tree.getExpandedItemCount() == 3 && tree.lookupAll(".tree-cell").stream()
                .anyMatch(n -> n instanceof TreeCell<?> c && c.getIndex() == 2
                        && c.lookup(".tree-asset") instanceof Label label && label.getText().contains("岸与桥")));
        change(() -> {
            tree.requestFocus();
            tree.getSelectionModel().select(1);
            tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.DOWN, false, false, false, false));
            check(tree.getSelectionModel().getSelectedIndex() == 2, "Keyboard selection");
            var cell = tree.lookupAll(".tree-cell").stream()
                    .filter(n -> n instanceof TreeCell<?> c && c.getIndex() == 2 && !c.isEmpty())
                    .map(TreeCell.class::cast).findFirst().orElseThrow();
            LifecycleProbe.openMenu(cell, "查看依赖图");
        });
        until(() -> window.active() instanceof GraphTab tab && tab.ready() && tab.exact.equals(demo.page()));
        change(() -> {
            check(tree == window.host.panes().tools.lookup(".tree-view") && search.getText().equals("岸与桥"), "Tree recreated");
            tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.UP, false, false, false, false));
            check(tree.getSelectionModel().getSelectedIndex() == 1, "Up");
            tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.DOWN, false, false, false, false));
            tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
        });
        until(() -> window.active() instanceof HistoryTab && window.active().exact.equals(demo.page()));
        var opened = fx(window::active);
        window.open(list);
        change(() -> {
            var cell = tree.lookupAll(".tree-cell").stream()
                    .filter(n -> n instanceof TreeCell<?> c && c.getIndex() == 2 && !c.isEmpty())
                    .findFirst().orElseThrow();
            for (int count = 1; count <= 2; count++) {
                cell.fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_CLICKED,
                        4, 4, 4, 4, javafx.scene.input.MouseButton.PRIMARY, count, false, false, false, false,
                        false, false, false, false, false, true, null));
            }
        });
        until(() -> opened == window.active());
        window.open(list);
        until(() -> !table().getItems().isEmpty());
        change(() -> {
            check(pick("复核决定").getSelectionModel().getSelectedIndex() == 2, "Activation cleared decision");
            check(window.active().dirty(), "No leave protection");
            var reason = (TextField) window.active().root.lookup(".text-field");
            check(reason.getText().equals("保留上次核对依据"), "Activation lost reason");
            reason.clear();
            pick("复核决定").getSelectionModel().clearSelection();
            check(!window.active().dirty(), "Cleared input still dirty");
            search.clear();
        });
        System.out.println("Review form, tree, keyboard, single/double click and precise graph focus passed");
    }

    private void selectIssue(UUID issue) throws Exception {
        int row = fx(() -> {
            var table = table();
            for (int i = 0; i < table.getItems().size(); i++) {
                if (((Issue) table.getItems().get(i)).id().equals(issue)) {
                    table.getSelectionModel().select(i);
                    table.scrollTo(i);
                    return i;
                }
            }
            throw new AssertionError("Missing issue");
        });
        Thread.sleep(160);
        change(() -> table().lookupAll(".table-row-cell").stream().filter(n -> n instanceof TableRow<?> r && r.getIndex() == row)
                .map(n -> (CheckBox) n.lookup(".check-box")).filter(Objects::nonNull).findFirst().orElseThrow().fire());
    }

    private StepSpec spec(int row) { return (StepSpec) table().getItems().get(row); }

    private void preview() throws Exception {
        selectIssue(demo.issue());
        selectIssue(flow.draw.issues().getFirst());
        press("更新预案 (2)");
        until(() -> window.active() instanceof PlanTab && table() != null && table().getItems().size() == 2);
        change(() -> {
            check(spec(0).base().equals(demo.page()), "Selection order");
            pick("前置 TOP").getSelectionModel().selectLast();
            table().getSelectionModel().select(1);
            pick("处理方式").getSelectionModel().selectLast();
            pick("前置 左臂袖章").getSelectionModel().selectLast();
        });
        pair("preview");
        // Submit contradictory waits through the real preview command. No rows are inserted into the UI.
        change(() -> {
            var page = spec(0);
            var frame = spec(1);
            var cyclic = new StepSpec(frame.id(), frame.base(), frame.work(), frame.issues(),
                    List.of(new Requirement(null, page.id()), frame.inputs().getLast()));
            ((PlanTab) window.active()).editor().preview(List.of(page, cyclic));
        });
        until(() -> window.active().status.getText().contains("尚未创建"));
        check(ok(runtime.plans().list(new Window(query(), 0, 40, null))).items().isEmpty(), "Cycle wrote plan");
        pair("cycle");
        press("预览顺序");
        until(() -> !button("确认创建").isDisabled());
        change(() -> {
            check(spec(0).work() == Work.GENERATE && spec(1).work() == Work.REPLACE, "Topological order");
            check(spec(1).inputs().getFirst().predecessor().equals(spec(0).id()), "Wrong predecessor");
            check(flow.role.equals(spec(0).inputs().getLast().existing()), "Role v2");
            table().getSelectionModel().select(1);
        });
        pair("order");
        press("确认创建");
        until(() -> window.active().root.lookup("#plan-steps") != null && table().getItems().size() == 2);
        flow.plan = fx(() -> window.active().location().plan());
        var confirmed = flow.read().ordered();
        check(confirmed.getLast().state() == StepState.WAITING, "Waiting");
        var tab = fx(window::active);
        ok(fx(() -> window.host.open(EvidenceViews.plan(demo.session(), flow.plan, confirmed.getLast().spec().id()))));
        until(() -> tab == window.active() && table().getSelectionModel().getSelectedIndex() == 1);
        pair("steps");
        press("查看依赖图");
        until(() -> window.active() instanceof GraphTab graph && graph.ready());
        change(() -> window.host.panes().right(true));
        until(() -> window.active() instanceof GraphTab graph && graph.ready()
                && graph.inspector().lookup("#graph-step") instanceof Button btn && btn.isVisible()
                && btn.getText().equals("页面换图 · 等待前置"));
        change(() -> ((Button) ((GraphTab) window.active()).inspector().lookup("#graph-step")).fire());
        until(() -> tab == window.active() && table().getSelectionModel().getSelectedIndex() == 1);
        var missing = fx(() -> window.host.open(EvidenceViews.plan(demo.session(), flow.plan, UUID.randomUUID())))
                .toCompletableFuture().join();
        check(missing.status() == Status.FAILED && fx(window::active) == tab, "Wrong step stole focus");
        window.open(EvidenceViews.at(View.PLAN, demo.session(), null));
        until(() -> !table().getItems().isEmpty());
        pair("list");
    }

    private void invalidGenerate() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var host = fx(() -> {
            var workbench = new FxWorkbench(runtime);
            workbench.register(List.of(), List.of(), List.of(new EvidenceViews(runtime, workbench), new TabProvider() {
                @Override public Set<View> views() { return Set.of(View.GENERATE); }
                @Override public WorkspaceTab create(Location target) {
                    calls.incrementAndGet();
                    throw new AssertionError("Invalid route reached the generation provider");
                }
            }));
            new javafx.scene.Scene(workbench.root(), 1280, 800);
            workbench.root().applyCss();
            workbench.refreshSession();
            return workbench;
        });
        try {
            var step = flow.read().ordered().getFirst();
            var at = EvidenceViews.plan(demo.session(), flow.plan, step.spec().id());
            ok(fx(() -> host.open(at)));
            var tabs = fx(() -> (TabPane) host.root().lookup(".tab-pane"));
            var original = fx(() -> tabs.getSelectionModel().getSelectedItem());
            var other = ok(runtime.queries().detail(query(), flow.keep)).effective().stream()
                    .filter(link -> link.use() == Use.SOURCE).findFirst().orElseThrow().input();
            check(!other.asset().equals(flow.shot.asset()), "Fixture needs a second valid shot");
            var invalid = new Location(View.GENERATE, demo.session(), other.asset(), other, null, null,
                    null, null, null, null, flow.plan, step.spec().id());
            var rejected = fx(() -> host.open(invalid)).toCompletableFuture().get();
            check(rejected.status() == Status.FAILED && rejected.problem().code() == Code.STATE_CONFLICT
                    && calls.get() == 0 && fx(() -> tabs.getSelectionModel().getSelectedItem() == original
                    && tabs.getTabs().size() == 1), "Generation route stole focus or created a tab");
            ok(fx(() -> host.open(at)));
            check(step.equals(flow.read().ordered().getFirst()), "Route changed the step");
            System.out.println("Rejected another shot before provider creation, retained selected tab and step");
        } finally { change(host::close); }
    }

    private String diagnostic() {
        return ((Label) window.active().root.lookup("#export-preflight")).getText();
    }

    private void screen(int w, int h) throws Exception {
        var stage = window.stage;
        change(() -> {
            stage.setWidth(w + stage.getWidth() - stage.getScene().getWidth());
            stage.setHeight(h + stage.getHeight() - stage.getScene().getHeight());
        });
        Thread.sleep(400);
        var actual = fx(() -> (int) stage.getScene().getWidth() + "x" + (int) stage.getScene().getHeight());
        System.out.println("Requested " + w + "x" + h + ", actual " + actual);
        if (actual.equals(w + "x" + h)) pair("issues-" + actual);
    }

    private List<Issue> causes(Ref output) {
        return ok(runtime.dependencies().impacts(new Window(query(), 0, 40, null), output)).items().stream()
                .flatMap(i -> i.causes().stream()).filter(i -> i.output().equals(output)).toList();
    }

    private void review() throws Exception {
        window.open(EvidenceViews.at(View.IMPACT, demo.session(), null));
        press("核实导出资源");
        until(() -> diagnostic().contains("已核实 2 页原件") && !table().getItems().isEmpty());
        change(() -> window.active().refresh());
        until(() -> !table().getItems().isEmpty());
        check(fx(() -> diagnostic().contains("正式导出时会重新核实")), "Refresh erased success");
        pair("verified");

        var page = ok(runtime.queries().detail(query(), demo.page()));
        var edit = new Swap(demo.page(), page.linkRevision(), List.of(
                new SlotChange(Position.TOP, demo.frame(), flow.keep),
                new SlotChange(Position.BOTTOM, flow.keep, demo.frame())), List.of(), null, "对调画格");
        var command = new Write(demo.session(), new OperationId(UUID.randomUUID()), null,
                new DraftMark(new DraftId(UUID.randomUUID()), 0), null);
        var saved = ok(runtime.commands().replaceSlots(command, edit));
        ok(runtime.acknowledge(runtime.session(), saved.key(), Status.OK));
        var output = saved.versions().getFirst().saved();
        until(() -> diagnostic().contains("重新核实导出资源") && !diagnostic().contains("已核实")
                && table().getItems().stream().anyMatch(i -> ((Issue) i).output().equals(output)));
        pair("expired");
        size(880, 640);
        pair("expired-compact");
        size(1280, 800);
        press("核实导出资源");
        until(() -> diagnostic().contains("已核实 2 页原件"));
        window.open(EvidenceViews.at(View.TRACE, demo.session(), demo.frame()));
        window.open(EvidenceViews.at(View.IMPACT, demo.session(), null));
        check(fx(() -> diagnostic().isEmpty()), "Reactivation reused an old result");

        var inputs = ok(runtime.queries().detail(query(), flow.shot)).effective();
        var scene = inputs.stream().filter(l -> l.use() == Use.SCENE).findFirst().orElseThrow().input();
        var script = inputs.stream().filter(l -> l.use() == Use.SCRIPT).findFirst().orElseThrow().input();
        var before = ok(runtime.queries().detail(query(), script));
        text(runtime, demo.session(), Kind.SCRIPT, script, "退潮前后 · 穿过旧邮局和北岸防波堤的夜班邮差与守灯人重逢的那一天",
                "再次重逢。", before.effective().toArray(Link[]::new));
        var usage = ok(runtime.dependencies().usage(query(), scene.asset()));
        var plain = new Write(demo.session(), new OperationId(UUID.randomUUID()), null, null, null);
        var disabled = ok(runtime.versions().setActive(plain, scene, true, false, usage.revision()));
        ok(runtime.acknowledge(runtime.session(), disabled.key(), Status.OK));
        var reasons = causes(demo.frame());
        check(reasons.size() == 3 && reasons.stream().anyMatch(i -> i.kind() == IssueKind.DISABLED)
                && reasons.stream().anyMatch(i -> i.kind() == IssueKind.CHANGED), "Three distinct causes");
        var single = causes(output).stream().filter(i -> i.actual().equals(demo.role())).findFirst().orElseThrow();
        var scope = new ArrayList<>(reasons);
        scope.add(single);
        change(() -> window.host.plan(scope));
        until(() -> window.active() instanceof PlanTab && table() != null && table().getItems().size() == 2);
        change(() -> {
            pick("处理方式").getSelectionModel().selectLast();
            pick("前置 左臂袖章").getSelectionModel().selectLast();
            table().getSelectionModel().select(1);
            pick("前置 BOTTOM").getSelectionModel().selectLast();
        });
        press("预览顺序");
        until(() -> !button("确认创建").isDisabled());
        var chosen = fx(() -> List.of(spec(0), spec(1)));
        check(chosen.getFirst().issues().size() == 3 && chosen.getLast().issues().size() == 1
                && chosen.getFirst().work() == Work.GENERATE && flow.role.equals(chosen.getFirst().inputs().getLast().existing())
                && chosen.getFirst().id().equals(chosen.getLast().inputs().getLast().predecessor()), "Wrong draft");
        var editor = fx(window::active);
        screen(1440, 900);
        screen(1920, 1080);
        size(1280, 800);
        pair("issues");
        size(880, 640);
        pair("compact");
        size(1280, 800);
        var paths = new HashSet<Set<Edge>>();
        for (var issue : scope) {
            int index = issue == single ? 1 : 0;
            change(() -> {
                table().getSelectionModel().select(index);
                var path = (Button) editor.root.lookup("#plan-path-" + issue.id());
                check(path.getAccessibleText().contains(ImpactTab.kind(issue.kind())), "Wrong graph control");
                path.fire();
            });
            until(() -> window.active() instanceof GraphTab g && g.ready() && issue.output().equals(g.selected));
            var graph = fx(() -> (GraphTab) window.active());
            var expected = ok(runtime.graph().highlight(query(), issue.id(), issue.revision(), fx(() -> graph.scene.revision())));
            check(!expected.isEmpty() && paths.add(expected) && fx(() -> graph.marked.equals(expected)
                    && graph.scene.edges().containsAll(expected)), "Wrong or partial path for " + issue.actual());
            if (issue.kind() == IssueKind.DISABLED) pair("path");
            window.open(EvidenceViews.at(View.PLAN, demo.session(), null));
            until(() -> !button("确认创建").isDisabled());
            check(fx(() -> window.active() == editor && !button("确认创建").isDisabled()
                    && chosen.equals(table().getItems()) && table().getSelectionModel().getSelectedIndex() == index),
                    "Returning from graph lost selection, inputs or preview");
        }
        change(() -> ((Button) editor.root.lookup("#plan-path-" + single.id())).fire());
        until(() -> window.active() instanceof GraphTab g && g.ready());
        var restore = new Write(demo.session(), new OperationId(UUID.randomUUID()), null, null, null);
        var restored = ok(runtime.versions().setActive(restore, scene, false, true,
                ok(runtime.dependencies().usage(query(), scene.asset())).revision()));
        ok(runtime.acknowledge(runtime.session(), restored.key(), Status.OK));
        window.open(EvidenceViews.at(View.PLAN, demo.session(), null));
        until(() -> button("确认创建").isDisabled() && editor.root.lookupAll(".label").stream()
                .anyMatch(n -> n instanceof Label l && l.getText().contains("请重新预览")));
        check(fx(() -> chosen.equals(table().getItems())), "Stale preview lost inputs");
        check(ok(runtime.plans().list(new Window(query(), 0, 40, null))).items().isEmpty(), "Graph wrote a plan");
        System.out.println("Verified diagnostic expiry, single and merged paths, retained inputs and preview");
    }

    private void verifyAndExecute(Path project) throws Exception {
        var first = flow.read().ordered().getFirst().spec();
        var location = EvidenceViews.plan(demo.session(), flow.plan, first.id());
        var port = runtime.queries();
        var image = (ImageContent) ok(port.detail(query(), demo.frame())).content();
        var path = project.resolve("resources").resolve(image.resource().value().toString());
        var saved = Files.move(path, project.getParent().resolve("held.png"));
        window.open(location);
        var stepTab = fx(window::active);
        window.open(EvidenceViews.at(View.IMPACT, demo.session(), null));
        press("核实导出资源");
        until(() -> ((Label) window.active().root.lookup("#export-preflight")).getText().contains("上格")
                && !table().getItems().isEmpty() && table().getItems().stream()
                .anyMatch(i -> ((Issue) i).kind() == IssueKind.BROKEN));
        change(() -> {
            for (int i = 0; i < table().getItems().size(); i++) {
                if (((Issue) table().getItems().get(i)).kind() == IssueKind.BROKEN) {
                    table().getSelectionModel().select(i);
                    return;
                }
            }
            throw new AssertionError("Missing broken entry");
        });
        until(() -> window.active().status.getText().contains("恢复原件"));
        pair("broken");
        window.open(location);
        until(() -> window.active() == stepTab && ((Step) table().getItems().getFirst()).state() == StepState.BLOCKED);
        pair("blocked");
        window.open(EvidenceViews.at(View.IMPACT, demo.session(), null));
        until(() -> window.active().status.getText().contains("恢复原件"));
        Files.move(saved, path);
        press("重新核实");
        until(() -> !window.active().deliveryBusy() && !table().getItems().isEmpty()
                && table().getItems().stream().noneMatch(i -> ((Issue) i).kind() == IssueKind.BROKEN));
        window.open(location);
        flow.report(first, Fact.STARTED);
        var adoption = flow.candidate();
        flow.report(first, Fact.READY_TO_ACCEPT);
        until(() -> ((Step) table().getItems().getFirst()).state() == StepState.AWAITING_ACCEPTANCE);
        pair("pending");
        var write = new Write(demo.session(), new OperationId(UUID.randomUUID()), null, null, first.id());
        var adopted = ok(runtime.candidates().adopt(write, adoption));
        ok(runtime.acknowledge(Optional.of(demo.session()), adopted.key(), Status.OK));
        until(() -> ((Step) table().getItems().getLast()).state() == StepState.READY);
        change(() -> table().getSelectionModel().select(1));
        press("开始换图");
        until(() -> !window.active().deliveryBusy() && ((Step) table().getItems().getLast()).state() == StepState.RUNNING);
        check(ok(port.detail(query(), demo.page())).info().current().equals(demo.page()), "Unconfirmed replacement");
        {
            press("核对换图");
            until(() -> javafx.stage.Window.getWindows().stream().anyMatch(w -> w.getScene().getRoot() instanceof DialogPane));
            change(() -> {
                var pane = javafx.stage.Window.getWindows().stream().map(w -> w.getScene().getRoot())
                        .filter(DialogPane.class::isInstance).map(DialogPane.class::cast).findFirst().orElseThrow();
                ((Button) pane.lookupButton(ButtonType.YES)).fire();
            });
            until(() -> !window.active().deliveryBusy() && ((Step) table().getItems().getLast()).state() == StepState.DONE);
        }
        var page = (PageLayout) ok(port.detail(query(), flow.read().ordered().getLast().result())).content();
        check(page.slots().getFirst().frame().equals(adopted.versions().getFirst().saved())
                && page.slots().getLast().frame().equals(flow.keep), "Unselected frame changed");
        pair("completed");
        size(880, 640);
        pair("compact");
        System.out.println("Feedback, image break, recheck, formal adoption and slot replacement passed");
    }

    public static void main(String[] args) throws Exception {
        var home = Files.createTempDirectory("panelweft-plans-");
        var project = home.resolve("潮汐邮局");
        var b = new CandidateFixture();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try (var runtime = new ProjectRuntime(home.resolve("index"), CandidateFixture.migrations(), b)) {
            var demo = DemoProject.seedForUpdate(runtime, project);
            var probe = new PlanProbe(runtime, b, demo, Path.of(args[0]));
            try {
                probe.size(1280, 800);
                if (args.length == 2 && "--review".equals(args[1])) {
                    probe.review();
                    return;
                }
                probe.form();
                probe.preview();
                probe.invalidGenerate();
                probe.size(1360, 768);
                probe.verifyAndExecute(project);
            } finally { probe.window.close(); }
        } finally { Platform.exit(); }
    }
}

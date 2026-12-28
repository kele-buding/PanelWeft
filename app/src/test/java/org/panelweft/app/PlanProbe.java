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
        change(() -> {
            stage.setWidth(w + stage.getWidth() - stage.getScene().getWidth());
            stage.setHeight(h + stage.getHeight() - stage.getScene().getHeight());
        });
        until(() -> stage.getScene().getWidth() == w && stage.getScene().getHeight() == h);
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
        until(() -> tree.getExpandedItemCount() == 3);
        change(() -> {
            tree.requestFocus();
            tree.getSelectionModel().select(1);
            tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.DOWN, false, false, false, false));
            check(tree.getSelectionModel().getSelectedIndex() == 2, "Keyboard selection");
            var nav = window.host.root().lookupAll(".button").stream().filter(Button.class::isInstance)
                    .map(Button.class::cast).filter(b -> "资产依赖图".equals(b.getAccessibleText())).findFirst().orElseThrow();
            nav.fire();
        });
        until(() -> window.active() instanceof GraphTab tab && tab.ready() && tab.exact.equals(demo.page()));
        change(() -> {
            check(tree == window.host.panes().tools.lookup(".tree-view") && search.getText().equals("岸与桥"), "Tree recreated");
            tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.UP, false, false, false, false));
            check(tree.getSelectionModel().getSelectedIndex() == 1, "Up");
            tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.DOWN, false, false, false, false));
            tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
        });
        until(() -> window.active() instanceof TraceTab && window.active().exact.equals(demo.page()));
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
        press("依赖图");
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
                probe.form();
                probe.preview();
                probe.size(1360, 768);
                probe.verifyAndExecute(project);
            } finally { probe.window.close(); }
        } finally { Platform.exit(); }
    }
}

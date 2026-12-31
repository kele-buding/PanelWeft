package org.panelweft.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Control;
import javafx.scene.control.ListView;
import javafx.scene.control.Label;
import javafx.scene.control.MenuBar;
import javafx.scene.control.TextField;
import javafx.scene.image.ImageView;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.generation.page.*;
import org.panelweft.ui.*;

import static java.util.UUID.randomUUID;
import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Desktop-only probe. Register the real provider in a test composition, never in production navigation. */
public final class PageWorkbenchProbe {
    private final ProjectRuntime runtime;
    private final Session session;
    private final FxWorkbench host;
    private final Stage stage = new Stage();
    private final Path out;
    private final PageQueryGate gate;
    private final AtomicReference<Throwable> failure = new AtomicReference<>();

    private PageWorkbenchProbe(ProjectRuntime runtime, Session session, PageQueryGate gate, Path out) {
        Thread.currentThread().setUncaughtExceptionHandler((thread, error) -> {
            error.printStackTrace();
            failure.compareAndSet(null, error);
        });
        this.runtime = runtime;
        this.session = session;
        this.gate = gate;
        this.out = out;
        host = new FxWorkbench(runtime);
        runtime.onLeave(host::prepareLeave, host::refreshSession);
        var evidence = new EvidenceViews(runtime, host);
        var service = new PageEditService(gate, runtime.structures(), runtime.commands(), runtime.drafts());
        var tools = new PageTools(new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands()),
                new PageOrderService(runtime.structures(), runtime.drafts()),
                new ExportPreflightService(runtime.queries(), runtime.resources()),
                new ExportService(runtime.platform(), runtime.resources()), runtime.commands(), runtime.drafts());
        host.register(evidence.navigation(), evidence.panels(), List.of(new StartViews(runtime, host), evidence,
                new PageTabProvider(service, runtime.queries(), runtime.resources(), host, tools, 800, 5000)));
        var scene = new Scene(host.root(), 1280, 720);
        scene.getStylesheets().add(Objects.requireNonNull(getClass().getResource("workbench.css")).toExternalForm());
        stage.setScene(scene);
        stage.setTitle("PanelWeft");
        stage.show();
        host.refreshSession();
    }

    private WorkspaceTab tab() {
        return (WorkspaceTab) host.tabs().getSelectionModel().getSelectedItem().getUserData();
    }

    private Control control(String id) {
        return (Control) Objects.requireNonNull(tab().content().lookup("#page-" + id), id);
    }

    private TextField name() { return (TextField) control("name"); }
    private Query query() { return new Query(session, randomUUID()); }

    private void open(Location at, String expected) throws Exception {
        ok(fx(() -> host.open(at)));
        until(() -> expected.equals(name().getText()));
        until(() -> images().size() == 2);
    }

    private List<ImageView> images() {
        return tab().content().lookupAll(".image-view").stream().filter(ImageView.class::isInstance)
                .map(ImageView.class::cast).filter(image -> image.getImage() != null)
                .sorted(Comparator.comparingDouble(image -> image.getBoundsInParent().getMinY())).toList();
    }

    private void capture(String label, int width, int height) throws Exception {
        size(stage, width, height);
        for (var theme : Theme.values()) {
            change(() -> host.themes().set(theme));
            snapshot(stage, theme.name().toLowerCase(Locale.ROOT) + "-" + label + "-" + width);
            change(() -> {
                var pictures = images();
                check(pictures.size() == 2 && pictures.getFirst().getBoundsInParent().getMaxY()
                        < pictures.getLast().getBoundsInParent().getMinY(), "Overlapping slot previews");
                var sheet = pictures.getFirst().getParent();
                var page = sheet.localToScene(sheet.getLayoutBounds());
                check(page.getMinX() >= 0 && page.getMaxX() <= width + 1 && page.getMinY() >= 0
                        && page.getMaxY() <= height + 1 && page.getWidth() > 0, "Clipped sheet " + page);
                for (var id : List.of("name", "layout", "save", "draft", "undo", "redo", "order", "swap", "export")) {
                    var control = control(id);
                    if (!control.isVisible()) continue;
                    var bounds = control.localToScene(control.getLayoutBounds());
                    check(bounds.getMinX() >= 0 && bounds.getMaxX() <= width + 1 && bounds.getWidth() > 0,
                            "Control outside " + width + " px window: " + id + " " + bounds);
                    if (control instanceof Button button) {
                        check(button.getWidth() >= button.prefWidth(-1) - 1, "Clipped button " + id);
                    }
                }
            });
        }
    }

    private void snapshot(Stage target, String label) throws Exception {
        var image = fx(() -> raster(target.getScene().snapshot(null)));
        check(ImageIO.write(image, "png", out.resolve(label + ".png").toFile()), "Cannot write probe snapshot");
    }

    private void inspectHistory(Location pinned, String original, DraftHead head) throws Exception {
        open(pinned, original);
        change(() -> {
            check(tab().location().exact().equals(pinned.exact()) && tab().location().draft() == null,
                    "Historical tab identity");
            check(!tab().dirty() && tab().enabled().isEmpty(), "Historical actions");
            String version = ((Label) control("version")).getText();
            check(version.contains("V1") && version.contains("V2") && version.contains("只读"), "Historic label");
            for (var id : List.of("name", "layout", "save", "draft", "undo", "redo", "order", "swap", "export")) {
                check(control(id).isDisabled(), "Historical control still editable " + id);
            }
            var bar = (MenuBar) host.root().lookup(".menu-bar");
            var menu = bar.getMenus().stream().filter(m -> "编辑".equals(m.getText())).findFirst().orElseThrow();
            check(menu.getItems().stream().allMatch(item -> item.isDisable() && item.getAccelerator() != null),
                    "Workbench keyboard actions must be disabled for an exact page");
        });
        for (TabAction action : TabAction.values()) {
            var result = fx(() -> tab().execute(action)).toCompletableFuture().get(10, TimeUnit.SECONDS);
            check(result.status() != Status.OK, "Historical action accepted " + action);
        }
        check(ok(runtime.drafts().list(new Window(query(), 0, 100, null), pinned.asset())).items().equals(List.of(head)),
                "Reading history changed a draft");
        capture("history", 865, 592);
    }

    private void verifySave(Location current, DraftHead head) throws Exception {
        open(current, "潮汐草稿");
        var writer = (PageTab) fx(this::tab);
        var observed = new AtomicReference<String>();
        change(() -> writer.onChanged(() -> {
            host.updateDirty();
            observed.set(writer.displayTitle() + "/" + writer.dirty() + "/" + writer.enabled().contains(TabAction.SAVE));
        }));
        check(fx(() -> writer.dirty() && writer.location().draft().equals(head.id())
                && !name().isDisabled()), "Current draft was not restored");
        capture("editor", 1280, 720);
        capture("editor", 720, 560);
        change(() -> name().setText("灯塔与栈桥"));
        check("灯塔与栈桥/true/true".equals(observed.get()), "Editor input did not refresh host actions");
        var saving = fx(() -> tab().execute(TabAction.SAVE));
        var saved = gate.received.get(10, TimeUnit.SECONDS);
        check("灯塔与栈桥/true/false".equals(observed.get()), "Save not disabled while binding");
        check(!saving.toCompletableFuture().isDone(), "Save should await its page detail");
        change(() -> {
            check(!name().isDisabled(), "Editing disabled during save");
            name().setText("退潮之前");
        });
        gate.release();
        ok(saving);
        check(fx(() -> writer.dirty() && name().getText().equals("退潮之前")), "Late detail replaced fresh input");
        check(ok(runtime.queries().detail(query(), saved)).name().equals("灯塔与栈桥"), "Wrong saved snapshot");

        Draft later = null;
        for (int i = 0; i < 100 && later == null; i++) {
            later = ok(runtime.drafts().read(query(), head.id())).filter(d -> saved.equals(d.head().base())).orElse(null);
            if (later == null) Thread.sleep(50);
        }
        check(later != null && later.head().sequence() > head.sequence()
                && ((PageEdit) later.edit()).name().equals("退潮之前"), "Autosave lost the newer input");
        until(() -> !control("save").isDisabled());
        change(() -> ((Button) control("save")).fire());
        until(() -> !writer.dirty() && !name().isDisabled());
        check("退潮之前/false/false".equals(observed.get()), "Bound editor did not notify host");
        var summary = ok(runtime.queries().summary(query(), current.asset()));
        check(summary.name().equals("退潮之前") && summary.versionCount() == 4, "Unexpected page history");
        check(ok(runtime.drafts().read(query(), head.id())).isEmpty(), "Committed draft still present");
        open(current, "退潮之前");
        check(fx(() -> writer == tab() && host.tabs().getTabs().size() == 2), "Duplicate current editor");
        ExportDialogProbe.verify(stage, host.themes(), () -> ((Button) control("export")).fire(),
                ok(runtime.platform().exportDirectory(session)), out);
    }

    private void verify(Ref first, String original, DraftHead head) throws Exception {
        var pinned = EvidenceViews.at(View.PAGE, session, first);
        var current = new Location(View.PAGE, session, first.asset(), null, null, null,
                null, null, null, null, null, null);
        inspectHistory(pinned, original, head);
        var history = fx(this::tab);
        verifySave(current, head);
        open(pinned, original);
        until(() -> ((Label) control("version")).getText().contains("V4"));
        check(fx(() -> history == tab() && !tab().dirty() && tab().enabled().isEmpty()), "Reused wrong page");
        if (failure.get() != null) throw new AssertionError("Uncaught JavaFX error", failure.get());
        System.out.println("PASS history, disabled commands, restore, delayed detail, autosave, toolbar save, "
                + "distinct tabs, both themes and 720/865/1280 px scenes");
    }

    private Stage tool(String action, String id) throws Exception {
        until(() -> !control(action).isDisabled());
        Platform.runLater(() -> ((Button) control(action)).fire());
        until(() -> owned(stage) != null && owned(stage).getScene().lookup("#" + id) != null);
        return fx(() -> owned(stage));
    }

    private void submit(Stage dialog, String id) throws Exception {
        until(() -> !node(dialog, "#" + id).isDisabled());
        snapshot(dialog, id);
        click(dialog, "#" + id);
        until(() -> !dialog.isShowing());
    }

    private void verifyTools(Ref first) throws Exception {
        var current = new Location(View.PAGE, session, first.asset(), null, null, null,
                null, null, null, null, null, null);
        open(current, "退潮之前");
        var before = ok(runtime.structures().order(query(), OrderKind.PAGES));
        var order = tool("order", "order-list");
        until(() -> !node(order, "#order-down").isDisabled());
        click(order, "#order-down");
        submit(order, "order-submit");
        var after = ok(runtime.structures().order(query(), OrderKind.PAGES));
        check(before.members().reversed().equals(after.members()), "Page order did not persist");

        var old = ok(runtime.queries().summary(query(), first.asset())).current();
        var original = (PageLayout) ok(runtime.queries().detail(query(), old)).content();
        var swap = tool("swap", "swap-top-asset");
        change(() -> ((ComboBox<?>) node(swap, "#swap-top-asset")).getSelectionModel().selectFirst());
        until(() -> !((ComboBox<?>) node(swap, "#swap-top-version")).getItems().isEmpty());
        change(() -> ((ComboBox<?>) node(swap, "#swap-top-version")).getSelectionModel().selectFirst());
        click(swap, "#swap-preview");
        submit(swap, "swap-submit");
        until(() -> ((Label) control("version")).getText().contains("V5"));
        var latest = ok(runtime.queries().summary(query(), first.asset())).current();
        var updated = (PageLayout) ok(runtime.queries().detail(query(), latest)).content();
        check(!original.slots().getFirst().equals(updated.slots().getFirst())
                && original.slots().getLast().equals(updated.slots().getLast()), "Wrong slot changed");
        System.out.println("PASS PageTab order, replacement preview, top slot only, rebound V5");
    }

    private Button pickerButton() {
        return tab().content().lookupAll(".button").stream().filter(Button.class::isInstance)
                .map(Button.class::cast).filter(b -> b.getText().contains("选择")).findFirst().orElse(null);
    }

    private void checkFramePicker(Ref expected) throws Exception {
        ok(fx(() -> host.open(EvidenceViews.at(View.PAGE, session, null))));
        until(() -> !name().isDisabled() && pickerButton() != null);
        change(() -> {
            name().setText("第 101 张画格");
            Platform.runLater(pickerButton()::fire);
        });
        until(() -> owned(stage) != null);
        var picker = fx(() -> owned(stage));
        var results = fx(() -> (ListView<?>) node(picker, "#frame-results"));
        var versions = fx(() -> (ComboBox<?>) node(picker, "#frame-versions"));
        until(() -> results.getItems().size() >= 101);
        change(() -> {
            check(results.getItems().get(100).toString().contains("F101"), "Wrong second batch");
            var search = (TextField) node(picker, "#frame-search");
            search.setText("F101");
            search.fireEvent(new javafx.event.ActionEvent());
        });
        until(() -> results.getItems().size() == 1);
        change(() -> results.getSelectionModel().selectFirst());
        until(() -> versions.getItems().size() == 2);
        change(() -> versions.getSelectionModel().selectLast());
        snapshot(picker, "frame-picker");
        change(() -> {
            picker.getScene().getRoot().lookupAll(".button").stream().filter(Button.class::isInstance)
                    .map(Button.class::cast).filter(b -> "选用此版".equals(b.getText())).findFirst().orElseThrow().fire();
        });
        until(() -> !picker.isShowing() && images().size() == 1 && tab().enabled().contains(TabAction.SAVE));
        ok(fx(() -> tab().execute(TabAction.SAVE)));
        var id = fx(() -> tab().location().asset());
        var current = ok(runtime.queries().summary(query(), id)).current();
        var page = (PageLayout) ok(runtime.queries().detail(query(), current)).content();
        check(page.slots().getFirst().frame().equals(expected), "Frame picker silently upgraded a historical version");
        System.out.println("PASS 101st frame, name search, explicit historical version, new page");
    }

    private static Ref addFrames(ProjectRuntime runtime, Session session, Path base) throws Exception {
        var png = base.resolve("缩图.png");
        check(ImageIO.write(SampleProject.draw(1), "png", png.toFile()), "Could not stage source");
        Ref first = null;
        for (int n = 1; n <= 101; n++) {
            var image = ok(runtime.resources().prepare(session, png));
            var saved = ok(runtime.commands().importImage(new Write(session, new OperationId(randomUUID()),
                    null, null, null), new ImportImage(randomUUID(), Kind.FRAME, image.image().id(),
                    image.preparation(), String.format(Locale.ROOT, "F%03d", n), null, null, true)));
            ok(runtime.acknowledge(runtime.session(), saved.key(), Status.OK));
            first = saved.versions().getFirst().saved();
        }
        check(ImageIO.write(SampleProject.draw(2), "png", png.toFile()), "Could not stage revision");
        var second = ok(runtime.resources().prepare(session, png));
        var saved = ok(runtime.commands().save(new Write(session, new OperationId(randomUUID()), null,
                new DraftMark(new DraftId(randomUUID()), 1), null), new AssetEdit(Kind.FRAME, first, 0L,
                "F101", new ImageContent(second.image().id()), List.of(), second.preparation(), null, null)));
        ok(runtime.acknowledge(runtime.session(), saved.key(), Status.OK));
        return first;
    }

    public static void main(String[] args) throws Exception {
        Path out = Files.createDirectories(Path.of(args[0]));
        Path base = Files.createTempDirectory("panelweft-page-");
        Platform.startup(() -> Platform.setImplicitExit(false));
        try (var runtime = ProjectRuntime.production(base.resolve("catalog"))) {
            var sample = SampleProject.seed(runtime, base.resolve("潮汐邮局"), false);
            var session = sample.session();
            var first = sample.page();
            var original = ok(runtime.queries().detail(new Query(session, randomUUID()), first));
            var layout = (PageLayout) original.content();
            var editor = new DraftId(randomUUID());
            var write = new Write(session, new OperationId(randomUUID()), null, new DraftMark(editor, 1), null);
            var receipt = ok(runtime.commands().savePage(write, new PageEdit(first, "岸边的来信", layout,
                    null, null, original.linkRevision(), null, null)));
            ok(runtime.acknowledge(runtime.session(), receipt.key(), Status.OK));
            var second = receipt.versions().getFirst().saved();
            var head = ok(runtime.drafts().put(session, new DraftMark(editor, 7),
                    new PageEdit(second, "潮汐草稿", layout, null, null, 0L, null, null)));
            var gate = new PageQueryGate(runtime.queries(), exact -> first.asset().equals(exact.asset())
                    && !first.equals(exact) && !second.equals(exact));
            var historicalFrame = addFrames(runtime, session, base);
            var probe = fx(() -> new PageWorkbenchProbe(runtime, session, gate, out));
            try {
                probe.verify(first, original.name(), head);
                probe.verifyTools(first);
                probe.checkFramePicker(historicalFrame);
                if (probe.failure.get() != null) throw new AssertionError("Uncaught JavaFX error", probe.failure.get());
            } finally {
                gate.release();
                change(() -> { probe.host.close(); probe.stage.hide(); });
            }
        } finally {
            Platform.exit();
        }
    }
}

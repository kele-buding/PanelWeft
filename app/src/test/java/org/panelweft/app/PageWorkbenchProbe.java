package org.panelweft.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Control;
import javafx.scene.control.DialogPane;
import javafx.scene.control.ListView;
import javafx.scene.control.Label;
import javafx.scene.control.MenuBar;
import javafx.scene.control.TextField;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import org.panelweft.api.*;
import org.panelweft.core.Results;
import org.panelweft.generation.page.*;
import org.panelweft.ui.*;

import static java.util.UUID.randomUUID;
import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Desktop-only probe. Register the real provider in a test composition, never in production navigation. */
public final class PageWorkbenchProbe {
    private static final class ReviewGate {
        final CompletableFuture<Void> read = new CompletableFuture<>();
        final CompletableFuture<Void> release = new CompletableFuture<>();
    }

    private static final class Commands extends PagePendingIntegrationTest.Faults {
        volatile ReviewGate delay;

        Commands(ProjectRuntime runtime) { super(runtime); }

        @Override public CompletionStage<Result<Order>> order(Query query, OrderKind kind) {
            var result = super.order(query, kind);
            var gate = delay;
            if (gate == null || kind != OrderKind.PAGES) return result;
            return result.thenCompose(order -> {
                gate.read.complete(null);
                return gate.release.thenApply(ignored -> order);
            });
        }
    }

    private final ProjectRuntime runtime;
    private final Commands commands;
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
        commands = new Commands(runtime);
        var service = new PageEditService(gate, commands, commands, runtime.drafts());
        var tools = new PageTools(new ReplacementService(runtime.queries(), runtime.dependencies(), commands),
                new PageOrderService(commands, runtime.drafts()),
                new ExportPreflightService(runtime.queries(), runtime.resources()),
                new ExportService(runtime.platform(), runtime.resources()), commands, runtime.drafts(), runtime.projects());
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
        var original = ok(runtime.pending(runtime.session())).stream()
                .filter(item -> item.key().action() == Action.SAVE_PAGE && head.id().equals(item.submitted().draft()))
                .findFirst().orElseThrow();
        check(fx(() -> writer.ownsPending(original)), "Page lost its undelivered original during binding");
        change(() -> {
            check(!name().isDisabled(), "Editing disabled during save");
            name().setText("退潮之前");
        });
        gate.release();
        ok(saving);
        check(ok(runtime.pending(runtime.session())).stream().noneMatch(item -> item.key().equals(original.key())),
                "Page did not confirm the bound save");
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

    private Stage movePage() throws Exception {
        var order = tool("order", "order-list");
        until(() -> !node(order, "#order-down").isDisabled());
        click(order, "#order-down");
        return order;
    }

    private Stage swapTop() throws Exception {
        var swap = tool("swap", "swap-top-asset");
        change(() -> {
            var selection = ((ComboBox<?>) node(swap, "#swap-top-asset")).getSelectionModel();
            selection.select(selection.getSelectedIndex() == 0 ? 1 : 0);
        });
        until(() -> !((ComboBox<?>) node(swap, "#swap-top-version")).getItems().isEmpty());
        change(() -> ((ComboBox<?>) node(swap, "#swap-top-version")).getSelectionModel().selectFirst());
        click(swap, "#swap-preview");
        return swap;
    }

    private void verifyTools(Ref first) throws Exception {
        var current = new Location(View.PAGE, session, first.asset(), null, null, null,
                null, null, null, null, null, null);
        open(current, "退潮之前");
        var before = ok(runtime.structures().order(query(), OrderKind.PAGES));
        submit(movePage(), "order-submit");
        var after = ok(runtime.structures().order(query(), OrderKind.PAGES));
        check(before.members().reversed().equals(after.members()), "Page order did not persist");

        var old = ok(runtime.queries().summary(query(), first.asset())).current();
        var original = (PageLayout) ok(runtime.queries().detail(query(), old)).content();
        submit(swapTop(), "swap-submit");
        until(() -> ((Label) control("version")).getText().contains("V5"));
        var latest = ok(runtime.queries().summary(query(), first.asset())).current();
        var updated = (PageLayout) ok(runtime.queries().detail(query(), latest)).content();
        check(!original.slots().getFirst().equals(updated.slots().getFirst())
                && original.slots().getLast().equals(updated.slots().getLast()), "Wrong slot changed");
        System.out.println("PASS PageTab order, replacement preview, top slot only, rebound V5");
    }

    private static void accessible(Button button) {
        var scene = button.getScene();
        var bounds = button.localToScene(button.getLayoutBounds());
        check(button.isVisible() && !button.isDisabled() && button.getWidth() + 1 >= button.prefWidth(-1)
                && button.getHeight() > 0 && bounds.getMinX() >= 0 && bounds.getMaxX() <= scene.getWidth() + 1
                && bounds.getMinY() >= 0 && bounds.getMaxY() <= scene.getHeight() + 1,
                "Unavailable or clipped button " + button.getText() + " " + bounds);
    }

    private void capturePending(Stage dialog, Button lookup, Button later, String action) throws Exception {
        size(dialog, 380, 420);
        for (var theme : Theme.values()) {
            change(() -> host.themes().set(theme));
            snapshot(dialog, theme.name().toLowerCase(Locale.ROOT) + "-" + action + "-pending-380");
            change(() -> {
                accessible(lookup);
                accessible(later);
                for (var control : List.of(lookup, later, (Label) node(dialog, "#page-operation-status"))) {
                    var rendered = (javafx.scene.text.Text) control.lookup(".text");
                    check(rendered != null && control.getText().equals(rendered.getText()),
                            "Pending action or message truncated: " + control.getText());
                }
                check("核对原提交".equals(lookup.getText()) && "稍后核对".equals(later.getText()),
                        "Missing pending actions");
            });
        }
    }

    private void switchTabs() throws Exception {
        change(() -> {
            check(stage.isShowing() && owned(stage) == null && !host.tabs().isDisabled(), "Project still blocked");
            var selection = host.tabs().getSelectionModel();
            var current = selection.getSelectedItem();
            selection.selectFirst();
            check(current != selection.getSelectedItem() && name().isDisabled(), "History tab inaccessible");
            selection.select(current);
            check(current == selection.getSelectedItem(), "Could not return to pending operation");
        });
    }

    private enum Exit { LATER, ESCAPE, CLOSE, DURING_LOOKUP }

    private void deferAndRecover(Stage dialog, String action, Exit exit) throws Exception {
        var writes = commands.writes;
        commands.pendingLookup = true;
        var submit = fx(() -> (Button) node(dialog, "#" + action + "-submit"));
        var later = fx(() -> (Button) ((DialogPane) dialog.getScene().getRoot()).lookupButton(ButtonType.CANCEL));
        until(() -> !submit.isDisabled());
        change(() -> {
            submit.fire();
            // Exercise window close and Escape before the submit callback can run.
            key(dialog.getScene().getRoot(), KeyCode.ESCAPE);
            dialog.fireEvent(new WindowEvent(dialog, WindowEvent.WINDOW_CLOSE_REQUEST));
            check(dialog.isShowing(), "Closed while writing " + action);
        });
        until(() -> !submit.isDisabled() && "核对原提交".equals(submit.getText()));
        var original = commands.key;
        var mark = commands.submitted;
        var reads = commands.lookups;
        change(submit::fire);
        until(() -> commands.lookups > reads && !submit.isDisabled() && !later.isDisabled());
        check(original.equals(commands.lastLookup) && commands.writes == writes + 1, "Retried " + action);
        if (exit == Exit.LATER || exit == Exit.DURING_LOOKUP) capturePending(dialog, submit, later, action);
        var late = new CompletableFuture<Result<Lookup>>();
        if (exit == Exit.DURING_LOOKUP) {
            var checked = commands.lookups;
            commands.lookup = late;
            change(submit::fire);
            until(() -> commands.lookups > checked && submit.isDisabled() && !later.isDisabled());
            commands.lookup = null;
        }
        change(() -> {
            switch (exit) {
                case ESCAPE -> key(dialog.getScene().getRoot(), KeyCode.ESCAPE);
                case CLOSE -> dialog.fireEvent(new WindowEvent(dialog, WindowEvent.WINDOW_CLOSE_REQUEST));
                case LATER, DURING_LOOKUP -> later.fire();
            }
        });
        until(() -> !dialog.isShowing() && owned(stage) == null);
        switchTabs();
        check(ok(fx(() -> tab().requestLeave())) == Leave.CLEAN, "Durable operation blocked clean project close");
        check(ok(runtime.pending(runtime.session())).stream().anyMatch(p ->
                original.equals(p.key()) && mark.equals(p.submitted())), "Lost operation " + action);
        commands.pendingLookup = false;
        var attempts = commands.lookups;
        until(() -> control("review-command").isVisible() && !control("review-command").isDisabled());
        if (exit == Exit.LATER || exit == Exit.DURING_LOOKUP) snapshot(stage, action + "-review-command-720");
        change(() -> {
            check(control(action).isDisabled(), "Pending command could be submitted again");
            var resume = (Button) control("review-command");
            stage.getScene().getRoot().layout();
            accessible(resume);
            resume.fire();
        });
        until(() -> commands.lookups > attempts && !control("review-command").isVisible()
                && !control(action).isDisabled() && !name().isDisabled());
        check(original.equals(commands.lastLookup) && commands.writes == writes + 1, "Reissued " + action);
        check(ok(runtime.pending(runtime.session())).stream().noneMatch(p -> original.equals(p.key())),
                "Receipt not acknowledged for " + action);
        if (exit == Exit.DURING_LOOKUP) {
            late.complete(Results.ok(new Lookup(original, Results.fail(Code.PENDING))));
            check(fx(() -> owned(stage) == null && !control("review-command").isVisible()
                    && !control(action).isDisabled()), "Late PENDING response restored an old command");
        }
        System.out.println("PASS " + action + " UNKNOWN, exit " + exit
                + ", tab switch, original receipt, acknowledged single write");
    }

    private void verifyPending(Ref first) throws Exception {
        commands.loseReply = true;
        for (var exit : List.of(Exit.LATER, Exit.ESCAPE, Exit.CLOSE)) {
            var before = ok(runtime.structures().order(query(), OrderKind.PAGES));
            deferAndRecover(movePage(), "order", exit);
            var after = ok(runtime.structures().order(query(), OrderKind.PAGES));
            check(before.revision() + 1 == after.revision() && before.members().reversed().equals(after.members()),
                    "Lost or repeated order change");
        }

        var old = ok(runtime.queries().summary(query(), first.asset()));
        var original = (PageLayout) ok(runtime.queries().detail(query(), old.current())).content();
        deferAndRecover(swapTop(), "swap", Exit.DURING_LOOKUP);
        until(() -> ((Label) control("version")).getText().contains("V6"));
        var latest = ok(runtime.queries().summary(query(), first.asset()));
        var updated = (PageLayout) ok(runtime.queries().detail(query(), latest.current())).content();
        check(old.versionCount() + 1 == latest.versionCount()
                && !original.slots().getFirst().equals(updated.slots().getFirst())
                && original.slots().getLast().equals(updated.slots().getLast()), "Lost or repeated top-slot change");
        commands.loseReply = false;
        System.out.println("PASS in-flight close guard, light/dark 380 px dialogs, late lookup ignored, rebound V6");
    }

    private Button pickerButton() {
        return tab().content().lookupAll(".button").stream().filter(Button.class::isInstance)
                .map(Button.class::cast).filter(b -> b.getText().contains("选择")).findFirst().orElse(null);
    }

    private void answerReview(ButtonType choice, int count) throws Exception {
        until(() -> owned(stage) != null && "重新核对页序".equals(owned(stage).getTitle()));
        if (choice == ButtonType.YES) snapshot(fx(() -> owned(stage)), "review-order-confirm");
        change(() -> {
            var pane = (DialogPane) owned(stage).getScene().getRoot();
            var message = ((Label) pane.getContent()).getText();
            check(message.contains(String.valueOf(count)) && message.contains(String.valueOf(count + 1)),
                    "Missing page count or append position: " + message);
            ((Button) pane.lookupButton(choice)).fire();
        });
        until(() -> owned(stage) == null);
    }

    private void expectOrderConflict() throws Exception {
        var conflict = fx(() -> tab().execute(TabAction.SAVE)).toCompletableFuture().get(10, TimeUnit.SECONDS);
        check(conflict.status() == Status.CHECK && conflict.problem().code() == Code.STRUCTURE_CONFLICT,
                "Expected a real page order conflict");
        until(() -> control("review-order").isVisible() && !control("review-order").isDisabled());
        check(fx(() -> control("save").isDisabled()), "Conflict permits a blind retry");
    }

    private void duringReview(Runnable action) throws Exception {
        var gate = new ReviewGate();
        commands.delay = gate;
        try {
            change(() -> ((Button) control("review-order")).fire());
            gate.read.get(10, TimeUnit.SECONDS);
            change(action);
        } finally {
            commands.delay = null;
            gate.release.complete(null);
        }
    }

    private Order reviewPageOrder() throws Exception {
        var id = fx(() -> tab().location().draft());
        change(() -> ((Button) control("draft")).fire());
        until(() -> !control("save").isDisabled());
        var prior = ok(runtime.drafts().read(query(), id)).orElseThrow();
        var original = (PageEdit) prior.edit();
        var external = ok(runtime.commands().savePage(new Write(session, new OperationId(randomUUID()), null,
                new DraftMark(new DraftId(randomUUID()), 1), null), new PageEdit(null, "外部新增页", original.layout(),
                original.orderRevision(), null, null, null, null)));
        ok(runtime.acknowledge(runtime.session(), external.key(), Status.OK));
        var order = ok(runtime.structures().order(query(), OrderKind.PAGES));
        expectOrderConflict();
        for (var theme : Theme.values()) {
            change(() -> host.themes().set(theme));
            snapshot(stage, theme.name().toLowerCase(Locale.ROOT) + "-review-order-conflict-720");
            change(() -> accessible((Button) control("review-order")));
        }
        change(() -> ((Button) control("review-order")).fire());
        answerReview(ButtonType.NO, order.members().size());
        until(() -> !control("review-order").isDisabled() && control("save").isDisabled());
        check(prior.equals(ok(runtime.drafts().read(query(), id)).orElseThrow()), "Cancellation changed the draft");

        duringReview(() -> {
            check(!name().isDisabled(), "Order review blocked typing");
            name().setText("核对中继续修改");
        });
        answerReview(ButtonType.YES, order.members().size());
        until(() -> !control("review-order").isVisible() && !control("save").isDisabled());
        check(fx(() -> id.equals(tab().location().draft()) && "核对中继续修改".equals(name().getText())),
                "Late review replaced newer input or switched drafts");
        var reviewed = ok(runtime.drafts().read(query(), id)).orElseThrow();
        check(reviewed.head().sequence() > prior.head().sequence() && reviewed.edit().equals(new PageEdit(null,
                "核对中继续修改", original.layout(), order.revision(), original.keepFrom(), null,
                original.sourceNote(), original.changeNote())), "Wrong order basis or draft content");
        check(order.equals(ok(runtime.structures().order(query(), OrderKind.PAGES))), "Review auto-published a page");
        return order;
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
        var before = reviewPageOrder();
        ok(fx(() -> tab().execute(TabAction.SAVE)));
        var id = fx(() -> tab().location().asset());
        var summary = ok(runtime.queries().summary(query(), id));
        var current = summary.current();
        var page = (PageLayout) ok(runtime.queries().detail(query(), current)).content();
        check(page.slots().getFirst().frame().equals(expected), "Frame picker silently upgraded a historical version");
        var after = ok(runtime.structures().order(query(), OrderKind.PAGES));
        check("核对中继续修改".equals(summary.name()) && after.members().size() == before.members().size() + 1
                && after.members().getLast().equals(id)
                && before.members().equals(after.members().subList(0, before.members().size())),
                "Explicit save lost the latest name or reordered existing pages");
        System.out.println("PASS 101st frame, name search, explicit historical version, new page");
        System.out.println("PASS order conflict, cancellation, typing during review, staged new basis, explicit append");
        closeDuringReview(page, before.revision(), after);
    }

    private void closeDuringReview(PageLayout layout, long staleRevision, Order current) throws Exception {
        var mark = new DraftMark(new DraftId(randomUUID()), 1);
        var edit = new PageEdit(null, "核对时关闭页稿", layout, staleRevision, null, null, null, null);
        ok(runtime.drafts().put(session, mark, edit));
        var saved = ok(runtime.drafts().read(query(), mark.draft())).orElseThrow();
        ok(fx(() -> host.open(new Location(View.PAGE, session, null, null, null, mark.draft(),
                null, null, null, null, null, null))));
        until(() -> edit.name().equals(name().getText()) && !control("save").isDisabled());
        expectOrderConflict();
        duringReview(host::close);
        check(fx(() -> owned(stage) == null && host.tabs().getTabs().isEmpty()), "Late review reopened the editor");
        check(saved.equals(ok(runtime.drafts().read(query(), mark.draft())).orElseThrow())
                && current.equals(ok(runtime.structures().order(query(), OrderKind.PAGES))),
                "Late review changed the closed editor's draft or published a page");
        System.out.println("PASS restored stale draft and closed editor before order read returned");
    }

    private static void reopenOrder(Path base, Path out) throws Exception {
        var catalog = base.resolve("recovery-catalog");
        var directory = base.resolve("页序恢复");
        Session old;
        PendingOperation original;
        Order expected;
        try (var runtime = ProjectRuntime.production(catalog)) {
            old = SampleProject.seed(runtime, directory, false).session();
            var faults = new Commands(runtime);
            faults.loseReply = true;
            var orders = new PageOrderService(faults, runtime.drafts());
            var moved = ok(orders.move(ok(orders.open(old)), 0, 1));
            var lost = orders.submit(moved, new OperationId(randomUUID())).toCompletableFuture().get(10, TimeUnit.SECONDS);
            original = ok(runtime.pending(runtime.session())).getFirst();
            check(lost.status() == Status.UNKNOWN && faults.writes == 1 && faults.key.equals(original.key())
                    && faults.submitted.equals(original.submitted()), "Missing durable order operation");
            expected = new Order(OrderKind.PAGES, moved.revision() + 1, moved.local());
            ok(runtime.close(old));
        }
        try (var runtime = ProjectRuntime.production(catalog)) {
            var current = ok(runtime.open(null, old.project(), directory)).session();
            check(!old.equals(current) && old.project().equals(current.project())
                    && ok(runtime.pending(runtime.session())).equals(List.of(original)), "Wrong recovery session");
            var gate = new PageQueryGate(runtime.queries(), ref -> false);
            var probe = fx(() -> new PageWorkbenchProbe(runtime, current, gate, out));
            try {
                ok(fx(() -> probe.host.open(new Location(View.PAGE, current, expected.members().getFirst(),
                        null, null, null, null, null, null, null, null, null))));
                until(() -> !probe.control("order").isDisabled());
                change(() -> ((Button) probe.control("order")).fire());
                until(() -> owned(probe.stage) != null || probe.control("review-command").isVisible());
                check(fx(() -> owned(probe.stage) == null && probe.control("order").isDisabled()),
                        "Opened a new order dialog before recovering the old operation");
                probe.snapshot(probe.stage, "reopened-order");
                change(() -> ((Button) probe.control("review-command")).fire());
                until(() -> !probe.control("review-command").isVisible() && !probe.control("order").isDisabled());
                check(original.key().equals(probe.commands.lastLookup) && probe.commands.writes == 0
                        && ok(runtime.pending(runtime.session())).isEmpty()
                        && expected.equals(ok(runtime.structures().order(probe.query(), OrderKind.PAGES))),
                        "Reopened order was not acknowledged exactly once");
                probe.verifyStaleSwap(expected.members().getLast());
                if (probe.failure.get() != null) throw new AssertionError("Uncaught JavaFX error", probe.failure.get());
                System.out.println("PASS reopened project, order discovery before dialog, original key ACK, no rewrite");
            } finally {
                change(() -> { probe.host.close(); probe.stage.hide(); });
            }
        }
    }

    private void verifyStaleSwap(AssetId page) throws Exception {
        var first = ok(runtime.queries().summary(query(), page)).current();
        var source = ok(runtime.queries().detail(query(), first));
        var slots = ((PageLayout) source.content()).slots();
        var swap = new Swap(first, source.linkRevision(), List.of(new SlotChange(Position.TOP,
                slots.getFirst().frame(), slots.getLast().frame())), List.of(), null, null);
        var mark = new DraftMark(new DraftId(randomUUID()), 1);
        ok(runtime.drafts().put(session, mark, swap));
        var second = ok(runtime.commands().replaceSlots(new Write(session, new OperationId(randomUUID()),
                null, mark, null), swap));
        var saved = second.versions().getFirst().saved();
        var detail = ok(runtime.queries().detail(query(), saved));
        var renamed = new PageEdit(saved, "换图后改名", (PageLayout) detail.content(),
                null, null, detail.linkRevision(), null, null);
        var third = ok(runtime.commands().savePage(new Write(session, new OperationId(randomUUID()),
                null, new DraftMark(new DraftId(randomUUID()), 1), null), renamed));
        ok(runtime.acknowledge(runtime.session(), third.key(), Status.OK));

        ok(fx(() -> host.open(new Location(View.PAGE, session, page, null, null, null,
                null, null, null, null, null, null))));
        until(() -> renamed.name().equals(name().getText()) && !control("swap").isDisabled());
        change(() -> ((Button) control("swap")).fire());
        until(() -> owned(stage) != null || control("review-command").isVisible());
        check(fx(() -> owned(stage) == null && control("swap").isDisabled()), "Old swap receipt bypassed");
        change(() -> ((Button) control("review-command")).fire());
        until(() -> !control("review-command").isVisible() && !control("swap").isDisabled());
        check(fx(() -> !name().isDisabled() && renamed.name().equals(name().getText())
                && ((Label) control("version")).getText().startsWith("页稿 · V3")),
                "Acknowledging a V2 swap rolled the current editor back from V3");
        check(second.key().equals(commands.lastLookup) && commands.writes == 0
                && ok(runtime.pending(runtime.session())).isEmpty(), "Old swap not acknowledged by original key");
        System.out.println("PASS V2 swap receipt acknowledged without rolling back the editable V3 page");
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
                probe.verifyPending(first);
                probe.checkFramePicker(historicalFrame);
                if (probe.failure.get() != null) throw new AssertionError("Uncaught JavaFX error", probe.failure.get());
            } finally {
                gate.release();
                change(() -> { probe.host.close(); probe.stage.hide(); });
            }
            reopenOrder(base, out);
        } finally {
            Platform.exit();
        }
    }
}

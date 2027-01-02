package org.panelweft.app;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.stage.Stage;
import javax.imageio.ImageIO;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.page.*;
import org.panelweft.generation.workspace.GenerationWorkspace;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Test-only composition in the standard desktop. Every run gets its own disposable sample. */
public final class GenerationWorkbenchProbe {
    private final StudioSandbox sandbox;
    private final GenerationWorkspace studio;

    private final ProjectRuntime runtime;
    private final LocalGeneration local;
    private final FxWorkbench host;
    private final Stage stage = new Stage();
    private final Path out;

    private GenerationWorkbenchProbe(ProjectRuntime runtime, LocalGeneration local, StudioSandbox module, Path out) {
        this.runtime = runtime;
        this.local = local;
        sandbox = module;
        this.out = out;
        host = new FxWorkbench(runtime);
        runtime.onLeave(host::prepareLeave, host::refreshSession);
        var evidence = new EvidenceViews(runtime, host);
        studio = new GenerationWorkspace(local, module.repository, module.transactions, runtime.queries(),
                runtime.commands(), runtime.resources(), runtime.candidates(), runtime.projects(), runtime.plans(), host);
        studio.plans().useReadyCheck(runtime.plans()::generationReady);
        host.bind(studio);
        var editor = new PageEditService(runtime.queries(), runtime.structures(), runtime.commands(), runtime.drafts());
        var tools = new PageTools(new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands()),
                new PageOrderService(runtime.structures(), runtime.drafts()),
                new ExportPreflightService(runtime.queries(), runtime.resources()),
                new ExportService(runtime.platform(), runtime.resources()), runtime.commands(), runtime.drafts(), runtime.projects());
        var panels = new ArrayList<>(evidence.panels());
        panels.add(studio.panel());
        var navigation = new ArrayList<>(evidence.navigation());
        navigation.replaceAll(item -> item.key().equals("generation.tasks") ? studio.navigation() : item);
        host.register(navigation, panels, List.of(new StartViews(runtime, host), evidence, studio,
                new PageTabProvider(editor, runtime.queries(), runtime.resources(), host, tools, 800, 5000, studio.plans())));
        var scene = new Scene(host.root(), 1280, 800);
        scene.getStylesheets().add(Objects.requireNonNull(getClass().getResource("workbench.css")).toExternalForm());
        stage.setScene(scene);
        stage.setTitle("PanelWeft");
        stage.show();
        host.refreshSession();
    }

    private WorkspaceTab tab() {
        return (WorkspaceTab) host.tabs().getSelectionModel().getSelectedItem().getUserData();
    }

    private Control find(String id) {
        return (Control) tab().content().lookup("#" + id);
    }

    private void press(String id) throws Exception {
        until(() -> find(id) instanceof Button button && !button.isDisabled());
        change(() -> ((Button) find(id)).fire());
    }

    private static DialogPane dialog() {
        return javafx.stage.Window.getWindows().stream().filter(javafx.stage.Window::isShowing)
                .map(w -> w.getScene().getRoot()).filter(DialogPane.class::isInstance)
                .map(DialogPane.class::cast).findFirst().orElse(null);
    }

    private static void answer(ButtonType decision) throws Exception {
        until(() -> dialog() != null);
        change(() -> ((Button) dialog().lookupButton(decision)).fire());
        until(() -> dialog() == null);
    }

    private void capture(String label, int width, int height, Theme theme) throws Exception {
        if (width == 880) {
            change(() -> {
                stage.setWidth(width + stage.getWidth() - stage.getScene().getWidth());
                stage.setHeight(height + stage.getHeight() - stage.getScene().getHeight());
            });
            until(() -> stage.getScene().getWidth() == width && stage.getScene().getHeight() == height);
        }
        change(() -> host.themes().set(theme));
        // macOS clamps a native stage to the desktop. Lay out the same live root at the target size.
        var image = fx(() -> {
            var root = (javafx.scene.layout.Region) stage.getScene().getRoot();
            double w = root.getWidth(), h = root.getHeight();
            root.resize(width, height);
            root.applyCss();
            root.layout();
            try {
                var shot = root.snapshot(null, new javafx.scene.image.WritableImage(width, height));
                return raster(shot);
            } finally {
                root.resize(w, h);
                root.layout();
            }
        });
        var file = out.resolve(label + ".png").toFile();
        check(ImageIO.write(image, "png", file) && ImageIO.read(file) != null, "PNG snapshot");
    }

    private void verify(SampleProject sample) throws Exception {
        var session = sample.session();
        var query = new Query(session, UUID.randomUUID());
        var frame = ok(runtime.queries().detail(query, sample.frame()));
        var shot = frame.effective().stream().filter(l -> l.use() == Use.SOURCE).findFirst().orElseThrow().input();
        var source = new Location(View.GENERATE, session, shot.asset(), shot, null, null, null, null,
                null, null, null, null);
        ok(fx(() -> host.open(source)));
        until(() -> find("generation-addition") != null);
        change(() -> ((TextArea) find("generation-addition")).setText("清晨，海面上还有薄雾。"));
        press("generation-preview");
        until(() -> find("generation-final") != null);
        change(() -> {
            ((ComboBox<?>) find("generation-size")).getSelectionModel().select(1);
            check(find("generation-send").isDisabled() && find("generation-final") == null, "Stale preview");
        });
        press("generation-preview");
        until(() -> find("generation-final") != null);
        capture("preview", 880, 640, Theme.LIGHT);
        press("generation-send");
        answer(ButtonType.NO);
        until(() -> !find("generation-send").isDisabled());
        check(local.calls() == 0, "Cancellation dispatched");
        press("generation-send");
        answer(ButtonType.YES);
        press("generation-review");
        until(() -> find("candidate-name") != null);
        change(() -> ((TextField) find("candidate-name")).setText("薄雾中的海堤"));
        until(() -> tab().content().lookupAll(".image-view").stream()
                .anyMatch(node -> node instanceof ImageView view && view.getImage() != null));
        capture("candidate", 1440, 900, Theme.DARK);
        press("candidate-adopt");
        answer(ButtonType.NO);
        until(() -> !find("candidate-adopt").isDisabled());
        var candidate = fx(() -> tab().location().candidate());
        check(ok(local.view(candidate)).source().shot().equals(shot), "Wrong source");
        press("candidate-adopt");
        answer(ButtonType.YES);
        press("candidate-open");
        until(() -> find("frame-redraw") != null);
        var original = fx(() -> tab().location().exact());
        var saved = ok(runtime.queries().detail(query, original));
        check(saved.generation().candidate().equals(candidate) && saved.info().versionNumber() == 1, "Missing frame");
        press("frame-redraw");
        press("generation-preview");
        press("generation-send");
        answer(ButtonType.YES);
        press("generation-review");
        until(() -> find("candidate-adopt") != null);
        capture("redraw", 1920, 1080, Theme.LIGHT);
        press("candidate-adopt");
        answer(ButtonType.YES);
        press("candidate-open");
        until(() -> find("frame-redraw") != null);
        var next = fx(() -> tab().location().exact());
        check(next.asset().equals(original.asset()) && ok(runtime.queries().detail(query, next))
                .info().versionNumber() == 2 && local.calls() == 2, "Expected one redraw");
        ok(fx(() -> host.open(new Location(View.FRAME, session, sample.frame().asset(), sample.frame(),
                null, null, null, null, null, null, null, null))));
        press("frame-redraw");
        until(() -> find("generation-base") instanceof TextArea area && area.getText().contains("圆形袖章"));
        press("generation-preview");
        press("generation-send");
        answer(ButtonType.YES);
        press("generation-review");
        press("candidate-adopt");
        answer(ButtonType.YES);
        until(() -> find("candidate-adopt") instanceof Button b && !b.isDisabled() && b.getText().contains("差异"));
        capture("difference", 1440, 900, Theme.DARK);
        press("candidate-adopt");
        answer(ButtonType.YES);
        press("candidate-open");
        until(() -> find("frame-redraw") != null);
        var checked = ok(runtime.queries().detail(query, fx(() -> tab().location().exact())));
        check(checked.info().versionNumber() == 2 && sample.frame().equals(checked.generation().originalFrame())
                && checked.effective().stream().anyMatch(link -> sample.role().equals(link.input()))
                && local.calls() == 3, "Reconfirmation must preserve the approved version");
        verifySettings(source);
        System.out.println("Generation UI: cancelled, adopted, redrawn and reconfirmed. Mock calls = 3.");
    }

    private Control setting(String name) {
        var owner = owned(stage);
        return owner == null ? null : (Control) owner.getScene().lookup("#service-" + name);
    }

    private void configure(String name) throws Exception {
        until(() -> setting(name) instanceof Button b && !b.isDisabled());
        change(() -> ((Button) setting(name)).fire());
    }

    private void verifySettings(Location source) throws Exception {
        ok(fx(() -> host.open(source)));
        press("generation-preview");
        until(() -> find("generation-final") != null);
        press("generation-settings");
        until(() -> setting("mode") != null);
        change(() -> ((ComboBox<?>) setting("mode")).getSelectionModel().select(1));
        until(() -> setting("model") != null && !setting("model").isDisabled());
        change(() -> {
            ((TextField) setting("address")).setText("https://offline-sample.cn-beijing.maas.aliyuncs.com");
            ((ComboBox<?>) setting("model")).getSelectionModel().select(2);
            ((CheckBox) setting("enabled")).setSelected(true);
        });
        configure("save");
        until(() -> sandbox.real != null && setting("key") != null && !setting("key").isDisabled());
        change(() -> ((PasswordField) setting("key")).setText(UUID.randomUUID().toString()));
        configure("set");
        until(() -> sandbox.configured && ((PasswordField) setting("key")).getText().isEmpty());
        configure("probe");
        until(() -> sandbox.local.connections().cached(sandbox.real).isPresent()
                && ((Label) setting("status")).getText().startsWith("连接测试通过"));
        check(sandbox.requests.get() == 0, "Connection test generated an image");
        var settings = fx(() -> raster(owned(stage).getScene().snapshot(null)));
        check(ImageIO.write(settings, "png", out.resolve("settings.png").toFile()), "Settings PNG");
        configure("close");
        until(() -> owned(stage) == null);
        check(fx(() -> find("generation-send").isDisabled()), "Changing provider kept an old preview");
        press("generation-preview");
        press("generation-send");
        answer(ButtonType.YES);
        press("generation-review");
        until(() -> find("candidate-adopt") != null);
        check(sandbox.requests.get() == 1, "Unexpected test transport count");
        var id = fx(() -> tab().location().task());
        ok(fx(() -> host.open(new Location(View.TASK, source.session(), null, null, null, null,
                null, null, id, null, null, null))));
        until(() -> find("task-review") != null);
        capture("task", 1440, 900, Theme.LIGHT);
        ok(fx(() -> host.open(new Location(View.TASK, source.session(), null, null, null, null,
                null, null, null, null, null, null))));
        until(() -> find("task-rows") instanceof ListView<?> rows && rows.getItems().size() >= 4);
        change(() -> ((TextField) find("task-filter")).setText(id.value().toString()));
        until(() -> ((ListView<?>) find("task-rows")).getItems().size() == 1);
        change(() -> ((TextField) find("task-filter")).setText("已生成"));
        until(() -> ((ListView<?>) find("task-rows")).getItems().size() >= 4);
        capture("tasks", 1440, 900, Theme.DARK);
        change(() -> ((CheckBox) find("candidate-gallery")).fire());
        until(() -> !tab().content().lookupAll(".candidate-thumbnail").isEmpty());
        capture("gallery", 1440, 900, Theme.LIGHT);
        ok(fx(() -> host.open(source)));
        press("generation-settings");
        until(() -> setting("remove") instanceof Button b && !b.isDisabled());
        // The confirmation starts a nested event loop. Let the driver answer it independently.
        Platform.runLater(() -> ((Button) setting("remove")).fire());
        until(() -> owned(stage) != null && owned(owned(stage)) != null);
        change(() -> {
            var confirm = (DialogPane) owned(owned(stage)).getScene().getRoot();
            ((Button) confirm.lookupButton(ButtonType.YES)).fire();
        });
        until(() -> !sandbox.configured && sandbox.local.connections().cached(sandbox.real).isEmpty());
        configure("close");
        until(() -> owned(stage) == null);
        System.out.println("PASS settings / temporary credential / probe / local provider transport / detail / removal");
    }

    private Button planAction(String label) {
        if (!(tab() instanceof PlanTab)) return null;
        return tab().content().lookupAll(".button").stream().filter(Button.class::isInstance)
                .map(Button.class::cast).filter(b -> !b.isDisabled() && label.equals(b.getText())).findFirst().orElse(null);
    }

    private void handoff(String label) throws Exception {
        until(() -> planAction(label) != null);
        change(() -> planAction(label).fire());
    }

    private void activate(Session session, Ref input, boolean active) {
        var usage = ok(runtime.dependencies().usage(new Query(session, UUID.randomUUID()), input.asset()));
        var saved = ok(runtime.versions().setActive(new Write(session, new OperationId(UUID.randomUUID()),
                null, null, null), input, !active, active, usage.revision()));
        ok(runtime.acknowledge(Optional.of(session), saved.key(), Status.OK));
    }

    /** Exercise the real workbench event bridge while both forms hold uncommitted text. */
    private void verifyBasis(SampleProject sample) throws Exception {
        var session = sample.session();
        var story = new UpdateStory(runtime, null,
                new DemoProject(session, sample.role(), sample.frame(), sample.page(), sample.issue()));
        var draw = new StepSpec(UUID.randomUUID(), sample.frame(), Work.GENERATE, List.of(), story.draw.inputs());
        var draft = ok(runtime.plans().preview(new Query(session, UUID.randomUUID()), List.of(draw)));
        var saved = ok(runtime.plans().create(new Write(session, new OperationId(UUID.randomUUID()),
                null, null, null), draft));
        ok(runtime.acknowledge(Optional.of(session), saved.key(), Status.OK));
        var id = saved.objects().getFirst();
        ok(fx(() -> host.open(new Location(View.PLAN, session, null, null, null, null, null, null,
                null, null, id, draw.id()))));
        handoff("前往生成");
        until(() -> find("generation-base") instanceof TextArea area && area.getText().contains("菱形袖章"));
        change(() -> ((TextArea) find("generation-addition")).setText("保留补充词"));
        press("generation-preview");
        until(() -> find("generation-final") != null && !find("generation-send").isDisabled());
        activate(session, story.role, false);
        until(() -> find("generation-final") == null && find("generation-send").isDisabled()
                && find("generation-preview").isDisabled());
        activate(session, story.role, true);
        press("generation-reread");
        press("generation-preview");
        until(() -> find("generation-final") instanceof TextArea area && area.getText().contains("保留补充词"));
        check(local.calls() == 0, "Re-reading a step invoked inference");
        press("generation-send");
        answer(ButtonType.YES);
        press("generation-review");
        until(() -> find("candidate-adopt") instanceof Button button && !button.isDisabled());
        change(() -> ((TextField) find("candidate-name")).setText("保留画格名称"));
        activate(session, story.role, false);
        until(() -> find("candidate-adopt").isDisabled() && find("candidate-plan-basis") instanceof Label basis
                && !basis.getText().contains("沿用"));
        activate(session, story.role, true);
        until(() -> !find("candidate-adopt").isDisabled());
        check(fx(() -> ((TextField) find("candidate-name")).getText().equals("保留画格名称")), "Lost candidate edits");
        press("candidate-adopt");
        answer(ButtonType.NO);
        var step = ok(runtime.plans().get(new Query(session, UUID.randomUUID()), id)).ordered().getFirst();
        check(step.state() == StepState.AWAITING_ACCEPTANCE && step.result() == null && local.calls() == 1,
                "Cancelled adoption progressed the step");
        System.out.println("PASS plan input invalidation, prompt and review edits, recovery, cancelled adoption");
    }

    private void verifyPlan(SampleProject sample) throws Exception {
        var session = sample.session();
        var demo = new DemoProject(session, sample.role(), sample.frame(), sample.page(), sample.issue());
        var story = new UpdateStory(runtime, null, demo);
        var plan = story.create();
        var started = new CompletableFuture<TaskId>();
        var proceed = new CompletableFuture<Void>();
        local.planGuard(id -> {
            started.complete(id);
            return proceed.thenCompose(ignored -> studio.plans().beforeSend(id));
        });
        var draw = new Location(View.GENERATE, session, story.shot.asset(), story.shot, null, null,
                null, null, null, null, plan, story.draw.id());
        var planEntry = new Location(View.PLAN, session, null, null, null, null, null, null,
                null, null, plan, story.draw.id());
        ok(fx(() -> host.open(planEntry)));
        handoff("前往生成");
        until(() -> find("generation-base") instanceof TextArea area && area.getText().contains("菱形袖章"));
        check(local.calls() == 0 && story.read().ordered().getFirst().state() == StepState.READY,
                "Opening a step started work");
        press("generation-preview");
        press("generation-send");
        answer(ButtonType.YES);
        var task = started.get(15, TimeUnit.SECONDS);
        var drawTab = fx(() -> host.tabs().getSelectionModel().getSelectedItem());
        try {
            check(story.read().ordered().getFirst().state() == StepState.RUNNING && local.calls() == 0,
                    "Sending raced the start acknowledgement");
            change(() -> javafx.event.Event.fireEvent(drawTab, new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT)));
            until(drawTab::isClosable);
            check(fx(() -> host.tabs().getTabs().contains(drawTab)), "A dispatching tab was discarded");
        } finally {
            proceed.complete(null);
        }
        until(() -> find("generation-review") != null);
        change(() -> javafx.event.Event.fireEvent(drawTab, new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT)));
        until(() -> !host.tabs().getTabs().contains(drawTab));
        var duplicate = fx(() -> host.open(draw)).toCompletableFuture().get(10, TimeUnit.SECONDS);
        check(duplicate.problem() != null && duplicate.problem().code() == Code.STATE_CONFLICT,
                "Already bound step allowed a second generation");
        until(() -> tab() instanceof PlanTab);
        handoff("查看候选");
        try {
            until(() -> find("task-review") != null);
        } catch (AssertionError timeout) {
            throw new AssertionError(fx(() -> "Previous task handoff " + tab().location().view() + " " +
                    (tab() instanceof PlanTab detail ? detail.status.getText() : "no candidate action")), timeout);
        }
        check(task.equals(fx(() -> tab().location().task())), "Reopened a different task");
        press("task-review");
        until(() -> find("candidate-adopt") != null);
        var waiting = story.read().ordered();
        check(waiting.getFirst().state() == StepState.AWAITING_ACCEPTANCE
                && waiting.getLast().state() == StepState.WAITING, "Candidate unlocked page");
        press("candidate-adopt");
        answer(ButtonType.YES);
        press("candidate-open");
        var accepted = story.read().ordered();
        check(accepted.getLast().state() == StepState.READY && local.calls() == 1, "Page not ready");
        ok(fx(() -> host.open(new Location(View.PAGE, session, sample.page().asset(), sample.page(),
                null, null, null, null, null, null, plan, story.replace.id()))));
        press("plan-page-action");
        until(() -> find("plan-page-action") instanceof Button b && b.getText().equals("保存新版本"));
        press("plan-page-action");
        answer(ButtonType.YES);
        until(() -> find("plan-page-status") instanceof Label status && status.getText().contains("已保存页面"));
        var page = story.read().ordered().getLast();
        check(page.state() == StepState.DONE, "Page was not committed");
        var links = ok(runtime.queries().detail(new Query(session, UUID.randomUUID()), page.result())).effective();
        check(links.getFirst().input().equals(accepted.getFirst().result()) && links.getLast().input().equals(story.keep),
                "Unselected slot changed");
        System.out.println("PASS UI plan: READY / waiting for adoption / frame / selected slot / DONE");
    }

    public static void main(String[] args) throws Exception {
        var out = Files.createDirectories(Path.of(args[0]));
        var base = Files.createTempDirectory("panelweft-studio-");
        var module = new StudioSandbox();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try (var runtime = ProjectRuntime.assemble(base.resolve("catalog"), module)) {
            var sample = SampleProject.seed(runtime, base.resolve("潮汐邮局"), true);
            var local = module.local;
            var probe = fx(() -> new GenerationWorkbenchProbe(runtime, local, module, out));
            try {
                if (args.length > 1 && args[1].equals("--interactive")) {
                    var hidden = new CompletableFuture<Void>();
                    change(() -> probe.stage.setOnHidden(e -> hidden.complete(null)));
                    ok(fx(() -> probe.host.open(new Location(View.TASK, sample.session(), null, null, null,
                            null, null, null, null, null, null, null))));
                    hidden.join();
                } else if (args.length > 1 && args[1].equals("--plan")) probe.verifyPlan(sample);
                else if (args.length > 1 && args[1].equals("--basis")) probe.verifyBasis(sample);
                else probe.verify(sample);
            } finally {
                change(() -> { probe.host.close(); probe.stage.hide(); });
            }
        } finally { Platform.exit(); }
    }
}

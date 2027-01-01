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
import org.panelweft.generation.api.GenerationPort;
import org.panelweft.generation.page.*;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.generation.store.*;
import org.panelweft.generation.workspace.GenerationWorkspace;
import org.panelweft.persistence.Migration;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Test-only composition in the standard desktop. Every run gets its own disposable sample. */
public final class GenerationWorkbenchProbe {
    private static final class Module implements GenerationModule {
        final ProjectGeneration delegate = new ProjectGeneration();
        ProjectTxSupport transactions;
        @Override public List<Migration> migrations() { return delegate.migrations(); }
        @Override public CandidateParticipant participant() { return delegate.participant(); }
        @Override public GenerationPort connect(Services services) {
            transactions = new ProjectTxSupport(services.transactions());
            return delegate.connect(services);
        }
    }

    private final ProjectRuntime runtime;
    private final LocalGeneration local;
    private final FxWorkbench host;
    private final Stage stage = new Stage();
    private final Path out;

    private GenerationWorkbenchProbe(ProjectRuntime runtime, LocalGeneration local, Module module, Path out) {
        this.runtime = runtime;
        this.local = local;
        this.out = out;
        host = new FxWorkbench(runtime);
        runtime.onLeave(host::prepareLeave, host::refreshSession);
        var evidence = new EvidenceViews(runtime, host);
        var studio = new GenerationWorkspace(local, new GenerationRepository(), module.transactions, runtime.queries(),
                runtime.commands(), runtime.resources(), runtime.candidates(), runtime.projects(), host);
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
                new PageTabProvider(editor, runtime.queries(), runtime.resources(), host, tools, 800, 5000)));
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
        if (width == 880) size(stage, width, height);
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
        System.out.println("Generation UI: cancelled, adopted, redrawn and reconfirmed. Mock calls = 3.");
    }

    public static void main(String[] args) throws Exception {
        var out = Files.createDirectories(Path.of(args[0]));
        var base = Files.createTempDirectory("panelweft-studio-");
        var module = new Module();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try (var runtime = ProjectRuntime.assemble(base.resolve("catalog"), module)) {
            var sample = SampleProject.seed(runtime, base.resolve("潮汐邮局"), true);
            var local = ok(module.delegate.execute(sample.session(), service -> FxWorkbench.success(service)));
            var probe = fx(() -> new GenerationWorkbenchProbe(runtime, local, module, out));
            try {
                if (args.length > 1 && args[1].equals("--interactive")) {
                    var hidden = new CompletableFuture<Void>();
                    change(() -> probe.stage.setOnHidden(e -> hidden.complete(null)));
                    ok(fx(() -> probe.host.open(new Location(View.TASK, sample.session(), null, null, null,
                            null, null, null, null, null, null, null))));
                    hidden.join();
                } else probe.verify(sample);
            } finally {
                change(() -> { probe.host.close(); probe.stage.hide(); });
            }
        } finally { Platform.exit(); }
    }
}

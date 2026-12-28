package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.PixelFormat;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.ui.*;

/** Manual UI regression. Uses a new project and the real scene, with no fake rows or external requests. */
public final class EvidenceProbe {
    final ProjectRuntime runtime;
    final FxWorkbench host;
    final Stage stage = new Stage();

    EvidenceProbe(ProjectRuntime runtime) {
        this.runtime = runtime;
        host = new FxWorkbench(runtime);
        runtime.onLeave(host::prepareLeave, host::refreshSession);
        EvidenceViews.install(runtime, host);
        var scene = new Scene(host.root(), 1350, 820);
        scene.getStylesheets().add(Objects.requireNonNull(getClass().getResource("workbench.css")).toExternalForm());
        stage.setScene(scene);
        stage.setTitle("PanelWeft");
        stage.show();
        host.refreshSession();
    }

    static <T> T fx(Callable<T> action) throws Exception {
        var pending = new FutureTask<>(action);
        Platform.runLater(pending);
        return pending.get(10, TimeUnit.SECONDS);
    }

    static void until(BooleanSupplier condition) throws Exception {
        for (int i = 0; i < 150; i++) {
            if (fx(condition::getAsBoolean)) return;
            Thread.sleep(50);
        }
        throw new AssertionError("Window condition not reached");
    }

    static <T> T ok(CompletionStage<Result<T>> stage) {
        var result = stage.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
        if (result.status() != Status.OK) throw new AssertionError(result.problem().code());
        return result.value();
    }

    TabPane tabs() { return (TabPane) host.root().lookup(".tab-pane"); }

    EvidenceTab active() { return (EvidenceTab) tabs().getSelectionModel().getSelectedItem().getUserData(); }

    void open(Location target) throws Exception {
        ok(fx(() -> host.open(target)));
        until(() -> active().status.getText().length() > 0 && !active().status.getText().startsWith("正在"));
    }

    void capture(Path file) throws Exception {
        capture(fx(stage::getScene), file);
    }

    void capture(Scene scene, Path file) throws Exception {
        var image = fx(() -> {
            var shot = scene.snapshot(null);
            int w = (int) shot.getWidth(), h = (int) shot.getHeight();
            var data = new int[w * h];
            shot.getPixelReader().getPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), data, 0, w);
            var raster = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            raster.setRGB(0, 0, w, h, data, 0, w);
            return raster;
        });
        if (!ImageIO.write(image, "png", file.toFile())) throw new AssertionError("No PNG writer");
    }

    void close() throws Exception {
        fx(() -> { host.close(); stage.hide(); return null; });
    }

    static Ref text(ProjectRuntime runtime, Session session, Kind kind, Ref base, String name,
                            String body, Link... inputs) {
        var write = new Write(session, new OperationId(UUID.randomUUID()), null,
                new DraftMark(new DraftId(UUID.randomUUID()), 1), null);
        var edit = new AssetEdit(kind, base, base == null ? null : 0L, name, new TextContent(body, "", ""),
                List.of(inputs), null, null, null);
        var saved = ok(runtime.commands().save(write, edit));
        ok(runtime.acknowledge(runtime.session(), saved.key(), Status.OK));
        return saved.versions().getFirst().saved();
    }

    private static Ref frame(ProjectRuntime runtime, Session session, Path base, String name, Link... inputs)
            throws Exception {
        var image = new BufferedImage(120, 90, BufferedImage.TYPE_INT_RGB);
        var file = base.resolve(name + ".png");
        ImageIO.write(image, "png", file.toFile());
        var ready = ok(runtime.resources().prepare(session, file));
        var saved = ok(runtime.commands().importImage(new Write(session,
                new OperationId(UUID.randomUUID()), null, null, null),
                new ImportImage(UUID.randomUUID(), Kind.FRAME, ready.image().id(), ready.preparation(),
                        name, null, null, true)));
        ok(runtime.acknowledge(runtime.session(), saved.key(), Status.OK));
        image.setRGB(1, 1, 0xffff33);
        ImageIO.write(image, "png", file.toFile());
        var edited = ok(runtime.resources().prepare(session, file));
        var next = ok(runtime.commands().save(new Write(session, new OperationId(UUID.randomUUID()), null,
                new DraftMark(new DraftId(UUID.randomUUID()), 1), null), new AssetEdit(Kind.FRAME,
                saved.versions().getFirst().saved(), 0L, name, new ImageContent(edited.image().id()),
                List.of(inputs), edited.preparation(), null, null)));
        ok(runtime.acknowledge(runtime.session(), next.key(), Status.OK));
        return next.versions().getFirst().saved();
    }

    private static Link link(Ref source, Use type, String position) {
        return new Link(source, type, position, null, null, null);
    }

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("panelweft-ui-");
        Path out = Files.createDirectories(Path.of(args[0]));
        Platform.startup(() -> {});
        try (var runtime = new ProjectRuntime(base.resolve("catalog"), List.of())) {
            var request = new CreateProject(new ProjectId(UUID.randomUUID()), new OperationId(UUID.randomUUID()),
                    base.resolve("旧港"), "旧港夜班", null);
            ok(runtime.create(request));
            ok(runtime.acknowledge(Optional.empty(), new OpKey(request.id(), Action.CREATE_PROJECT, request.operation()), Status.OK));
            var session = ok(runtime.open(null, request.id(), request.directory())).session();
            var role = text(runtime, session, Kind.CHARACTER, null, "陆迟", "夜班信号员，侧戴蓝帽");
            var harbour = text(runtime, session, Kind.SCENE, null, "旧港站台", "雨后的靠岸灯");
            var ticket = text(runtime, session, Kind.PROP, null, "末班车票", "手绘的潮汐记号");
            var first = frame(runtime, session, base, "灯亮之前",
                    link(role, Use.CHARACTER, "主角"), link(harbour, Use.SCENE, "外景"));
            var second = frame(runtime, session, base, "一张旧票",
                    link(role, Use.CHARACTER, "近景"), link(ticket, Use.PROP, "票背"));
            var arrival = text(runtime, session, Kind.SCRIPT, null, "靠岸", "火车从水面驶来。",
                    link(first, Use.MATERIAL, "开场"), link(second, Use.MATERIAL, "转场"));
            text(runtime, session, Kind.CHARACTER, role, "陆迟", "夜班信号员，帽檐绣有白线");
            var usage = ok(runtime.dependencies().usage(new Query(session, UUID.randomUUID()), ticket.asset()));
            var w = new Write(session, new OperationId(UUID.randomUUID()), null, null, null);
            var deactivated = ok(runtime.versions().setActive(w, ticket, true, false, usage.revision()));
            ok(runtime.acknowledge(runtime.session(), deactivated.key(), Status.OK));
            var probe = fx(() -> new EvidenceProbe(runtime));
            try {
                var view = EvidenceViews.at(View.TRACE, session, arrival);
                probe.open(view);
                probe.open(view);
                if (fx(() -> probe.tabs().getTabs().size()) != 1) throw new AssertionError("Duplicate trace tab");
                probe.capture(out.resolve("trace.png"));
                probe.open(EvidenceViews.at(View.IMPACT, session, null));
                fx(() -> {
                    var table = (TableView<?>) probe.active().root.lookup(".table-view");
                    if (table.getItems().size() != 5) throw new AssertionError("Wrong cause count");
                    for (int i = 0; i < table.getItems().size(); i++) {
                        var issue = (Issue) table.getItems().get(i);
                        if (issue.output().equals(arrival) && issue.kind() == IssueKind.CHANGED) table.getSelectionModel().select(i);
                    }
                    return null;
                });
                until(() -> !probe.active().status.getText().startsWith("正在"));
                probe.capture(out.resolve("impact.png"));
                int count = fx(() -> ((ListView<?>) probe.active().root.lookup("#issue-paths")).getItems().size());
                if (count != 2) throw new AssertionError("Expected two paths, got " + count);
                fx(() -> {
                    var root = probe.active().root;
                    ((TextField) root.lookup(".text-field")).setText("远景不露帽檐，沿用旧版");
                    root.lookupAll(".combo-box").stream().map(n -> (ComboBox<?>) n)
                            .filter(c -> c.getItems().contains("保留实际用版")).findFirst().orElseThrow()
                            .getSelectionModel().selectFirst();
                    root.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                            .filter(b -> "确认本项".equals(b.getText())).findFirst().orElseThrow().fire();
                    return null;
                });
                until(() -> !probe.active().dirty()
                        && ((TableView<?>) probe.active().root.lookup(".table-view")).getItems().size() == 4);
                if (!ok(runtime.pending(runtime.session())).isEmpty()) throw new AssertionError("Undelivered review");
                ok(runtime.close(session));
                until(() -> probe.tabs().getTabs().isEmpty());
                System.out.println("Trace, two paths, review, ack and release passed");
            } finally { probe.close(); }
        } finally { Platform.exit(); }
    }
}

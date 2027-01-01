package org.panelweft.app;

import java.nio.file.Files;
import java.sql.DriverManager;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.core.Results;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.GenerationPort;
import org.panelweft.generation.candidate.CandidateAdoption;
import org.panelweft.generation.page.*;
import org.panelweft.generation.plan.PlanWorkflow;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.generation.store.*;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.persistence.Migration;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.fx;
import static org.panelweft.app.EvidenceProbe.ok;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Desktop-only plan handoff probe. The production shell stays unchanged. */
public final class PlanPageWorkbenchProbe {
    static final class Module implements GenerationModule {
        private final ProjectGeneration real = new ProjectGeneration();
        ProjectTxSupport tx;
        public List<Migration> migrations() { return real.migrations(); }
        public CandidateParticipant participant() { return real.participant(); }
        public GenerationPort connect(Services services) {
            tx = new ProjectTxSupport(services.transactions());
            return real.connect(services);
        }
    }

    private final FxWorkbench host;
    private final Stage stage = new Stage();

    private PlanPageWorkbenchProbe(ProjectRuntime runtime, PlanWorkflow plans) {
        host = new FxWorkbench(runtime);
        runtime.onLeave(host::prepareLeave, host::refreshSession);
        var evidence = new EvidenceViews(runtime, host);
        var tools = new PageTools(new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands()),
                new PageOrderService(runtime.structures(), runtime.drafts()),
                new ExportPreflightService(runtime.queries(), runtime.resources()),
                new ExportService(runtime.platform(), runtime.resources()), runtime.commands(), runtime.drafts(), runtime);
        var editor = new PageEditService(runtime.queries(), runtime.structures(), runtime.commands(), runtime.drafts());
        host.register(evidence.navigation(), evidence.panels(), List.of(new StartViews(runtime, host), evidence,
                new PageTabProvider(editor, runtime.queries(), runtime.resources(), host, tools, 800, 5000, plans)));
        var scene = new Scene(host.root(), 1440, 900);
        scene.getStylesheets().add(Objects.requireNonNull(getClass().getResource("workbench.css")).toExternalForm());
        stage.setScene(scene);
        stage.setTitle("PanelWeft");
        stage.show();
        host.refreshSession();
    }

    private static void await(BooleanSupplier condition) throws Exception {
        var done = new CompletableFuture<Void>();
        Platform.runLater(() -> new AnimationTimer() {
            public void handle(long now) {
                try {
                    if (condition.getAsBoolean()) done.complete(null);
                } catch (Throwable error) {
                    done.completeExceptionally(error);
                }
                if (done.isDone()) stop();
            }
        }.start());
        done.orTimeout(12, TimeUnit.SECONDS).get();
    }

    private Button action() { return (Button) node(stage, "#plan-page-action"); }
    private String message() { return ((Label) node(stage, "#plan-page-status")).getText(); }

    private void answer(ButtonType type) throws Exception {
        await(() -> owned(stage) != null);
        change(() -> {
            var pane = (DialogPane) owned(stage).getScene().getRoot();
            ((Button) pane.lookupButton(type)).fire();
        });
    }

    private void exercise(Location page, UpdateStory story, Path out, Path project) throws Exception {
        ok(fx(() -> host.open(page)));
        await(() -> !action().isDisabled() && action().getText().equals("开始换图"));
        check(story.read().ordered().getLast().state() == StepState.READY, "Opening started a page operation");
        click(stage, "#plan-page-action");
        await(() -> !action().isDisabled() && action().getText().equals("保存新版本"));
        check(story.read().ordered().getLast().state() == StepState.AWAITING_ACCEPTANCE, "Unexpected page state");
        for (var theme : Theme.values()) {
            change(() -> host.themes().set(theme));
            var shot = fx(() -> raster(stage.getScene().snapshot(null)));
            check(ImageIO.write(shot, "png", out.resolve("plan-" + theme.name() + ".png").toFile()), "PNG unavailable");
        }
        click(stage, "#plan-page-action");
        answer(ButtonType.NO);
        await(() -> message().contains("已取消"));
        check(story.read().ordered().getLast().state() == StepState.AWAITING_ACCEPTANCE, "Cancel saved a page");
        // Reject a page version and deliberately lose its ACK. The original FAILED is still
        // pending, but its Core step must already be blocked before any ACK is attempted.
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + project.resolve("panelweft.sqlite").toUri());
             var statement = db.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER stop_page BEFORE INSERT ON asset_version
                    BEGIN SELECT RAISE(ABORT,'page fault'); END
                    """);
            statement.execute("""
                    CREATE TRIGGER stop_ack BEFORE UPDATE OF delivered ON operation
                    WHEN NEW.action='REPLACE_SLOTS' AND NEW.delivered=1
                    BEGIN SELECT RAISE(ABORT,'ack fault'); END
                    """);
            click(stage, "#plan-page-action");
            answer(ButtonType.YES);
            await(() -> !action().isDisabled() && action().getText().equals("重试确认"));
            check(story.read().ordered().getLast().state() == StepState.BLOCKED,
                    "Page ACK attempted before reporting the failed write to Core");
            statement.execute("DROP TRIGGER stop_page");
            statement.execute("DROP TRIGGER stop_ack");
        }
        // Discard the original tab and its in-memory PlanContext before confirming delivery.
        var old = fx(() -> host.tabs().getSelectionModel().getSelectedItem());
        change(() -> old.getOnCloseRequest().handle(new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT)));
        await(() -> !host.tabs().getTabs().contains(old));
        ok(fx(() -> host.open(page)));
        await(() -> stage.getScene().lookup("#plan-page-action") instanceof Button button
                && !button.isDisabled() && button.getText().equals("核对原换图"));
        click(stage, "#plan-page-action");
        await(() -> !node(stage, "#plan-page-refresh").isDisabled());
        click(stage, "#plan-page-refresh");
        await(() -> !action().isDisabled() && action().getText().equals("核对后续存"));
        click(stage, "#plan-page-action");
        await(() -> !action().isDisabled() && action().getText().equals("保存新版本"));
        click(stage, "#plan-page-action");
        answer(ButtonType.YES);
        await(() -> message().contains("已保存页面") && !((WorkspaceTab) host.tabs().getSelectionModel()
                .getSelectedItem().getUserData()).dirty());
        check(story.read().ordered().getLast().state() == StepState.DONE, "No completed plan page");
    }

    public static void main(String[] args) throws Exception {
        var out = Files.createDirectories(Path.of(args[0]));
        var home = Files.createTempDirectory("panelweft-plan-test-");
        var module = new Module();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try (var runtime = ProjectRuntime.assemble(home.resolve("index"), module)) {
            var demo = DemoProject.seedForUpdate(runtime, home.resolve("story"));
            var story = new UpdateStory(runtime, null, demo);
            var plan = story.create();
            var session = demo.session();
            var repository = new GenerationRepository();
            var plans = new PlanWorkflow(session, runtime.plans(), runtime.queries(), runtime.commands(), runtime,
                    repository, module.tx);
            var adoption = new CandidateAdoption(session, repository, module.tx, runtime.queries(), runtime.commands(),
                    runtime.resources(), runtime.candidates(), runtime);
            var draw = new Location(View.GENERATE, session, story.shot.asset(), story.shot, null, null,
                    null, null, null, null, plan, story.draw.id());
            var inputs = ok(plans.read(draw));
            var draft = new GenerationDraft(new TaskId(UUID.randomUUID()), inputs.selectedLinks(), demo.frame(),
                    "菱形袖章", new Parameters(1, null, null, null), LocalGeneration.MOCK.endpoint().id());
            var candidate = ok(runtime.localGeneration().orElseThrow().execute(session, local -> {
                local.planGuard(plans::beforeSend);
                return plans.preview(local, draw, draft).thenCompose(preview -> preview.status() == Status.OK
                        ? plans.generate(local, preview.value(), new OperationId(UUID.randomUUID()))
                        : CompletableFuture.completedFuture(Results.fail(preview.problem().code())));
            }));
            var review = ok(adoption.review(candidate.source().candidate()));
            check(review.view().equals(candidate), "Unexpected retained candidate");
            var retained = new OpKey(session.project(), Action.RETAIN, review.row().retainOperationId());
            var receipt = ok(runtime.commands().receipt(new Query(session, UUID.randomUUID()), retained));
            check(receipt.outcome().status() == Status.OK
                    && receipt.outcome().value().objects().equals(List.of(candidate.source().candidate().value())),
                    "No retention receipt");
            ok(runtime.acknowledge(runtime.session(), retained, Status.OK));
            var saved = adoption.adopt(review, "甲 · 远眺", "更新袖章").toCompletableFuture().get(15, TimeUnit.SECONDS);
            check(saved.outcome().status() == Status.OK, "No adopted frame");
            check(adoption.acknowledge(saved).toCompletableFuture().get(10, TimeUnit.SECONDS), "No adoption ACK");
            var page = new Location(View.PAGE, session, demo.page().asset(), demo.page(), null, null,
                    null, null, null, null, plan, story.replace.id());
            var probe = fx(() -> new PlanPageWorkbenchProbe(runtime, plans));
            try {
                probe.exercise(page, story, out, home.resolve("story"));
                var finalPage = story.read().ordered().getLast().result();
                var links = ok(runtime.queries().detail(new Query(session, UUID.randomUUID()), finalPage)).effective();
                check(links.getFirst().input().equals(saved.outcome().value().versions().getFirst().saved())
                        && links.getLast().input().equals(story.keep), "Wrong slot versions");
                System.out.println("PASS plan route, isolated preview, explicit start, cancel, FAILED before ACK, reopen, save, exact slot versions");
            } finally {
                change(() -> { probe.host.close(); probe.stage.hide(); });
            }
        } finally {
            Platform.exit();
        }
    }
}

package org.panelweft.app;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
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
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.fx;
import static org.panelweft.app.EvidenceProbe.ok;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Inject interrupted replacements in isolation, then reopen in the production workbench. */
public final class PlanPageWorkbenchProbe {
    private enum Scenario {
        ADOPTION, STILL_BLOCKED, BEFORE_FEEDBACK, AFTER_FEEDBACK, DONE;

        boolean lostReply() { return this == BEFORE_FEEDBACK || this == DONE; }
    }

    private static final String STOP_ACK = """
            CREATE TRIGGER stop_ack BEFORE UPDATE OF delivered ON operation
            WHEN NEW.action='REPLACE_SLOTS' AND NEW.delivered=1
            BEGIN SELECT RAISE(ABORT,'ack fault'); END
            """;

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

    // Cut the response after Core has journalled the real write, before the tab can report FAILED.
    private static AssetCommandService loseReply(AssetCommandService real) {
        return (AssetCommandService) Proxy.newProxyInstance(AssetCommandService.class.getClassLoader(),
                new Class<?>[]{AssetCommandService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("replaceSlots")) {
                        return real.replaceSlots((Write) args[0], (Swap) args[1])
                                .thenApply(ignored -> Results.<Receipt>fail(Code.PENDING));
                    }
                    return method.invoke(real, args);
                });
    }

    private PlanPageWorkbenchProbe(ProjectRuntime runtime, PlanWorkflow plans, AssetCommandService commands) {
        host = new FxWorkbench(runtime);
        runtime.onLeave(host::prepareLeave, host::refreshSession);
        var evidence = new EvidenceViews(runtime, host);
        var tools = new PageTools(new ReplacementService(runtime.queries(), runtime.dependencies(), commands),
                new PageOrderService(runtime.structures(), runtime.drafts()),
                new ExportPreflightService(runtime.queries(), runtime.resources()),
                new ExportService(runtime.platform(), runtime.resources()), runtime.commands(), runtime.drafts(), runtime);
        var editor = new PageEditService(runtime.queries(), runtime.structures(), runtime.commands(), runtime.drafts());
        host.register(evidence.navigation(), evidence.panels(), List.of(new StartViews(runtime, host), evidence,
                new PageTabProvider(editor, runtime.queries(), runtime.resources(), host, tools, 800, 5000, plans)));
        show();
    }

    private PlanPageWorkbenchProbe(ProjectRuntime runtime) {
        host = new FxWorkbench(runtime);
        runtime.onLeave(host::prepareLeave, host::refreshSession);
        EvidenceViews.install(runtime, host);
        show();
    }

    private void show() {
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

    private boolean enabled(String label) {
        return stage.getScene().lookup("#plan-page-action") instanceof Button button
                && !button.isDisabled() && button.getText().equals(label);
    }
    private String message() { return ((Label) node(stage, "#plan-page-status")).getText(); }

    private void answer(ButtonType type) throws Exception {
        await(() -> owned(stage) != null);
        change(() -> {
            var pane = (DialogPane) owned(stage).getScene().getRoot();
            ((Button) pane.lookupButton(type)).fire();
        });
    }

    private void capture(Path target) throws Exception {
        // Allow the selected tab's opening animation to expose its caption before taking evidence.
        await(() -> host.tabs().lookup(".tab:selected") instanceof javafx.scene.layout.Region tab
                && tab.getWidth() >= 70);
        var shot = fx(() -> raster(stage.getScene().snapshot(null)));
        check(ImageIO.write(shot, "png", target.toFile()), "PNG unavailable");
    }

    private void closeTab() throws Exception {
        var old = fx(() -> host.tabs().getSelectionModel().getSelectedItem());
        change(() -> old.getOnCloseRequest().handle(new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT)));
        await(() -> !host.tabs().getTabs().contains(old));
    }

    private void exercise(Location page, UpdateStory story, Path out, Path project, Scenario scenario) throws Exception {
        boolean locate = scenario == Scenario.STILL_BLOCKED;
        ok(fx(() -> host.open(locate ? atSlot(page, Position.BOTTOM) : page)));
        await(() -> enabled("开始换图"));
        check(story.read().ordered().getLast().state() == StepState.READY, "Opening started a page operation");
        check(fx(() -> ((Label) node(stage, "#plan-page-top")).getText().contains("前置步骤 1 的正式成果")
                && ((Label) node(stage, "#plan-page-bottom")).getText().contains("保留原图")
                && !node(stage, "#plan-page-back").isDisabled()), "Lost position or source");
        for (var slot : List.of("top-before", "top-after", "bottom-before", "bottom-after")) {
            check(fx(() -> node(stage, "#plan-page-" + slot) instanceof javafx.scene.image.ImageView view
                    && view.getImage() != null && !view.getImage().isError()), "Missing image " + slot);
        }
        if (locate) {
            var tab = fx(() -> host.tabs().getSelectionModel().getSelectedItem());
            check(fx(() -> node(stage, "#plan-page-bottom").getStyle().contains("-pw-accent")), "Lost initial focus");
            ok(fx(() -> host.open(atSlot(page, Position.TOP))));
            check(fx(() -> tab == host.tabs().getSelectionModel().getSelectedItem()
                    && node(stage, "#plan-page-top").getStyle().contains("-pw-accent")
                    && node(stage, "#plan-page-bottom").getStyle().isEmpty()
                    && enabled("开始换图")), "Switching slot must reuse the same page and draft");
        }
        click(stage, "#plan-page-action");
        await(() -> enabled("保存新版本"));
        check(story.read().ordered().getLast().state() == StepState.AWAITING_ACCEPTANCE, "Unexpected page state");
        if (scenario == Scenario.STILL_BLOCKED) {
            for (var theme : Theme.values()) {
                change(() -> host.themes().set(theme));
                capture(out.resolve("plan-" + theme.name() + ".png"));
            }
        }
        click(stage, "#plan-page-action");
        answer(ButtonType.NO);
        await(() -> message().contains("已取消"));
        check(story.read().ordered().getLast().state() == StepState.AWAITING_ACCEPTANCE, "Cancel saved a page");
        var before = story.read();
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + project.resolve("panelweft.sqlite").toUri());
             var statement = db.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER stop_page BEFORE INSERT ON asset_version
                    BEGIN SELECT RAISE(ABORT,'page fault'); END
                    """);
            statement.execute(STOP_ACK);
            click(stage, "#plan-page-action");
            answer(ButtonType.YES);
            if (scenario.lostReply()) {
                await(() -> enabled("核对原换图"));
                check(story.read().equals(before), "Lost response changed the plan");
            } else {
                await(() -> enabled("重试确认"));
                check(story.read().ordered().getLast().state() == StepState.BLOCKED,
                        "Page ACK attempted before reporting the failed write to Core");
            }
            statement.execute("DROP TRIGGER stop_page");
            statement.execute("DROP TRIGGER stop_ack");
        }
        if (scenario != Scenario.STILL_BLOCKED) return;
        // Discard the original tab and its in-memory PlanContext before confirming delivery.
        closeTab();
        ok(fx(() -> host.open(page)));
        await(() -> enabled("核对原换图"));
        click(stage, "#plan-page-action");
        await(() -> !node(stage, "#plan-page-refresh").isDisabled());
        click(stage, "#plan-page-refresh");
        await(() -> enabled("核对后续存"));
        click(stage, "#plan-page-action");
        await(() -> enabled("保存新版本"));
        save();
        check(story.read().ordered().getLast().state() == StepState.DONE, "No completed plan page");
    }

    private static Location atSlot(Location page, Position slot) {
        return new Location(View.PAGE, page.session(), page.asset(), page.exact(), null, null, slot, null,
                null, null, page.plan(), page.step());
    }

    private void save() throws Exception {
        click(stage, "#plan-page-action");
        answer(ButtonType.YES);
        await(() -> message().contains("已保存页面") && !node(stage, "#plan-page-refresh").isDisabled()
                && !((WorkspaceTab) host.tabs().getSelectionModel().getSelectedItem().getUserData()).dirty());
    }

    private static List<PendingOperation> swaps(ProjectRuntime runtime) {
        return ok(runtime.pending(runtime.session())).stream()
                .filter(item -> item.key().action() == Action.REPLACE_SLOTS).toList();
    }

    private static int writeCount(Path project) {
        return SqliteProjectStorage.inspect(project, () -> SqliteProjectStorage.sql().query(
                "SELECT count(*) FROM operation WHERE action IN ('REPLACE_SLOTS', 'FEEDBACK')",
                row -> row.getInt(1)).getFirst());
    }

    private interface Confirmation { void submit() throws Exception; }

    private static void withAckFault(Path project, Confirmation confirmation) throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + project.resolve("panelweft.sqlite").toUri());
             var statement = db.createStatement()) {
            statement.execute(STOP_ACK);
            try {
                confirmation.submit();
            } finally {
                statement.execute("DROP TRIGGER stop_ack");
            }
        }
    }

    private static void verifySaved(ProjectRuntime runtime, Location page, Ref replacement, Ref keep) {
        var query = new Query(page.session(), UUID.randomUUID());
        var step = ok(runtime.plans().get(query, page.plan())).ordered().getLast();
        check(step.spec().id().equals(page.step()) && step.state() == StepState.DONE, "Wrong plan result");
        var original = ok(runtime.queries().detail(query, page.exact()));
        var saved = ok(runtime.queries().detail(query, step.result()));
        check(step.result().equals(original.info().current())
                && saved.info().versionNumber() == original.info().versionNumber() + 1, "Unexpected page version");
        check(saved.effective().stream().map(Link::input).toList().equals(List.of(replacement, keep)),
                "Wrong slot versions");
        check(swaps(runtime).isEmpty(), "Page delivery still pending");
    }

    private record Interrupted(Location page, PendingOperation failure, Plan changed, Ref replacement, Ref keep,
                               int writes) {
        void verify(ProjectRuntime runtime, boolean delivered) {
            var query = new Query(runtime.session().orElseThrow(), UUID.randomUUID());
            check(ok(runtime.plans().get(query, page.plan())).equals(changed), "Historical ACK changed the plan");
            var current = Objects.requireNonNullElse(changed.ordered().getLast().result(), page.exact());
            check(ok(runtime.queries().detail(query, page.exact())).info().current().equals(current),
                    "Recovery wrote a new page");
            check(swaps(runtime).equals(delivered ? List.of() : List.of(failure)), "Unexpected pending page key");
            check(ok(runtime.commands().receipt(query, failure.key())).outcome().status() == Status.FAILED,
                    "Original failure not preserved");
        }
    }

    private String failureText() {
        var label = (Label) node(stage, "#plan-page-failure");
        check(label.isVisible() && label.isManaged() && label.getScene() == stage.getScene(), "Hidden failure");
        return label.getText();
    }

    private static void checkExplanation(String text, Detail original) {
        for (var expected : List.of(original.name(), "V" + original.info().versionNumber(),
                "未生成新的正式版本", "原计划已变化", "不会修改当前计划或重新换图")) {
            check(text.contains(expected), "Missing failure explanation: " + expected);
        }
    }

    private void reviewInEditor(Detail original, ButtonType decision, Path screenshot) throws Exception {
        click(stage, "#page-swap");
        await(() -> owned(stage) != null || !node(stage, "#page-swap").isDisabled());
        change(() -> {
            check(owned(stage) != null, "No historical confirmation in ordinary editor");
            var pane = (DialogPane) owned(stage).getScene().getRoot();
            check("确认失败结果".equals(pane.getHeaderText()), "Not an explicit failure acknowledgement");
            checkExplanation(((Label) pane.getContent()).getText(), original);
        });
        if (screenshot != null) {
            var shot = fx(() -> raster(owned(stage).getScene().snapshot(null)));
            check(ImageIO.write(shot, "png", screenshot.toFile()), "PNG unavailable");
        }
        answer(decision);
        await(() -> owned(stage) == null && !node(stage, "#page-swap").isDisabled());
    }

    private Tab openEditor(Location page) throws Exception {
        var current = new Location(View.PAGE, page.session(), page.asset(), null, null, null,
                null, null, null, null, null, null);
        ok(fx(() -> host.open(current)));
        await(() -> !node(stage, "#page-swap").isDisabled());
        return fx(() -> host.tabs().getSelectionModel().getSelectedItem());
    }

    private void confirmHistory(ProjectRuntime runtime, Interrupted prior, Location page, Path project,
                                Path screenshot, Scenario scenario) throws Exception {
        var original = ok(runtime.queries().detail(new Query(page.session(), UUID.randomUUID()), page.exact()));
        Tab editor = scenario == Scenario.BEFORE_FEEDBACK ? null : openEditor(page);
        if (editor != null) {
            reviewInEditor(original, ButtonType.NO, scenario == Scenario.DONE ? screenshot : null);
            prior.verify(runtime, false);
        }
        if (scenario == Scenario.DONE) {
            var result = fx(() -> host.open(page)).toCompletableFuture().get(10, TimeUnit.SECONDS);
            check(result.status() == Status.FAILED && result.problem().code() == Code.STATE_CONFLICT
                    && fx(() -> host.tabs().getSelectionModel().getSelectedItem() == editor), "Reopened a DONE step");
            withAckFault(project, () -> {
                reviewInEditor(original, ButtonType.YES, null);
                check(fx(() -> editor.getContent().lookupAll(".label").stream().anyMatch(node ->
                        node instanceof Label label && label.getText().contains("重试确认"))), "No editor retry hint");
                prior.verify(runtime, false);
            });
            reviewInEditor(original, ButtonType.YES, null);
            prior.verify(runtime, true);
            check(writeCount(project) == prior.writes(), "Editor replayed the completed plan");
            verifySaved(runtime, page, prior.replacement(), prior.keep());
            return;
        }
        ok(fx(() -> host.open(page)));
        await(() -> enabled("核对原换图"));
        check(editor == null || fx(() -> host.tabs().getTabs().contains(editor)
                && host.tabs().getSelectionModel().getSelectedItem() != editor), "Plan route reused the ordinary editor");
        prior.verify(runtime, false);
        click(stage, "#plan-page-action");
        await(() -> !node(stage, "#plan-page-action").isDisabled() || !node(stage, "#plan-page-refresh").isDisabled());
        change(() -> check(enabled("确认失败结果"), "Expected explicit historical confirmation, got " + message()));
        var text = fx(this::failureText);
        checkExplanation(text, original);
        check(fx(() -> node(stage, "#plan-page-refresh").isDisabled()), "Can bypass pending delivery");
        prior.verify(runtime, false);
        check(writeCount(project) == prior.writes(), "History lookup replayed feedback or replacement");
        capture(screenshot);
        // Viewing or dismissing the tab is not consent. The new owner must redisplay the same failure.
        closeTab();
        prior.verify(runtime, false);
        ok(fx(() -> host.open(page)));
        await(() -> enabled("核对原换图"));
        click(stage, "#plan-page-action");
        await(() -> enabled("确认失败结果"));
        check(text.equals(fx(this::failureText)), "Reopening lost the original failure explanation");
        prior.verify(runtime, false);
        withAckFault(project, () -> {
            click(stage, "#plan-page-action");
            await(() -> enabled("重试确认"));
            check(text.equals(fx(this::failureText)), "Retry lost the original failure explanation");
            prior.verify(runtime, false);
        });
        click(stage, "#plan-page-action");
        await(() -> !node(stage, "#plan-page-refresh").isDisabled());
        prior.verify(runtime, true);
        click(stage, "#plan-page-refresh");
        await(() -> enabled("保存新版本"));
        prior.verify(runtime, true);
        check(writeCount(project) == prior.writes(), "ACK or refresh submitted another feedback or replacement");
        save();
        check(writeCount(project) == prior.writes() + 1, "Expected one explicit replacement");
        verifySaved(runtime, page, prior.replacement(), prior.keep());
    }

    private Button recoveryButton(OpKey key) {
        var row = host.root().lookupAll(".pending-row").stream()
                .filter(item -> key.equals(item.getUserData())).findFirst().orElse(null);
        if (row == null) return null;
        var buttons = row.lookupAll(".button");
        check(buttons.size() == 1, "Expected one business handoff without generic ACK");
        var open = (Button) buttons.iterator().next();
        check((key.action() == Action.ADOPT ? "打开候选" : "打开页面").equals(open.getText()),
                "Unexpected generic action on pending operation");
        return open;
    }

    private Location openPending(OpKey key) throws Exception {
        await(() -> {
            var open = recoveryButton(key);
            return open != null && !open.isDisabled();
        });
        change(() -> recoveryButton(key).fire());
        await(() -> host.tabs().getSelectionModel().getSelectedItem() != null);
        return fx(() -> ((WorkspaceTab) host.tabs().getSelectionModel().getSelectedItem().getUserData()).location());
    }

    private void fromInbox(ProjectRuntime runtime, Interrupted prior, Location page, Scenario scenario) throws Exception {
        var target = openPending(prior.failure().key());
        check(scenario == Scenario.DONE ? target.view() == View.PAGE && target.plan() == null
                && target.exact() == null && page.asset().equals(target.asset()) : target.equals(page),
                "Inbox opened the wrong replacement context");
        prior.verify(runtime, false);
    }

    private Button reviewCandidate() {
        return host.root().lookupAll(".button").stream().filter(n -> n instanceof Button b
                && "核对原操作".equals(b.getText()) && !b.isDisabled()).map(Button.class::cast).findFirst().orElse(null);
    }

    private static void reopenAdoption(Path home, GenerationSource source, Receipt saved) throws Exception {
        try (var runtime = ProjectRuntime.production(home.resolve("index"))) {
            var session = ok(runtime.open(null, null, home.resolve("story"))).session();
            var probe = fx(() -> new PlanPageWorkbenchProbe(runtime));
            try {
                var owner = probe.openPending(saved.key());
                check(owner.view() == View.CANDIDATE && owner.session().equals(session)
                        && owner.candidate().equals(source.candidate()) && owner.task().equals(source.task()),
                        "Inbox selected a different candidate");
                await(() -> probe.reviewCandidate() != null);
                check(ok(runtime.pending(runtime.session())).stream().anyMatch(p -> p.key().equals(saved.key())),
                        "Opening a candidate acknowledged adoption early");
                change(() -> probe.reviewCandidate().fire());
                await(() -> probe.recoveryButton(saved.key()) == null && probe.host.root().lookup("#candidate-open") != null);
                check(ok(runtime.pending(runtime.session())).stream().noneMatch(p -> p.key().equals(saved.key())),
                        "Original adoption still pending");
                var version = saved.versions().getFirst();
                var result = ok(runtime.queries().detail(new Query(session, UUID.randomUUID()), version.saved()));
                check(result.info().current().equals(version.saved()) && result.info().versionNumber() == version.versionNumber(),
                        "Recovery duplicated or replaced the original frame");
                System.out.println("PASS ADOPT restart, original task and candidate, explicit business delivery");
            } finally {
                change(() -> { probe.host.close(); probe.stage.hide(); });
            }
        }
    }

    private static void reopen(Path home, Interrupted prior, Path out, Scenario scenario) throws Exception {
        var project = home.resolve("story");
        try (var runtime = ProjectRuntime.production(home.resolve("index"))) {
            var session = ok(runtime.open(null, null, project)).session();
            var old = prior.page();
            check(!session.equals(old.session()), "Old session reused");
            var page = new Location(View.PAGE, session, old.asset(), old.exact(), null, null,
                    null, null, null, null, old.plan(), old.step());
            var probe = fx(() -> new PlanPageWorkbenchProbe(runtime));
            try {
                change(() -> probe.host.themes().set(scenario == Scenario.BEFORE_FEEDBACK ? Theme.LIGHT : Theme.DARK));
                var screenshot = out.resolve("plan-history-" + scenario.name() + ".png");
                probe.fromInbox(runtime, prior, page, scenario);
                probe.confirmHistory(runtime, prior, page, project, screenshot, scenario);
                await(() -> probe.recoveryButton(prior.failure().key()) == null);
            } finally {
                change(() -> { probe.host.close(); probe.stage.hide(); });
            }
        }
    }

    private static void run(Path out, Scenario scenario) throws Exception {
        var home = Files.createTempDirectory("panelweft-plan-test-");
        var module = new Module();
        Interrupted prior;
        try (var runtime = ProjectRuntime.assemble(home.resolve("index"), module)) {
            var demo = DemoProject.seedForUpdate(runtime, home.resolve("story"));
            var story = new UpdateStory(runtime, null, demo);
            var plan = story.create();
            var session = demo.session();
            var repository = new GenerationRepository();
            var plans = new PlanWorkflow(session, runtime.plans(), runtime.queries(), runtime.commands(), runtime,
                    repository, module.tx);
            plans.useReadyCheck(runtime.plans()::generationReady);
            plans.pageWrites().useHistory(runtime.plans()::replacementProgress);
            plans.pageWrites().useResumeCheck(runtime.plans()::resumeReplacement);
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
            if (scenario == Scenario.ADOPTION) {
                ok(runtime.close(session));
                reopenAdoption(home, candidate.source(), saved.outcome().value());
                return;
            }
            check(adoption.acknowledge(saved).toCompletableFuture().get(10, TimeUnit.SECONDS), "No adoption ACK");
            var page = new Location(View.PAGE, session, demo.page().asset(), demo.page(), null, null,
                    null, null, null, null, plan, story.replace.id());
            var commands = scenario.lostReply() ? loseReply(runtime.commands()) : runtime.commands();
            var probe = fx(() -> new PlanPageWorkbenchProbe(runtime, plans, commands));
            try {
                probe.exercise(page, story, out, home.resolve("story"), scenario);
            } finally {
                change(() -> { probe.host.close(); probe.stage.hide(); });
            }
            var replacement = saved.outcome().value().versions().getFirst().saved();
            if (scenario == Scenario.STILL_BLOCKED) {
                verifySaved(runtime, page, replacement, story.keep);
                System.out.println("PASS plan route, isolated preview, explicit start, cancel, FAILED before ACK, reopen, save, exact slot versions");
                return;
            }
            var failed = swaps(runtime).getFirst();
            check(failed.status() == Status.FAILED && failed.asset().equals(page.asset()), "Wrong failed page");
            // Advance the same step through Core while the original workbench is gone.
            if (scenario == Scenario.BEFORE_FEEDBACK) {
                check(story.report(story.replace, Fact.FAILED).ordered().getLast().state() == StepState.BLOCKED,
                        "No intervening FAILED");
            }
            Plan changed;
            if (scenario == Scenario.DONE) {
                story.swap(replacement);
                changed = story.read();
                check(changed.ordered().getLast().state() == StepState.DONE, "Other save did not finish the plan");
            } else {
                changed = story.report(story.replace, Fact.READY_TO_ACCEPT);
                check(changed.ordered().getLast().state() == StepState.AWAITING_ACCEPTANCE, "Step did not resume");
            }
            prior = new Interrupted(page, failed, changed, replacement, story.keep, writeCount(home.resolve("story")));
            prior.verify(runtime, false);
        }
        reopen(home, prior, out, scenario);
        System.out.println(scenario == Scenario.DONE
                ? "PASS DONE restart, plan route closed, ordinary editor cancel, failed ACK, retry, saved version unchanged"
                : "PASS " + scenario + " restart, historical FAILED, explicit ACK, failed ACK, retry, new save");
    }

    public static void main(String[] args) throws Exception {
        var out = Files.createDirectories(Path.of(args[0]));
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            for (var scenario : Scenario.values()) run(out, scenario);
        } finally {
            Platform.exit();
        }
    }
}

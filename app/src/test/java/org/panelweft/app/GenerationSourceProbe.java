package org.panelweft.app;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;

import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.generation.candidate.CandidateAdoption;
import org.panelweft.generation.workspace.GenerationWorkspace;
import org.panelweft.ui.*;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.app.EvidenceProbe.fx;
import static org.panelweft.app.EvidenceProbe.ok;
import static org.panelweft.app.LifecycleProbe.check;
import static org.panelweft.core.Results.fail;

/** Desktop-only. Hold actual Core detail replies and release them in a chosen order, never on a timer. */
public final class GenerationSourceProbe {
    private final StudioSandbox module = new StudioSandbox();
    private final Path home;
    private final ProjectRuntime runtime;
    private final Session session;
    private final UpdateStory story;
    private final Ref hero, scene, extra, linked, unlinked, a, b;
    private final List<Link> links;
    private final Gate gate;
    private final Host host = new Host();
    private final GenerationWorkspace workspace;
    private final StackPane root;
    private final Stage stage;
    private WorkspaceTab tab;

    private GenerationSourceProbe(Path folder) throws Exception {
        home = folder;
        runtime = ProjectRuntime.assemble(home.resolve("目录"), module);
        var demo = DemoProject.seedForUpdate(runtime, project());
        session = demo.session();
        story = new UpdateStory(runtime, null, demo);
        story.create();
        a = story.shot;
        b = detail(story.keep).effective().getFirst().input();
        hero = text(Kind.CHARACTER, "镜中邮差");
        scene = text(Kind.SCENE, "镜面堤岸");
        extra = text(Kind.CHARACTER, "灯塔邮差");
        links = List.of(link(a, Use.SOURCE, "原分镜", "远景"),
                link(hero, Use.CHARACTER, "主角", "蓝衣"), link(hero, Use.CHARACTER, "镜中人物", "倒影"),
                link(scene, Use.SCENE, "前景", "实景"), link(scene, Use.SCENE, "背景", "虚景"));
        linked = frame("有来源", 1);
        unlinked = frame("待选分镜", 2);
        ok(runtime.dependencies().correct(write(), linked, 0, links, "登记取材位置"));
        check(detail(linked).effective().equals(links), "Core fixture links");
        gate = new Gate(runtime.queries());
        workspace = fx(() -> new GenerationWorkspace(module.local, module.repository, module.transactions, gate,
                runtime.commands(), runtime.resources(), runtime.candidates(), runtime, runtime.plans(), host));
        root = fx(StackPane::new);
        stage = fx(() -> {
            var window = new Stage();
            window.setScene(new Scene(root, 970, 690));
            window.show();
            return window;
        });
    }

    private Path project() { return home.resolve("重绘"); }
    private Query query() { return new Query(session, randomUUID()); }
    private Write write() { return new Write(session, new OperationId(randomUUID()), null, null, null); }
    private Detail detail(Ref ref) { return ok(runtime.queries().detail(query(), ref)); }
    private static Link link(Ref ref, Use use, String position, String note) {
        return new Link(ref, use, position, note, null, null);
    }

    private Ref text(Kind kind, String title) {
        var command = new Write(session, new OperationId(randomUUID()), null,
                new DraftMark(new DraftId(randomUUID()), 1), null);
        return ok(runtime.commands().save(command, new AssetEdit(kind, null, null, title,
                new TextContent(title, "", ""), List.of(), null, null, null))).versions().getFirst().saved();
    }

    private Ref frame(String name, int picture) throws Exception {
        var file = home.resolve(name + ".png");
        check(ImageIO.write(DemoProject.draw(picture), "png", file.toFile()), "PNG fixture");
        var prepared = ok(runtime.resources().prepare(session, file));
        return ok(runtime.commands().importImage(write(), new ImportImage(randomUUID(), Kind.FRAME,
                prepared.image().id(), prepared.preparation(), name, null, null, true))).versions().getFirst().saved();
    }

    private static final class Gate implements AssetQueryService {
        private final AssetQueryService delegate;
        private final Map<Ref, List<CompletableFuture<Result<Detail>>>> held = new HashMap<>();
        Gate(AssetQueryService delegate) { this.delegate = delegate; }
        synchronized void watch(Ref... refs) {
            held.clear();
            for (var ref : refs) held.put(ref, new ArrayList<>());
        }
        synchronized void hold(Ref ref) { held.put(ref, new ArrayList<>()); }
        synchronized int count(Ref ref) { return held.get(ref).size(); }
        synchronized CompletableFuture<Result<Detail>> at(Ref ref, int index) { return held.get(ref).get(index); }
        public synchronized CompletionStage<Result<Detail>> detail(Query q, Ref ref) {
            var rows = held.get(ref);
            if (rows == null) return delegate.detail(q, ref);
            var reply = new CompletableFuture<Result<Detail>>();
            rows.add(reply);
            return reply;
        }
        public CompletionStage<Result<Batch<Summary>>> search(Window w, Filter f) { return delegate.search(w, f); }
        public CompletionStage<Result<Summary>> summary(Query q, AssetId id) { return delegate.summary(q, id); }
        public CompletionStage<Result<Batch<VersionInfo>>> versions(Window w, AssetId id, Purpose p) {
            return delegate.versions(w, id, p);
        }
        public CompletionStage<Result<ExportSnapshot>> freezeExport(Query q, PageRange range) {
            return delegate.freezeExport(q, range);
        }
    }

    /** Explicitly accepts the dialog under test. All generation, reads and writes use the real project. */
    private static final class Host implements Workbench {
        private Location opened;
        public CompletionStage<Result<Unit>> open(Location target) {
            opened = target;
            return completedFuture(org.panelweft.core.Results.ok(Unit.DONE));
        }
        public CompletionStage<Result<Boolean>> confirm(String title, String text) {
            return completedFuture(org.panelweft.core.Results.ok(true));
        }
        public void showJob(JobView job) {}
        public void register(List<NavigationContribution> entries, List<ToolPaneProvider> panes,
                             List<TabProvider> tabs) { throw new UnsupportedOperationException(); }
        public CompletionStage<Result<Unit>> prepareLeave(Session session) { throw new UnsupportedOperationException(); }
        public void notifyUser(String text, Optional<Problem> reason) {}
    }

    private static void waitFor(String description, BooleanSupplier test) throws Exception {
        var done = new CompletableFuture<Void>();
        Platform.runLater(() -> new AnimationTimer() {
            @Override public void handle(long now) {
                try { if (test.getAsBoolean()) done.complete(null); }
                catch (Throwable error) { done.completeExceptionally(error); }
                if (done.isDone()) stop();
            }
        }.start());
        try { done.orTimeout(8, TimeUnit.SECONDS).get(); }
        catch (ExecutionException error) { throw new AssertionError(description, error); }
    }

    private static void change(Runnable action) throws Exception { fx(() -> { action.run(); return null; }); }
    private static void drain() throws Exception { change(() -> {}); }
    private Node find(String id) { return root.lookup("#" + id); }
    private String message() { return ((Label) find("generation-status")).getText(); }
    private String base() { return ((TextArea) find("generation-base")).getText(); }
    private Button button(String label) { return button(root, label); }

    private Button button(Node parent, String label) {
        return parent.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(v -> label.equals(v.getText())).findFirst().orElse(null);
    }

    private void press(String id) throws Exception {
        waitFor(id, () -> find(id) instanceof Button b && !b.isDisabled());
        change(() -> ((Button) find(id)).fire());
    }

    private void open(Ref ref, Ref... hold) throws Exception {
        open(new Location(View.FRAME, session, ref.asset(), ref, null, null, null, null, null, null, null, null), hold);
    }

    private void open(Location entry, Ref... hold) throws Exception {
        change(() -> {
            if (tab != null) tab.close();
            gate.watch(hold);
            tab = workspace.create(entry);
            root.getChildren().setAll(tab.content());
        });
    }

    private void redraw() throws Exception {
        open(linked, hero, scene);
        press("frame-redraw");
        waitFor("initial reads", () -> find("generation-base") != null);
    }

    private void success(Ref ref, int index) throws Exception {
        gate.at(ref, index).complete(org.panelweft.core.Results.ok(detail(ref)));
        drain();
    }
    private void failure(Ref ref, int index) throws Exception {
        gate.at(ref, index).complete(fail(Code.PERSISTENCE_ERROR));
        drain();
    }

    private void positions() throws Exception {
        redraw();
        check(gate.count(hero) == 2 && gate.count(scene) == 2, "B36-01 duplicate Ref lost a position");
        success(scene, 1);
        success(hero, 1);
        success(scene, 0);
        success(hero, 0);
        press("generation-preview");
        waitFor("preview", () -> find("generation-final") != null);
        var prompt = fx(() -> ((TextArea) find("generation-final")).getText());
        check(prompt.endsWith("镜中邮差\n\n镜中邮差\n\n镜面堤岸\n\n镜面堤岸"), "prompt elements");
    }

    private void failures() throws Exception {
        redraw();
        failure(hero, 0);
        failure(scene, 0);
        for (var ref : List.of(hero, scene)) for (int i = 1; i < gate.count(ref); i++) success(ref, i);
        check(fx(() -> find("generation-preview").isDisabled()), "B36-01 failed input allowed preview");
    }

    private void retry() throws Exception {
        redraw();
        failure(hero, 0);
        check(fx(() -> button("重试") != null), "B36-02 failed row has no retry");
        success(hero, 1);
        success(scene, 0);
        gate.at(scene, 1).completeExceptionally(new IllegalStateException("simulated read failure"));
        drain();
        change(() -> {
            addition().setText("保留这些补充文字");
            ((ComboBox<?>) find("generation-size")).getSelectionModel().select(2);
            choice("镜中人物").fire();
            var retry = button(row("主角"), "重试");
            retry.fire();
            retry.fire();
            button(row("背景"), "重试").fire();
        });
        check(gate.count(hero) == 3 && gate.count(scene) == 3, "double retry raced");
        success(scene, 2);
        check(fx(() -> find("generation-preview").isDisabled()), "one reply opened an incomplete preview");
        success(hero, 2);
        change(() -> {
            check(choice("主角").isSelected() && !choice("镜中人物").isSelected(), "selection overwritten");
            check(choice("背景").isSelected() && choice("前景").isSelected(), "scene missing");
            check(((ComboBox<?>) find("generation-size")).getSelectionModel().getSelectedIndex() == 2, "size lost");
            check(addition().getText().equals("保留这些补充文字"), "prompt lost");
        });
        press("generation-preview");
        waitFor("retry preview", () -> find("generation-final") != null);
        change(() -> {
            check(((TextArea) find("generation-final")).getText().endsWith("镜中邮差\n\n镜面堤岸\n\n镜面堤岸\n\n保留这些补充文字"),
                    "retry lost context");
            choice("镜中人物").fire();
            check(find("generation-send").isDisabled() && find("generation-final") == null, "changed preview reused");
        });
    }

    private Node row(String position) {
        return root.lookupAll(".generation-input").stream()
                .filter(node -> node.getUserData() instanceof Link l && l.position().equals(position))
                .findFirst().orElseThrow();
    }

    private CheckBox choice(String position) { return (CheckBox) row(position).lookup(".check-box"); }
    private TextArea addition() { return (TextArea) find("generation-addition"); }

    private void pick(Ref shot) throws Exception { pick(shot, "使用此分镜重绘"); }

    private void pick(Ref shot, String label) throws Exception {
        waitFor("source list", () -> root.lookupAll(".combo-box").stream().anyMatch(n ->
                n instanceof ComboBox<?> box && box.getItems().stream()
                        .anyMatch(item -> item instanceof Summary s && s.id().equals(shot.asset()))));
        change(() -> {
            for (var node : root.lookupAll(".combo-box")) if (node instanceof ComboBox<?> box) {
                for (int i = 0; i < box.getItems().size(); i++)
                    if (box.getItems().get(i) instanceof Summary s && s.id().equals(shot.asset())) {
                        box.getSelectionModel().select(i);
                        return;
                    }
            }
            throw new AssertionError("shot missing");
        });
        waitFor("selected shot version", () -> root.lookupAll(".combo-box").stream().anyMatch(n ->
                n instanceof ComboBox<?> box && box.getValue() instanceof VersionInfo v && v.ref().equals(shot)));
        change(() -> button(label).fire());
    }

    private void race() throws Exception {
        open(unlinked, a, b);
        pick(a);
        pick(b);
        success(a, 0);
        check(fx(() -> find("generation-base") == null), "B36-03 earlier A won against B");
        success(b, 0);
        check(fx(() -> base().contains("近景")), "B not applied");
    }

    private void latestWins() throws Exception {
        for (boolean firstFails : List.of(false, true)) {
            open(unlinked, a, b);
            pick(a);
            pick(b);
            success(b, 0);
            var before = fx(this::message);
            change(() -> addition().setText("后选分镜的编辑"));
            if (firstFails) failure(a, 0);
            else success(a, 0);
            check(fx(() -> base().contains("近景") && message().equals(before)
                    && addition().getText().equals("后选分镜的编辑")), "late A touched B");
        }
        open(unlinked, a, b);
        pick(a);
        pick(b);
        failure(b, 0);
        var before = fx(this::message);
        success(a, 0);
        check(fx(() -> find("generation-base") == null && message().equals(before)), "A displaced failed B");
        pick(b);
        success(b, 1);
        check(fx(() -> base().contains("近景")), "B could not be selected again");

        open(unlinked, a);
        pick(a);
        change(tab::close);
        success(a, 0);
        check(fx(() -> find("generation-base") == null), "shot opened after close");
    }

    private void retryAndPick() throws Exception {
        redraw();
        failure(hero, 0);
        success(hero, 1);
        success(scene, 1);
        success(scene, 0);
        change(() -> {
            button(row("主角"), "重试").fire();
            root.lookupAll(".titled-pane").stream().filter(TitledPane.class::isInstance).map(TitledPane.class::cast)
                    .filter(pane -> "添加角色文字".equals(pane.getText())).findFirst().orElseThrow().setExpanded(true);
        });
        gate.hold(extra);
        pick(extra, "加入提示词");
        failure(extra, 0);
        change(() -> {
            var failed = root.lookupAll(".generation-input").stream().filter(n -> n.getUserData() instanceof Link l
                    && l.input().equals(extra)).findFirst().orElseThrow();
            button(failed, "移除此项").fire();
        });
        waitFor("remove failed input", () -> root.lookupAll(".generation-input").stream().noneMatch(n ->
                n.getUserData() instanceof Link l && l.input().equals(extra)));
        pick(extra, "加入提示词");
        success(extra, 1);
        check(fx(() -> find("generation-preview").isDisabled()), "new choice unlocked pending input");
        success(hero, 2);
        check(fx(() -> base().contains("灯塔邮差") && choice("主角").isSelected()
                && !find("generation-preview").isDisabled()), "concurrent selections lost");
        redraw();
        failure(hero, 0);
        change(() -> {
            button(row("主角"), "重试").fire();
            tab.close();
        });
        success(hero, 2);
        check(fx(() -> choice("主角") == null), "retry wrote into closed tab");
    }

    private void disabledAndRemoved() throws Exception {
        redraw();
        success(hero, 0);
        failure(hero, 1);
        var revision = ok(runtime.dependencies().usage(query(), scene.asset())).revision();
        ok(runtime.versions().setActive(write(), scene, true, false, revision));
        success(scene, 0);
        success(scene, 1);
        check(fx(() -> choice("前景") == null && button(row("前景"), "重试") != null
                && find("generation-preview").isDisabled()), "disabled scene became ready");
        revision = ok(runtime.dependencies().usage(query(), scene.asset())).revision();
        ok(runtime.versions().setActive(write(), scene, false, true, revision));
        change(() -> {
            button(row("前景"), "重试").fire();
            button(row("背景"), "重试").fire();
        });
        success(scene, 3);
        success(scene, 2);
        check(fx(() -> find("generation-preview").isDisabled()), "unresolved role ignored");
        change(() -> button(row("镜中人物"), "移除此项").fire());
        press("generation-preview");
        waitFor("explicit removal preview", () -> find("generation-final") != null);
        check(fx(() -> base().endsWith("镜中邮差\n\n镜面堤岸\n\n镜面堤岸")), "wrong optional position removed");
        change(() -> root.lookupAll(".titled-pane").stream().filter(TitledPane.class::isInstance)
                .map(TitledPane.class::cast).filter(pane -> "添加角色文字".equals(pane.getText()))
                .findFirst().orElseThrow().setExpanded(true));
        pick(hero, "加入提示词");
        check(gate.count(hero) == 3 && fx(() -> find("generation-send").isDisabled()
                && find("generation-final") == null), "restoring one of two positions kept a stale preview");
        success(hero, 2);
        check(fx(() -> choice("镜中人物").isSelected() && row("镜中人物").getUserData().equals(links.get(2))),
                "restored row lost identity");
    }

    private void lockedPlan() throws Exception {
        var entry = new Location(View.GENERATE, session, a.asset(), a, null, null, null, null,
                null, null, story.plan, story.draw.id());
        open(entry, story.role);
        waitFor("plan reads", () -> gate.count(story.role) == 1);
        failure(story.role, 0);
        change(() -> {
            check(button("移除此项") == null && find("generation-preview").isDisabled(), "locked input removable");
            button("重试").fire();
        });
        success(story.role, 1);
        waitFor("plan ready", () -> !find("generation-preview").isDisabled());
        check(fx(() -> choice("左臂袖章").isDisabled() && choice("左臂袖章").isSelected()), "plan input unlocked");
    }

    private void submitAndAdopt() throws Exception {
        positions();
        var prompt = fx(() -> ((TextArea) find("generation-final")).getText());
        press("generation-send");
        press("generation-review");
        var candidate = ok(module.local.view(fx(() -> host.opened.candidate())));
        check(candidate.source().inputs().equals(links) && candidate.source().prompt().equals(prompt), "candidate inputs");
        var task = candidate.source().task();
        var stored = module.transactions.read(session, () -> module.repository.findInputs(session, task))
                .toCompletableFuture().orTimeout(8, TimeUnit.SECONDS).join();
        check(stored.stream().map(i -> link(i.input(), i.useKind(), i.position(), i.note())).toList().equals(links),
                "SQLite task inputs");
        var service = new CandidateAdoption(session, module.repository, module.transactions,
                runtime.queries(), runtime.commands(), runtime.resources(), runtime.candidates(), runtime);
        var review = ok(service.review(candidate.source().candidate()));
        var delivery = service.adopt(review, "有来源", "保留全部取材位置").toCompletableFuture()
                .orTimeout(8, TimeUnit.SECONDS).join();
        check(delivery.outcome().status() == Status.OK, "adopt failed");
        var saved = delivery.outcome().value().versions().getFirst().saved();
        check(service.acknowledge(delivery).toCompletableFuture().orTimeout(8, TimeUnit.SECONDS).join(), "ack");
        check(detail(saved).original().equals(links) && detail(saved).effective().equals(links)
                && detail(saved).generation().equals(candidate.source()), "formal input mismatch");
        check(module.local.calls() == 1 && module.requests.get() == 0, "unexpected request");
    }

    private void changedSettings() throws Exception {
        positions();
        change(() -> {
            var control = (ComboBox<?>) find("generation-size");
            control.getSelectionModel().select(1);
            ((Button) find("generation-preview")).fire();
            control.getSelectionModel().select(2);
            var other = new Endpoint(randomUUID(), Mode.REAL, "https://dashscope.aliyuncs.com", "wan2.7-image");
            workspace.settingsChanged(new ServiceSetting(other, true, 1));
            workspace.settingsChanged(LocalGeneration.MOCK);
            check(find("generation-send").isDisabled(), "settings preserved stale preview");
            addition().setText("最后一次补充");
        });
        press("generation-preview");
        waitFor("latest preview", () -> find("generation-final") instanceof TextArea current
                && current.getText().endsWith("最后一次补充"));
        check(fx(() -> !find("generation-send").isDisabled() && ((ComboBox<?>) find("generation-size"))
                .getSelectionModel().getSelectedIndex() == 2), "stale settings callback");
        check(module.requests.get() == 0 && module.local.calls() == 0, "preview made a call");
    }

    private Location candidate(String prompt) {
        var entry = new Location(View.GENERATE, session, b.asset(), b, null, null, null, null, null, null, null, null);
        var draft = new GenerationDraft(new TaskId(randomUUID()), List.of(), null, prompt,
                new Parameters(1, null, null, null), LocalGeneration.MOCK.endpoint().id());
        var preview = ok(module.local.preview(entry, draft));
        var view = ok(module.local.generate(preview, new OperationId(randomUUID())));
        return new Location(View.CANDIDATE, session, null, null, null, null, null, null,
                view.source().task(), view.source().candidate(), null, null);
    }

    private void simultaneousCandidates() throws Exception {
        var first = candidate("近景一");
        var second = candidate("近景二");
        open(first, b);
        waitFor("first candidate", () -> gate.count(b) == 1);
        var other = fx(() -> {
            var created = workspace.create(second);
            root.getChildren().add(created.content());
            return created;
        });
        waitFor("second candidate", () -> gate.count(b) == 2);
        success(b, 1);
        waitFor("second editor", () -> other.content().lookup("#candidate-name") != null);
        change(() -> ((TextField) other.content().lookup("#candidate-name")).setText("后选候选"));
        success(b, 0);
        waitFor("first editor", () -> tab.content().lookup("#candidate-name") != null);
        change(() -> {
            check(((TextField) other.content().lookup("#candidate-name")).getText().equals("后选候选"),
                    "candidate editor overwritten");
            check(tab.location().equals(first) && other.location().equals(second), "candidate identities swapped");
            other.close();
            root.getChildren().remove(other.content());
        });
    }

    private ListView<?> tasks() { return (ListView<?>) find("task-rows"); }

    private void taskRefresh() throws Exception {
        open(new Location(View.TASK, session, null, null, null, null, null, null, null, null, null, null));
        waitFor("task list", () -> tasks() != null && tasks().getItems().size() == 3);
        gate.hold(b);
        change(() -> {
            tasks().getSelectionModel().select(0);
            workspace.refresh();
        });
        waitFor("refresh held", () -> gate.count(b) == 1);
        var selected = fx(() -> {
            tasks().getSelectionModel().select(1);
            return tasks().getSelectionModel().getSelectedItem();
        });
        success(b, 0);
        waitFor("refresh finished", () -> tasks().getItems().get(1) != selected);
        check(fx(() -> selected.equals(tasks().getSelectionModel().getSelectedItem())), "refresh changed selected task");
    }

    private void switchProject() throws Exception {
        open(unlinked, a);
        pick(a);
        var captured = detail(a);
        var before = fx(this::message);
        ok(runtime.close(session));
        var reopened = ok(runtime.open(null, null, project())).session();
        check(!session.equals(reopened), "session reused");
        var restored = ok(runtime.queries().detail(new Query(reopened, randomUUID()),
                ok(runtime.queries().summary(new Query(reopened, randomUUID()), linked.asset())).current()));
        check(restored.generation().inputs().equals(links) && restored.effective().equals(links), "lost after reopen");
        ok(runtime.close(reopened));
        var other = DemoProject.seed(runtime, home.resolve("另一项目"));
        check(!session.project().equals(other.session().project()), "project did not change");
        gate.at(a, 0).complete(org.panelweft.core.Results.ok(captured));
        drain();
        check(fx(() -> find("generation-base") == null && message().equals(before)), "old project callback applied");
    }

    private void close() throws Exception {
        change(() -> { if (tab != null) tab.close(); stage.close(); });
        runtime.close();
    }

    public static void main(String[] args) throws Exception {
        Platform.startup(() -> Platform.setImplicitExit(false));
        var uncaught = new AtomicReference<Throwable>();
        change(() -> Thread.currentThread().setUncaughtExceptionHandler((thread, failure) -> uncaught.set(failure)));
        try {
            var probe = new GenerationSourceProbe(Files.createTempDirectory("pw-source-"));
            try {
                var failures = new ArrayList<String>();
                for (String test : List.of("positions", "failures", "retry", "race", "latestWins", "retryAndPick",
                        "disabledAndRemoved", "lockedPlan", "changedSettings", "submitAndAdopt",
                        "simultaneousCandidates", "taskRefresh", "switchProject")) {
                    try {
                        switch (test) {
                            case "positions" -> probe.positions();
                            case "failures" -> probe.failures();
                            case "retry" -> probe.retry();
                            case "race" -> probe.race();
                            case "latestWins" -> probe.latestWins();
                            case "retryAndPick" -> probe.retryAndPick();
                            case "disabledAndRemoved" -> probe.disabledAndRemoved();
                            case "lockedPlan" -> probe.lockedPlan();
                            case "changedSettings" -> probe.changedSettings();
                            case "simultaneousCandidates" -> probe.simultaneousCandidates();
                            case "taskRefresh" -> probe.taskRefresh();
                            case "submitAndAdopt" -> probe.submitAndAdopt();
                            case "switchProject" -> probe.switchProject();
                        }
                        System.out.println("PASS " + test);
                    } catch (AssertionError error) {
                        failures.add(error.getMessage());
                        System.out.println("FAIL " + error.getMessage());
                    }
                }
                if (!failures.isEmpty()) throw new AssertionError(failures);
                if (uncaught.get() != null) throw new AssertionError(uncaught.get());
            } finally {
                probe.close();
            }
        } finally {
            Platform.exit();
        }
    }
}

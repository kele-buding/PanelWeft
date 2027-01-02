package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelFormat;
import javafx.scene.input.*;
import javafx.stage.Screen;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.RedesignProbe.change;
import static java.util.UUID.randomUUID;

/** Desktop-only acceptance. Uses production windows, real projects and no registered editor or model doubles. */
public final class LifecycleProbe {
    private final Path out, root, home;
    private Stage launcher;
    private Desktop desktop;
    private ProjectRuntime catalog;
    private Desktop.ProjectWindow sample;
    private final AtomicReference<Throwable> failure = new AtomicReference<>();

    LifecycleProbe(Path out) throws Exception {
        this.out = Files.createDirectories(out);
        root = Files.createTempDirectory("创作空间-").toRealPath();
        home = root.resolve("local");
    }

    Stage launcher() { return launcher; }
    Desktop desktop() { return desktop; }
    Path root() { return root; }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    void start() throws Exception { start(ImageServices.production()); }

    void start(ImageServices images) throws Exception {
        catalog = ProjectRuntime.production(home, images);
        var settings = LocalState.read(home.resolve("desktop.properties"));
        change(() -> {
            Thread.currentThread().setUncaughtExceptionHandler((thread, error) -> {
                error.printStackTrace();
                failure.compareAndSet(null, error);
            });
            launcher = new Stage();
            desktop = new Desktop(launcher, home, catalog, settings);
            desktop.start();
            System.out.println("Screen " + Screen.getPrimary().getVisualBounds() + " scale=" + launcher.getOutputScaleX());
        });
    }

    void stop() throws Exception {
        change(desktop::close);
        desktop.awaitDisposal();
        // Drain callbacks enqueued by the last preferences write before shutting down Glass.
        change(() -> check(javafx.stage.Window.getWindows().isEmpty(), "A probe window is still showing"));
        if (failure.get() != null) throw new AssertionError("Uncaught FX error", failure.get());
    }

    static Node node(Stage stage, String selector) {
        return Objects.requireNonNull(stage.getScene().lookup(selector), selector);
    }

    static Stage owned(Stage owner) {
        return javafx.stage.Window.getWindows().stream()
                .filter(w -> w instanceof Stage dialog && dialog.getOwner() == owner && w.isShowing())
                .map(Stage.class::cast).findFirst().orElse(null);
    }

    static void click(Stage stage, String selector) throws Exception {
        until(() -> stage.getScene().lookup(selector) != null);
        change(() -> {
            var button = (ButtonBase) node(stage, selector);
            check(!button.isDisabled() && button.isVisible(), "Unavailable " + selector);
            button.fire();
        });
    }

    static void input(Stage stage, String id, String value) throws Exception {
        change(() -> ((TextInputControl) node(stage, "#" + id)).setText(value));
    }

    static void key(Node node, KeyCode code) {
        node.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false));
    }

    static BufferedImage raster(javafx.scene.image.Image shot) {
        int w = (int) shot.getWidth(), h = (int) shot.getHeight();
        var data = new int[w * h];
        shot.getPixelReader().getPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), data, 0, w);
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, w, h, data, 0, w);
        return image;
    }

    private void shot(Stage stage, String name) throws Exception {
        Thread.sleep(255);
        var image = fx(() -> {
            check(stage.isShowing(), "Hidden " + name);
            return raster(stage.getScene().snapshot(null));
        });
        ImageIO.write(image, "png", out.resolve(name + ".png").toFile());
        System.out.println(name + " " + image.getWidth() + "x" + image.getHeight());
    }

    void pair(Stage stage, String name) throws Exception {
        for (var theme : Theme.values()) {
            change(() -> desktop.themeProperty().set(theme));
            shot(stage, theme.name().toLowerCase(Locale.ROOT) + "-" + name);
        }
        change(() -> desktop.themeProperty().set(Theme.LIGHT));
    }

    static void size(Stage stage, int width, int height) throws Exception {
        if (fx(stage::isMaximized)) {
            change(() -> stage.setMaximized(false));
            until(() -> !stage.isMaximized());
            Thread.sleep(300);
        }
        change(() -> {
            stage.setX(Screen.getPrimary().getVisualBounds().getMinX());
            stage.setY(Screen.getPrimary().getVisualBounds().getMinY());
            stage.setWidth(width + stage.getWidth() - stage.getScene().getWidth());
            stage.setHeight(height + stage.getHeight() - stage.getScene().getHeight());
        });
        Thread.sleep(255);
        change(() -> {
            var scene = stage.getScene();
            System.out.printf("Requested %dx%d, scene %.0fx%.0f, outer %.0fx%.0f%n",
                    width, height, scene.getWidth(), scene.getHeight(), stage.getWidth(), stage.getHeight());
            if (width <= 1280) check(scene.getWidth() == width && scene.getHeight() == height, "size");
        });
    }

    static WorkspaceTab active(Desktop.ProjectWindow window) {
        var tab = window.host().tabs().getSelectionModel().getSelectedItem();
        return tab == null ? null : (WorkspaceTab) tab.getUserData();
    }

    static boolean selected(Stage stage, String id) {
        return node(stage, "#nav-" + id).getStyleClass().contains("selected");
    }

    static void pictures(Stage stage) throws Exception {
        until(() -> stage.getScene().getRoot().lookupAll(".overview-picture .image-view").stream()
                .filter(n -> n instanceof ImageView image && image.getImage() != null).count() >= 3);
    }

    private Desktop.ProjectWindow create() throws Exception {
        until(() -> launcher.isShowing() && launcher.getScene().lookup(".recent-projects") != null);
        change(() -> {
            for (String css : List.of(".navigation", ".tree-view", ".tab-pane", ".footer", ".inspector")) {
                check(launcher.getScene().lookup(css) == null, "Workbench in launcher");
            }
        });
        pair(launcher, "welcome-empty");
        click(launcher, "#new-project");
        var initialDialog = fx(() -> owned(launcher));
        click(initialDialog, "#create-submit");
        check(fx(() -> !((Label) node(initialDialog, "#create-status")).getText().isBlank()), "Blank name accepted");
        shot(initialDialog, "required");
        click(initialDialog, "#create-cancel");
        check(ok(catalog.recentEntries()).isEmpty(), "Cancel created project");
        click(launcher, "#new-project");
        var dialog = fx(() -> owned(launcher));
        input(dialog, "project-parent", root.resolve("创作").toString());
        input(dialog, "project-name", "  雾岛来信  ");
        input(dialog, "project-description", "海上的雾散去之前，岛民每天都会收到一封没有署名的信。");
        pair(dialog, "create");
        var keep = Files.writeString(Files.createDirectory(root.resolve("已有内容")).resolve("keep"), "original");
        input(dialog, "project-directory", keep.getParent().toString());
        click(dialog, "#create-submit");
        var form = dialog;
        until(() -> ((Label) node(form, "#create-status")).getText().contains("非空"));
        check(Files.readString(keep).equals("original") && ok(catalog.recentEntries()).isEmpty(), "overwritten");
        pair(form, "validation");
        for (var theme : Theme.values()) {
            change(() -> {
                desktop.themeProperty().set(theme);
                form.getScene().getRoot().applyCss();
                var message = (Label) node(form, "#create-status");
                check(theme.danger.equals(message.getTextFill()) && message.getGraphic() != null,
                        "Missing validation style " + theme);
            });
        }
        change(() -> desktop.themeProperty().set(Theme.LIGHT));
        input(form, "project-directory", root.resolve("创作/雾岛来信").toString());
        click(form, "#create-submit");
        until(() -> !form.isShowing() && !launcher.isShowing() && desktop.windows().size() == 1);
        var empty = fx(() -> desktop.windows().getFirst());
        check(empty.context().project().name().equals("雾岛来信")
                && empty.context().project().description().contains("没有署名")
                && empty.context().project().directory().equals(root.resolve("创作/雾岛来信")), "create fields");
        until(() -> empty.stage().getScene().lookup("#overview-sample") != null);
        size(empty.stage(), 1022, 664);
        pair(empty.stage(), "blank");
        check(fx(() -> active(empty) instanceof OverviewTab && selected(empty.stage(), "library")
                && empty.stage().getScene().lookup("#nav-overview") == null
                && empty.host().tabs().getTabs().size() == 1 && empty.stage().getScene().lookup(".recent-projects") == null),
                "Empty startup");
        return empty;
    }

    static Query query(Desktop.ProjectWindow window) {
        return new Query(window.context().session(), randomUUID());
    }

    private static <T> T waitFor(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(30, TimeUnit.SECONDS);
    }

    static boolean close(Desktop desktop, Desktop.ProjectWindow window) throws Exception {
        return waitFor(fx(() -> desktop.requestClose(window)));
    }

    private void multiple(Desktop.ProjectWindow empty) throws Exception {
        ok(fx(() -> desktop.sample(root)));
        sample = fx(() -> desktop.windows().getLast());
        var other = empty.runtime();
        var stage = sample.stage();
        pictures(stage);
        check(fx(() -> desktop.windows().size() == 2 && stage.isShowing() && empty.stage().isShowing()
                && stage.getTitle().contains("潮汐邮局") && empty.stage().getTitle().contains("雾岛来信")), "two windows");
        check(ok(other.overview().load(query(empty))).counts().isEmpty(), "sample wrote into another project");
        check(ok(sample.runtime().overview().load(query(sample))).counts().size() == 10, "missing sample assets");
        var saved = new CompletableFuture<Event>();
        var leaked = new CompletableFuture<Event>();
        try (var a = other.events().subscribe(other.session(), Set.of(Topic.VERSION_CREATED), saved::complete);
             var b = sample.runtime().events().subscribe(sample.runtime().session(), Set.of(Topic.VERSION_CREATED), leaked::complete)) {
            var role = text(other, empty.context().session(), Kind.CHARACTER, null, "岛民", "居住在灯塔附近");
            check(waitFor(saved).session().equals(empty.context().session()), "event owner");
            check(waitFor(sample.runtime().queries().summary(query(sample), role.asset())).status() != Status.OK, "asset leak");
            var waiting = new CompletableFuture<Result<Unit>>();
            var job = empty.host().tasks().submit(empty.context().session(), "核对雾岛设定", false, control -> waiting);
            check(ok(sample.host().tasks().jobs(query(sample))).isEmpty(), "job leak");
            check(!close(desktop, empty), "closed while task running");
            waiting.complete(org.panelweft.core.Results.ok(Unit.DONE));
            ok(job.completion());
            check(!leaked.isDone(), "event leak");
        }
        var directory = sample.context().project().directory();
        ok(fx(() -> desktop.open(null, directory.resolve("."))));
        check(fx(() -> desktop.windows().size() == 2 && desktop.windows().getLast() == sample), "duplicate stage");
        sideBySide(empty.stage(), stage);
        check(waitFor(fx(() -> desktop.open(empty.id(), directory))).status() != Status.OK, "wrong identity");
        check(waitFor(fx(() -> desktop.open(null, root.resolve("missing")))).status() != Status.OK, "missing directory");
        check(fx(() -> active(sample) instanceof OverviewTab), "failed open changed active project");
        check(close(desktop, empty), "close first");
        check(fx(() -> !launcher.isShowing() && desktop.windows().size() == 1 && stage.isShowing()
                && empty.host().tabs().getTabs().isEmpty() && sample.runtime().session().isPresent()), "close isolation");
        try (var external = ProjectRuntime.production(home)) {
            var lock = ok(external.open(null, empty.id(), empty.context().project().directory()));
            var blocked = waitFor(fx(() -> desktop.open(empty.id(), empty.context().project().directory())));
            check(blocked.problem().code() == Code.RESOURCE_BUSY, "external lock");
            ok(external.close(lock.session()));
        }
        System.out.println("Isolation, events, jobs, duplicate activation, missing and occupied projects passed");
    }

    private void sideBySide(Stage a, Stage b) throws Exception {
        if (fx(() -> Screen.getPrimary().getVisualBounds().getWidth()) < 1440) return;
        size(a, 720, 592);
        size(b, 720, 592);
        change(() -> {
            b.setX(a.getX() + a.getWidth());
            a.toFront();
            b.toFront();
        });
        shot(a, "windows-left");
        shot(b, "windows-right");
        if (Boolean.getBoolean("panelweft.capturePair")) {
            // Capture only the contiguous interiors of our two adjacent, same-height stages.
            var shot = fx(() -> {
                check(a.getY() == b.getY() && b.getX() == a.getX() + a.getWidth(), "window alignment");
                var point = a.getScene().getRoot().localToScreen(0, 0);
                return raster(new javafx.scene.robot.Robot().getScreenCapture(null, point.getX(), point.getY(),
                        a.getScene().getWidth() + b.getScene().getWidth(), a.getScene().getHeight(), true));
            });
            if (hasContent(shot)) ImageIO.write(shot, "png", out.resolve("two-windows.png").toFile());
            else System.out.println("Screen capture unavailable. See separate windows-left and windows-right snapshots.");
        }
    }

    private static boolean hasContent(BufferedImage shot) {
        for (int y = 0; y < shot.getHeight(); y += 8) {
            for (int x = 0; x < shot.getWidth(); x += 8) {
                if (shot.getRGB(x, y) != shot.getRGB(0, 0)) return true;
            }
        }
        return false;
    }

    static void openMenu(TreeCell<?> cell, String label) {
        var action = cell.getContextMenu().getItems().stream().filter(item -> label.equals(item.getText()))
                .findFirst().orElseThrow(() -> new AssertionError("Missing asset menu command " + label));
        check(!action.isDisable(), "Unavailable asset command " + label);
        action.fire();
    }

    private void navigation() throws Exception {
        var stage = sample.stage();
        var host = sample.host();
        size(stage, 1280, 800);
        ok(fx(() -> desktop.open(sample.id(), sample.context().project().directory())));
        check(fx(() -> ((Label) node(stage, ".footer .status")).getText().contains("已定位")), "stale open error");
        pair(stage, "overview");
        click(stage, "#gallery-pages");
        until(() -> stage.getScene().getRoot().lookupAll(".overview-picture .image-view").stream()
                .filter(n -> n instanceof ImageView image && image.getImage() != null).count() == 2);
        shot(stage, "pages");
        click(stage, "#gallery-frames");
        pictures(stage);
        click(stage, "#nav-graph");
        until(() -> stage.getScene().lookup("#dependency-search") instanceof TextField);
        check(fx(() -> active(sample) instanceof OverviewTab && host.panes().leftShown()
                && selected(stage, "graph")), "Dependency panel stole editor focus");
        input(stage, "dependency-search", "岸与桥");
        until(() -> ((TreeView<?>) node(stage, "#dependency-tree")).getExpandedItemCount() == 1);
        change(() -> key(node(stage, "#dependency-search"), KeyCode.DOWN));
        until(() -> ((TreeView<?>) node(stage, "#dependency-tree")).getSelectionModel().getSelectedIndex() == 0);
        pair(stage, "dependency-search");
        change(() -> key(node(stage, "#dependency-tree"), KeyCode.ENTER));
        until(() -> active(sample) instanceof GraphTab graph && graph.ready() && graph.canvas.previewsReady());
        check(fx(() -> selected(stage, "graph") && !selected(stage, "library")), "two activities selected");
        input(stage, "dependency-search", "");
        until(() -> ((TreeView<?>) node(stage, "#dependency-tree")).getExpandedItemCount() > 8);
        pair(stage, "graph");
        click(stage, "#project-home");
        check(fx(() -> selected(stage, "graph")), "Home changed the active panel");
        click(stage, "#overview-frame");
        until(() -> ((TreeView<?>) node(stage, ".tree-view")).getExpandedItemCount() == 5);
        pair(stage, "resources");
        change(() -> {
            var cell = host.panes().tools.lookupAll(".tree-cell").stream()
                    .filter(n -> n instanceof TreeCell<?> c && c.getContextMenu() != null && !c.isEmpty())
                    .map(TreeCell.class::cast).findFirst().orElseThrow();
            openMenu(cell, "查看依赖图");
        });
        until(() -> active(sample) instanceof GraphTab g && g.ready() && selected(stage, "library"));
        click(stage, "#nav-impact");
        check(fx(() -> active(sample) instanceof GraphTab && selected(stage, "impact")), "Impact stole graph");
        click(stage, "#changes-all");
        until(() -> active(sample) instanceof ImpactTab && selected(stage, "impact"));
        click(stage, "#nav-plan");
        check(fx(() -> active(sample) instanceof ImpactTab && selected(stage, "plan")), "Plan stole impact");
        click(stage, "#plans-all");
        until(() -> active(sample) instanceof PlanTab && selected(stage, "plan"));
        click(stage, "#project-home");
        change(() -> {
            var tab = host.tabs().getSelectionModel().getSelectedItem();
            tab.getOnCloseRequest().handle(new javafx.event.Event(tab, tab, Tab.TAB_CLOSE_REQUEST_EVENT));
        });
        until(() -> host.tabs().getTabs().stream().noneMatch(t -> t.getUserData() instanceof OverviewTab));
        click(stage, "#project-home");
        click(stage, "#project-home");
        pictures(stage);
        check(fx(() -> host.tabs().getTabs().stream().filter(t -> t.getUserData() instanceof OverviewTab).count() == 1),
                "overview duplicated");
        for (int[] size : new int[][]{{720,480},{865,592},{880,640},{1022,664}}) {
            size(stage, size[0], size[1]);
            if (size[0] == 720 || size[0] == 865) pair(stage, "narrow-" + size[0]);
            else shot(stage, "overview-" + size[0]);
            check(fx(() -> {
                var work = node(stage, "#overview-work");
                double top = work.localToScene(work.getBoundsInLocal()).getMinY();
                var shots = stage.getScene().getRoot().lookupAll(".overview-picture");
                System.out.println("Gallery bottom " + shots.stream()
                        .map(n -> n.localToScene(n.getBoundsInLocal()).getMaxY()).toList() + " work top " + top);
                return !shots.isEmpty() && shots.stream()
                        .allMatch(n -> n.localToScene(n.getBoundsInLocal()).getMaxY() <= top);
            }), "Gallery overlaps work at " + size[0]);
            check(fx(() -> node(stage, "#nav-graph").isVisible() && node(stage, "#overview-page") != null
                    && node(stage, ".overview") instanceof ScrollPane), "narrow actions");
        }
        size(stage, 1280, 800);
        System.out.println("Navigation, contextual graph, category, overview reuse and sizes passed");
    }


    private void restore() throws Exception {
        var previous = sample.context().session();
        var host = sample.host();
        var stage = sample.stage();
        var runtime = sample.runtime();
        var snapshot = ok(runtime.overview().load(query(sample)));
        var page = snapshot.pages().stream().filter(s -> s.caption().name().contains("岸与桥"))
                .findFirst().orElseThrow().caption().ref();
        var frame = snapshot.frames().stream().filter(s -> s.caption().name().contains("远眺"))
                .findFirst().orElseThrow().caption().ref();
        var issue = ok(runtime.dependencies().impacts(new Window(query(sample), 0, 50, null), page))
                .items().stream().flatMap(i -> i.causes().stream()).filter(i -> i.kind() == IssueKind.CHANGED)
                .findFirst().orElseThrow();
        var old = issue.actual();
        var current = ok(runtime.queries().summary(query(sample), old.asset())).current();
        check(!current.equals(old), "sample must have two versions");
        // Only create the plan through Core. No candidate participant and no generation request.
        var story = new UpdateStory(runtime, null, new DemoProject(previous, old, frame, page, issue.id()));
        var plan = story.create();
        ok(fx(() -> host.open(EvidenceViews.at(View.LIBRARY, previous, null))));
        check(fx(() -> active(sample) instanceof org.panelweft.editor.ui.LibraryTab), "Missing A library");
        ok(fx(() -> host.open(EvidenceViews.plan(previous, plan, story.replace.id()))));
        ok(fx(() -> host.open(EvidenceViews.at(View.HISTORY, previous, old))));
        until(() -> stage.getScene().lookup("#history-versions") instanceof TableView<?> table
                && table.getSelectionModel().getSelectedItem() instanceof VersionInfo v && old.equals(v.ref()));
        check(fx(() -> selected(stage, "plan")), "history changed the side panel");
        click(stage, "#nav-graph");
        until(() -> stage.getScene().lookup("#dependency-current") != null && node(stage, "#dependency-current").isVisible());
        click(stage, "#dependency-graph");
        until(() -> active(sample) instanceof GraphTab graph && graph.ready() && graph.exact.equals(old)
                && selected(stage, "graph"));
        ok(fx(() -> host.open(EvidenceViews.at(View.TRACE, previous, old))));
        var compare = new Location(View.COMPARE, previous, old.asset(), old, current, null, null, null,
                null, null, null, null);
        ok(fx(() -> host.open(compare)));
        until(() -> active(sample) instanceof CompareTab && selected(stage, "graph"));
        pair(stage, "tabs");
        ok(fx(() -> host.openGraph(EvidenceViews.at(View.TRACE, previous, page))));
        until(() -> active(sample) instanceof GraphTab graph && graph.ready() && graph.canvas.previewsReady());
        var panes = host.panes();
        change(() -> {
            for (int i = 0; i < 24; i++) {
                host.tabs().getSelectionModel().select(i % host.tabs().getTabs().size());
                panes.left(i % 2 == 0);
                panes.strip(i % 2 == 1);
                desktop.themeProperty().set(i % 2 == 0 ? Theme.LIGHT : Theme.DARK);
            }
        });
        click(stage, "#nav-settings");
        until(() -> active(sample).location().view() == View.SETTINGS);
        click(stage, "#compact");
        if (fx(() -> desktop.restoreProperty().get())) click(stage, "#restore");
        click(stage, "#restore");
        check(fx(() -> desktop.restoreProperty().get() && desktop.compactProperty().get()), "settings binding");
        shot(stage, "settings");
        ok(fx(() -> host.openGraph(EvidenceViews.at(View.TRACE, previous, page))));
        change(() -> {
            panes.restore(new UiPreferences(Theme.DARK, 249, 279, 154, true, true, true, true));
            panes.left(true);
            node(stage, "#nav-graph").requestFocus();
        });
        until(() -> active(sample) instanceof GraphTab graph && graph.ready() && graph.canvas.previewsReady()
                && selected(stage, "graph") && panes.leftShown() && panes.stripShown());
        shot(stage, "compact");
        check(fx(() -> stage.getScene().getFocusOwner() == node(stage, "#nav-graph")
                && node(stage, ".navigation").getStyleClass().contains("compact")
                && panes.tools.getOpacity() == 1 && panes.preview.getOpacity() == 1), "animation or focus");
        int n = fx(() -> host.tabs().getTabs().size());
        check(close(desktop, sample), "close sample");
        until(() -> launcher.isShowing() && ((ListView<?>) node(launcher, ".recent-projects")).getItems().size() == 2);
        pair(launcher, "recent");
        change(() -> desktop.themeProperty().set(Theme.DARK));
        stop();
        var file = WorkspaceHistory.file(home, previous.project());
        var data = LocalState.read(file);
        check(!data.toString().contains(previous.id().value().toString()), "persisted session");
        // Simulate a removed module, a nonexistent exact version and a malformed route alongside valid ones.
        data.setProperty("count", String.valueOf(n + 3));
        data.setProperty(n + ".view", "GENERATE");
        data.setProperty((n + 1) + ".view", "HISTORY");
        data.setProperty((n + 1) + ".asset", old.asset().value().toString());
        data.setProperty((n + 1) + ".version", randomUUID().toString());
        data.setProperty((n + 2) + ".view", "MISSING");
        LocalState.write(file, data);
        start();
        until(() -> launcher.isShowing() && ((ListView<?>) node(launcher, ".recent-projects")).getItems().size() == 2);
        input(launcher, "recent-search", "潮汐");
        change(() -> {
            var list = (ListView<?>) node(launcher, ".recent-projects");
            check(list.getItems().size() == 1 && list.getSelectionModel().getSelectedIndex() == 0, "recent search");
            key(list, KeyCode.ENTER);
        });
        until(() -> !launcher.isShowing() && desktop.windows().size() == 1);
        sample = fx(() -> desktop.windows().getFirst());
        var fresh = sample.context().session();
        check(fresh.project().equals(previous.project()) && !fresh.equals(previous), "session reuse");
        until(() -> active(sample) instanceof GraphTab graph && graph.ready() && graph.canvas.previewsReady());
        change(() -> {
            var h = sample.host();
            var tabs = h.tabs().getTabs().stream().map(t -> (WorkspaceTab) t.getUserData()).toList();
            check(tabs.stream().filter(org.panelweft.editor.ui.LibraryTab.class::isInstance).count() == 1,
                    "Restore one A library and reject unregistered generation");
            check(tabs.size() == n, "Unexpected restored tab count " + tabs.size() + " expected " + n);
            check(tabs.stream().map(WorkspaceTab::location).allMatch(l -> l.session() == null || fresh.equals(l.session())),
                    "stale session");
            check(tabs.stream().anyMatch(t -> t instanceof HistoryTab && old.equals(t.location().exact())), "history V1");
            check(tabs.stream().anyMatch(t -> t instanceof TraceTab && old.equals(t.location().exact())), "trace V1");
            check(tabs.stream().anyMatch(t -> t instanceof GraphTab && old.equals(t.location().exact())), "graph V1");
            check(tabs.stream().anyMatch(t -> t instanceof CompareTab && old.equals(t.location().exact())
                    && current.equals(t.location().compareWith())), "comparison");
            check(tabs.stream().anyMatch(t -> plan.equals(t.location().plan()) && story.replace.id().equals(t.location().step())),
                    "plan and step");
            check(active(sample).location().exact().equals(page) && selected(sample.stage(), "graph"), "active page");
            check(h.themes().current() == Theme.DARK && desktop.compactProperty().get(), "preferences");
            check(h.panes().preferences(Theme.DARK).left() == 249 && h.panes().preferences(Theme.DARK).bottom() == 154,
                    "panel state");
            System.out.println("Restored " + sample.stage().getScene().getWidth() + " x "
                    + sample.stage().getScene().getHeight() + " maximized=" + sample.stage().isMaximized());
            check(sample.stage().getScene().getWidth() == 1280 && sample.stage().getScene().getHeight() == 800,
                    "window dimensions");
            check(((Label) node(sample.stage(), ".footer .status")).getText().contains("3 个标签"), "no skip notice");
        });
        check(ok(sample.runtime().pending(Optional.of(fresh))).isEmpty(), "restored command");
        check(ok(sample.runtime().plans().get(query(sample), plan)).ordered().getFirst().state() == StepState.READY,
                "restore advanced plan");
        pair(sample.stage(), "restored");
        System.out.println("Rapid toggles, focus, preferences, " + n + " restored tabs, new session and 3 skipped passed");
    }

    private void leave() throws Exception {
        var stage = sample.stage();
        click(stage, "#nav-impact");
        click(stage, "#changes-all");
        until(() -> active(sample) instanceof ImpactTab tab && !((TableView<?>) tab.root.lookup(".table-view")).getItems().isEmpty());
        var impact = fx(() -> (ImpactTab) active(sample));
        var field = fx(() -> {
            var table = (TableView<?>) impact.root.lookup(".table-view");
            for (int i = 0; i < table.getItems().size(); i++) {
                if (((Issue) table.getItems().get(i)).kind() == IssueKind.CHANGED) {
                    table.getSelectionModel().select(i);
                    break;
                }
            }
            var reason = (TextField) impact.root.lookup(".text-field");
            reason.setText("尚未提交的复核说明");
            check(impact.dirty(), "dirty input");
            return reason;
        });
        for (var answer : List.of(ButtonType.NO, ButtonType.YES)) {
            var closing = fx(() -> desktop.requestClose(sample));
            until(() -> owned(stage) != null && owned(stage).getScene().getRoot() instanceof DialogPane);
            var dialog = fx(() -> owned(stage));
            if (answer == ButtonType.NO) shot(dialog, "close-confirm");
            change(() -> ((Button) ((DialogPane) dialog.getScene().getRoot()).lookupButton(answer)).fire());
            boolean accepted = waitFor(closing);
            if (answer == ButtonType.NO) {
                check(!accepted && fx(() -> stage.isShowing() && field.getText().contains("尚未提交") && impact.dirty()),
                        "cancel lost input");
            } else check(accepted && fx(() -> launcher.isShowing() && !stage.isShowing()), "discard and close");
        }
        click(launcher, "#welcome-settings");
        var options = fx(() -> owned(launcher));
        click(options, "#reopen");
        change(() -> ((Button) ((DialogPane) options.getScene().getRoot()).lookupButton(
                ((DialogPane) options.getScene().getRoot()).getButtonTypes().getFirst())).fire());
        stop();
        start();
        until(() -> desktop.windows().size() == 1);
        check(fx(() -> desktop.windows().getFirst().id().equals(sample.id()) && !launcher.isShowing()), "startup reopen");
        sample = fx(() -> desktop.windows().getFirst());
        click(sample.stage(), "#project-home");
        if (!fx(() -> selected(sample.stage(), "library"))) click(sample.stage(), "#nav-library");
        until(() -> active(sample) instanceof OverviewTab && sample.host().panes().leftShown());
        check(close(desktop, sample), "close last");
        until(launcher::isShowing);
        until(() -> node(launcher, ".recent-projects").lookupAll(".list-cell").stream()
                .anyMatch(n -> n instanceof ListCell<?> cell && cell.getItem() instanceof ProjectRuntime.Recent row
                        && row.id().equals(sample.id())));
        change(() -> {
            var cell = node(launcher, ".recent-projects").lookupAll(".list-cell").stream()
                    .filter(n -> n instanceof ListCell<?> c && c.getItem() instanceof ProjectRuntime.Recent row
                            && row.id().equals(sample.id())).findFirst().orElseThrow();
            cell.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 5, 5, 5, 5, MouseButton.PRIMARY, 2,
                    false, false, false, false, false, false, false, false, false, true, null));
        });
        until(() -> desktop.windows().size() == 1 && !launcher.isShowing());
        sample = fx(() -> desktop.windows().getFirst());
        until(() -> active(sample) instanceof OverviewTab && sample.host().panes().leftShown());
        check(close(desktop, sample), "close restored overview");
        until(launcher::isShowing);
        System.out.println("Review cancel/discard, last close, auto reopen, double-click and overview explorer passed");
    }

    private void maximizeAndLargeScreens() throws Exception {
        change(() -> desktop.restoreProperty().set(false));
        var directory = sample.context().project().directory();
        ok(fx(() -> desktop.open(null, directory)));
        sample = fx(() -> desktop.windows().getFirst());
        pictures(sample.stage());
        size(sample.stage(), 1022, 664);
        var normal = fx(() -> sample.bounds().snapshot());
        change(() -> sample.stage().setMaximized(true));
        until(() -> sample.stage().isMaximized());
        Thread.sleep(550);
        check(close(desktop, sample), "close maximized");
        ok(fx(() -> desktop.open(null, directory)));
        sample = fx(() -> desktop.windows().getFirst());
        pictures(sample.stage());
        until(() -> sample.stage().isMaximized());
        var bounds = fx(() -> sample.bounds().snapshot());
        check(bounds.width() == normal.width() && bounds.height() == normal.height(), "lost normal size");
        System.out.println("Restored maximization, normal rectangle " + bounds);
        shot(sample.stage(), "maximized");
        change(() -> sample.stage().setMaximized(false));
        until(() -> !sample.stage().isMaximized());
        Thread.sleep(600);
        for (int[] requested : new int[][]{{1440,900},{1920,1080}}) {
            size(sample.stage(), requested[0], requested[1]);
            shot(sample.stage(), "overview-" + requested[0]);
        }
        check(close(desktop, sample), "close large");
    }

    private void missingStartup() throws Exception {
        var directory = sample.context().project().directory();
        stop();
        var moved = Files.move(directory, root.resolve("迁移的项目"));
        start();
        until(() -> launcher.isShowing() && node(launcher, ".recent-projects").lookupAll(".list-cell").stream()
                .anyMatch(n -> n instanceof ListCell<?> c && c.getItem() instanceof ProjectRuntime.Recent row
                        && row.id().equals(sample.id()) && row.problem() != null));
        shot(launcher, "missing-directory");
        change(() -> {
            var cell = (ListCell<?>) node(launcher, ".recent-projects").lookupAll(".list-cell").stream()
                    .filter(n -> n instanceof ListCell<?> c && c.getItem() instanceof ProjectRuntime.Recent row
                            && row.id().equals(sample.id())).findFirst().orElseThrow();
            cell.getContextMenu().getItems().getLast().fire();
        });
        until(() -> ((ListView<?>) node(launcher, ".recent-projects")).getItems().size() == 1);
        check(Files.exists(moved.resolve("panelweft.sqlite")), "removal deleted project");
        ok(fx(() -> desktop.open(sample.id(), moved)));
        sample = fx(() -> desktop.windows().getFirst());
        pictures(sample.stage());
        check(close(desktop, sample), "close relocated project");
        System.out.println("Missing auto-open returned to launcher, removal and relocated identity passed");
    }

    /** Optional real-time JavaFX recording. No other window or desktop pixels are read. */
    private void record() throws Exception {
        size(launcher, 1280, 800);
        change(() -> {
            desktop.restoreProperty().set(false);
            desktop.compactProperty().set(false);
            desktop.themeProperty().set(Theme.LIGHT);
        });
        var encoder = new ProcessBuilder("ffmpeg", "-nostdin", "-loglevel", "error", "-f", "rawvideo",
                "-pixel_format", "bgra", "-video_size", "1280x800", "-framerate", "15", "-i", "pipe:0",
                "-an", "-c:v", "libx264", "-crf", "18", "-pix_fmt", "yuv420p", "-movflags", "+faststart",
                out.resolve("walkthrough.mp4").toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        var recording = new java.util.concurrent.atomic.AtomicBoolean(true);
        var frames = CompletableFuture.runAsync(() -> {
            var pixels = new byte[1280 * 800 * 4];
            long start = System.nanoTime();
            int count = 0;
            try (var stream = encoder.getOutputStream()) {
                while (recording.get()) {
                    fx(() -> {
                        Scene scene = launcher.isShowing() ? launcher.getScene()
                                : desktop.windows().getFirst().stage().getScene();
                        check(scene.getWidth() == 1280 && scene.getHeight() == 800, "recording size");
                        scene.snapshot(null).getPixelReader().getPixels(0, 0, 1280, 800,
                                PixelFormat.getByteBgraInstance(), pixels, 0, 1280 * 4);
                        return null;
                    });
                    do {
                        stream.write(pixels);
                        count++;
                    } while (System.nanoTime() - start > count * 1_000_000_000L / 15);
                    long delay = start + count * 1_000_000_000L / 15 - System.nanoTime();
                    if (delay > 0) TimeUnit.NANOSECONDS.sleep(delay);
                }
            } catch (Exception error) { throw new CompletionException(error); }
        });
        try {
            Thread.sleep(950);
            input(launcher, "recent-search", "潮汐");
            Thread.sleep(600);
            change(() -> key(node(launcher, ".recent-projects"), KeyCode.ENTER));
            until(() -> desktop.windows().size() == 1 && !launcher.isShowing());
            sample = fx(() -> desktop.windows().getFirst());
            var stage = sample.stage();
            pictures(stage);
            Thread.sleep(1200);
            click(stage, "#overview-frame");
            Thread.sleep(850);
            change(() -> openMenu(sample.host().panes().tools.lookupAll(".tree-cell").stream()
                    .filter(n -> n instanceof TreeCell<?> cell && cell.getContextMenu() != null
                            && cell.lookup(".tree-asset") instanceof Label title && title.getText().contains("远眺"))
                    .map(TreeCell.class::cast).findFirst().orElseThrow(), "查看依赖图"));
            until(() -> active(sample) instanceof GraphTab graph && graph.ready());
            Thread.sleep(1350);
            click(stage, "#nav-library");
            Thread.sleep(850);
            change(() -> ((MenuBar) node(stage, ".menu-bar")).getMenus().stream()
                    .filter(m -> "视图".equals(m.getText())).flatMap(m -> m.getItems().stream())
                    .filter(m -> m.getText() != null && m.getText().contains("主题")).findFirst().orElseThrow().fire());
            Thread.sleep(1000);
            click(stage, "#nav-impact");
            click(stage, "#changes-all");
            Thread.sleep(1100);
            click(stage, "#nav-plan");
            click(stage, "#plans-all");
            Thread.sleep(1000);
            click(stage, "#project-home");
            Thread.sleep(1400);
            check(close(desktop, sample), "record close");
            Thread.sleep(900);
        } finally {
            recording.set(false);
            waitFor(frames);
            check(encoder.waitFor(25, TimeUnit.SECONDS) && encoder.exitValue() == 0, "video encoder");
        }
    }

    public static void main(String[] args) throws Exception {
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        var probe = new LifecycleProbe(Path.of(args[0]));
        try {
            probe.start();
            var empty = probe.create();
            probe.multiple(empty);
            probe.navigation();
            probe.restore();
            probe.leave();
            if (Boolean.getBoolean("panelweft.record")) probe.record();
            probe.maximizeAndLargeScreens();
            probe.missingStartup();
            System.out.println("Lifecycle probe passed");
        } finally {
            try { if (probe.desktop != null) probe.stop(); }
            finally { Platform.exit(); }
        }
    }
}

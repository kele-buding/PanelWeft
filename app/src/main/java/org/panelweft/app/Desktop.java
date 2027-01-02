package org.panelweft.app;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.beans.property.*;
import javafx.beans.value.ChangeListener;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.stage.DirectoryChooser;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.core.Results;
import org.panelweft.ui.*;

import static java.util.concurrent.CompletableFuture.completedFuture;

/** Owns the FX windows. The launcher never borrows an open project's session or worker. */
final class Desktop implements AutoCloseable {
    record ProjectWindow(Stage stage, FxWorkbench host, ProjectRuntime runtime, Context context,
                         WindowPlacement.Tracker bounds) {
        ProjectId id() { return context.project().id(); }
    }

    private final Path home;
    private final ProjectRuntime catalog;
    private final Stage launcher;
    private final WelcomeView welcome;
    private final ThemeManager themes;
    private final ObjectProperty<Theme> theme;
    private final BooleanProperty compact = new SimpleBooleanProperty();
    private final BooleanProperty reopen = new SimpleBooleanProperty();
    private final BooleanProperty restore = new SimpleBooleanProperty();
    private final ChangeListener<Boolean> motionListener = (p, old, next) -> setting("reduced", next);
    private final Map<ProjectId, ProjectWindow> projects = new LinkedHashMap<>();
    private final Set<ProjectId> closing = new HashSet<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("panelweft-desktop").daemon().factory());
    private WindowPlacement placement;
    private CreateDialog wizard;
    private SampleDialog example;
    private boolean opening, quitting, stopped;

    Desktop(Stage primary, Path home, ProjectRuntime catalog, Properties options) {
        this.home = home;
        this.catalog = catalog;
        launcher = primary;
        Platform.setImplicitExit(false);
        theme = new SimpleObjectProperty<>(catalog.layout().theme());
        compact.set(Boolean.parseBoolean(options.getProperty("compact")));
        reopen.set(Boolean.parseBoolean(options.getProperty("reopen")));
        restore.set(Boolean.parseBoolean(options.getProperty("restore", "true")));
        Motion.reducedProperty().set(Boolean.getBoolean("panelweft.reduceMotion")
                || Boolean.parseBoolean(options.getProperty("reduced")));
        placement = WindowPlacement.read(options);
        welcome = new WelcomeView(this, catalog);
        var root = new BorderPane(welcome.root());
        launcher.setOnHidden(e -> welcome.hidden());
        themes = new ThemeManager(root, theme.get());
        theme.addListener((p, old, next) -> {
            themes.set(next);
            var palette = new Properties();
            palette.setProperty("theme", next.name());
            update("workspace.properties", palette);
        });
        compact.addListener((p, old, next) -> setting("compact", next));
        reopen.addListener((p, old, next) -> setting("reopen", next));
        restore.addListener((p, old, next) -> setting("restore", next));
        Motion.reducedProperty().addListener(motionListener);
        launcher.setTitle("欢迎使用 PanelWeft");
        launcher.setScene(scene(root));
        WindowPlacement.initial(true).apply(launcher);
        launcher.setOnCloseRequest(event -> {
            event.consume();
            if (opening || focusDialog()) return;
            if (projects.isEmpty()) quit();
            else launcher.hide();
        });
    }

    private static Scene scene(javafx.scene.Parent root) {
        var scene = new Scene(root);
        scene.getStylesheets().add(Desktop.class.getResource("workbench.css").toExternalForm());
        return scene;
    }

    List<ProjectWindow> windows() { return List.copyOf(projects.values()); }
    ObjectProperty<Theme> themeProperty() { return theme; }
    BooleanProperty compactProperty() { return compact; }
    BooleanProperty reopenProperty() { return reopen; }
    BooleanProperty restoreProperty() { return restore; }

    void start() {
        if (!reopen.get()) { welcome(); return; }
        opening = true;
        catalog.recentEntries().whenCompleteAsync((reply, error) -> {
            opening = false;
            if (error != null || reply.status() != Status.OK || reply.value().isEmpty()) {
                welcome();
                return;
            }
            var last = reply.value().stream().filter(row -> row.opened() != null).findFirst();
            if (last.isEmpty() || last.get().problem() != null) welcome();
            else open(last.get().id(), last.get().directory());
        }, Platform::runLater);
    }

    private static void focus(Stage stage) {
        if (stage.isIconified()) {
            stage.setIconified(false);
            // The native window manager may finish restoring after this pulse.
            Platform.runLater(() -> {
                if (stage.isShowing() && !stage.isIconified()) {
                    stage.toFront();
                    stage.requestFocus();
                }
            });
        }
        stage.toFront();
        stage.requestFocus();
    }

    void welcome() {
        if (quitting) return;
        welcome.message("");
        welcome.refresh();
        if (!launcher.isShowing()) {
            if (Double.isFinite(launcher.getWidth())) {
                new WindowPlacement(launcher.getX(), launcher.getY(), launcher.getWidth(),
                        launcher.getHeight(), false).apply(launcher);
            }
            launcher.show();
            Motion.fade(welcome.root());
        }
        focus(launcher);
        focusDialog();
    }

    private boolean focusDialog() {
        if (wizard != null) wizard.focus();
        else if (example != null) example.focus();
        else return false;
        return true;
    }

    boolean hasWindow(ProjectRuntime.Recent recent) {
        var window = projects.get(recent.id());
        return window != null && !closing.contains(window.id())
                && window.context().project().directory().equals(recent.directory());
    }

    void settings() {
        var dialog = new Dialog<Void>();
        dialog.initOwner(launcher);
        dialog.initModality(javafx.stage.Modality.WINDOW_MODAL);
        dialog.setTitle("应用设置");
        var panel = StartViews.settings(themes, this, catalog.launcherServices(), () -> {
            compact.set(false);
            projects.values().forEach(w -> w.host().resetLayout());
            remember(UiPreferences.DEFAULT);
            welcome.flash("已恢复默认布局");
        });
        var pane = dialog.getDialogPane();
        pane.setContent(panel.content());
        pane.setPrefSize(480, 410);
        var done = new ButtonType("完成", ButtonBar.ButtonData.CANCEL_CLOSE);
        pane.getButtonTypes().add(done);
        pane.lookupButton(done).getStyleClass().add("primary");
        dialog.setOnHidden(e -> panel.close());
        dialog.show();
    }

    void create() {
        if (opening || quitting) return;
        if (focusDialog()) return;
        if (!launcher.isShowing()) welcome();
        wizard = new CreateDialog(launcher, this, catalog);
        wizard.onHidden(() -> {
            wizard = null;
            if (launcher.isShowing()) welcome.refresh();
        });
        wizard.show();
    }

    private Stage owner() {
        return projects.values().stream().map(ProjectWindow::stage).filter(Stage::isFocused)
                .findFirst().orElse(launcher);
    }

    void open() {
        if (opening || quitting || focusDialog()) return;
        var picker = new DirectoryChooser();
        picker.setTitle("打开 PanelWeft 项目文件夹");
        var selected = picker.showDialog(owner());
        if (selected != null) open(null, selected.toPath());
    }

    void sample() {
        if (opening || quitting || focusDialog()) return;
        example = new SampleDialog(owner(), this, catalog);
        example.onHidden(() -> {
            example = null;
            if (launcher.isShowing()) welcome.refresh();
        });
        example.show();
    }

    /** Offline probes use the same project service without showing the interactive form. */
    CompletionStage<Result<Unit>> sample(Path parent) {
        return launch(null, parent, Launch.NEW_SAMPLE);
    }

    CompletionStage<Result<Unit>> openSample(ProjectId expected, Path directory, boolean beforeChange) {
        return launch(Objects.requireNonNull(expected), directory, beforeChange ? Launch.BEFORE_CHANGE : Launch.FILL_SAMPLE);
    }

    CompletionStage<Result<Unit>> open(ProjectId expected, Path directory) {
        return launch(expected, directory, Launch.OPEN);
    }

    private enum Launch {
        OPEN, NEW_SAMPLE, FILL_SAMPLE, BEFORE_CHANGE;

        boolean populating() { return this == FILL_SAMPLE || this == BEFORE_CHANGE; }
    }

    private CompletionStage<Result<Unit>> launch(ProjectId expected, Path directory, Launch mode) {
        if (opening || quitting || stopped) return FxWorkbench.failure(Code.STATE_CONFLICT, "请等待当前项目打开");
        opening = true;
        boolean sample = mode != Launch.OPEN;
        welcome.begin(expected, directory, sample ? "正在创建示例副本…" : "正在打开…");
        var source = owner();
        String progress = sample ? "正在创建《潮汐邮局》副本…" : "正在打开项目…";
        var origin = projects.values().stream().filter(w -> w.stage() == source).findFirst();
        if (origin.isPresent()) origin.get().host().notifyUser(progress, Optional.empty());
        // All filesystem, catalog and sample work runs off the FX thread.
        var existing = windows();
        boolean resume = restore.get();
        // A retry is no longer a first-time discovery. Pin the identity even if acquiring the lock fails.
        var identity = new AtomicReference<>(expected);
        return CompletableFuture.supplyAsync(() -> prepare(existing, identity, directory, mode, resume), io)
                .thenComposeAsync(result -> {
                    if (result.status() != Status.OK) return completedFuture(Results.<Unit>fail(result.problem().code()));
                    var prepared = result.value();
                    var current = projects.get(prepared.context().project().id());
                    if (prepared.runtime() == null) {
                        if (current == null || closing.contains(current.id())) {
                            return FxWorkbench.<Unit>failure(Code.STATE_CONFLICT, "此窗口正在关闭");
                        }
                        focus(current.stage());
                        current.host().notifyUser("已定位到项目窗口", Optional.empty());
                        return FxWorkbench.success(Unit.DONE);
                    }
                    return present(prepared);
                }, Platform::runLater).handleAsync((result, error) -> {
                    opening = false;
                    welcome.end();
                    if (error == null && result.status() == Status.OK) {
                        launcher.hide();
                        origin.filter(w -> projects.containsValue(w)).ifPresent(w ->
                                w.host().notifyUser(sample ? "已创建并打开示例副本" : "已定位到项目窗口", Optional.empty()));
                        return result;
                    }
                    Code code = error != null ? Code.INTERNAL : result.problem().code();
                    // The creation form owns its error and original operation. Never retry a seed from a banner.
                    if (wizard != null || example != null) return Results.<Unit>fail(code);
                    if (!launcher.isShowing() && (projects.isEmpty() || code == Code.RESOURCE_BUSY)) welcome();
                    else if (launcher.isShowing()) welcome.refresh();
                    String reason = switch (code) {
                        case RESOURCE_BUSY -> "项目被另一个程序实例占用，请在该实例中关闭项目后重试。";
                        case INVALID_ARGUMENT -> "所选文件夹属于另一个项目，请选择原项目文件夹。";
                        case STATE_CONFLICT -> "此项目已在其他位置打开或正在关闭，请核对后重试。";
                        case FORBIDDEN -> "没有项目读写权限，请检查目录权限后重试。";
                        case INTERNAL -> "工作台未能启动。请检查最近项目并重新打开。";
                        case PENDING -> "打开结果待核对，请先检查原操作。";
                        default -> sample ? "示例未能打开。请检查目标目录和可用空间，并核对最近项目。"
                                : "无法读取项目，请检查所选文件夹和访问权限。";
                    };
                    if (launcher.isShowing()) {
                        var target = identity.get();
                        welcome.failed(target, directory, reason, code == Code.INVALID_ARGUMENT);
                    } else if (origin.isPresent() && projects.containsValue(origin.get())) {
                        origin.get().host().notifyUser(reason, Optional.empty());
                    }
                    return Results.<Unit>fail(code);
                }, Platform::runLater);
    }

    private record Prepared(ProjectRuntime runtime, Context context, WorkspaceHistory history) {}

    private Result<Prepared> prepare(List<ProjectWindow> open, AtomicReference<ProjectId> identity, Path directory,
                                     Launch mode, boolean resume) {
        var expected = identity.get();
        ProjectRuntime runtime = null;
        boolean filling = false;
        try {
            var path = directory.toRealPath();
            if (mode == Launch.NEW_SAMPLE) path = SamplePaths.next(path);
            else {
                var info = ProjectRuntime.inspect(path);
                if (expected != null && !info.id().equals(expected)) return Results.fail(Code.INVALID_ARGUMENT);
                expected = info.id();
                identity.set(expected);
                for (var window : open) {
                    var original = window.context().project().directory();
                    boolean samePath = original.equals(path)
                            || window.id().equals(expected) && Files.isSameFile(original, path);
                    if (samePath && window.id().equals(expected)) {
                        if (mode.populating()) return Results.fail(Code.RESOURCE_BUSY);
                        return Results.ok(new Prepared(null, window.context(), null));
                    }
                    if (samePath || window.id().equals(expected)) return Results.fail(Code.STATE_CONFLICT);
                }
            }
            runtime = catalog.projectWindow();
            Context context;
            if (mode == Launch.NEW_SAMPLE) {
                SampleProject.seed(runtime, path, true);
                context = runtime.current().toCompletableFuture().join().value().orElseThrow();
            } else {
                var result = runtime.open(null, expected, path).toCompletableFuture().join();
                if (result.status() != Status.OK) {
                    runtime.close();
                    return Results.fail(result.problem().code());
                }
                context = result.value();
                if (mode.populating()) {
                    // After this point an interrupted sample may have committed some of its writes.
                    filling = true;
                    if (mode == Launch.BEFORE_CHANGE) SampleProject.beforeChange(runtime, context.session());
                    else SampleProject.populate(runtime, context.session(), true);
                }
            }
            var state = resume ? LocalState.read(WorkspaceHistory.file(home, context.project().id())) : new Properties();
            return Results.ok(new Prepared(runtime, context, WorkspaceHistory.decode(state, context.session())));
        } catch (IOException | RuntimeException error) {
            if (runtime != null) runtime.close();
            return filling ? Results.fail(Code.PENDING) : Results.storageFailure(error);
        }
    }

    private CompletionStage<Result<Unit>> present(Prepared prepared) {
        var runtime = prepared.runtime();
        Stage stage;
        FxWorkbench host;
        try {
            stage = new Stage();
            host = new FxWorkbench(runtime, this);
        } catch (RuntimeException failure) {
            io.execute(runtime::close);
            return FxWorkbench.failure(Code.INTERNAL, "工作台未能启动");
        }
        try {
            runtime.onLeave(host::prepareLeave, host::refreshSession);
            EvidenceViews.install(runtime, host);
            var info = prepared.context().project();
            stage.setScene(scene(host.root()));
            stage.setTitle(info.name() + " — PanelWeft");
            stage.setOnCloseRequest(e -> { e.consume(); close(host); });
            var bounds = new WindowPlacement.Tracker(stage, placement);
            var window = new ProjectWindow(stage, host, runtime, prepared.context(), bounds);
            host.refreshSession();
            return prepared.history().restore(host, prepared.context().session()).thenApplyAsync(skipped -> {
                bounds.show();
                projects.put(info.id(), window);
                focus(stage);
                if (!host.registered(org.panelweft.ui.View.GENERATE)) {
                    host.notifyUser("生成服务未就绪，AI 生成和排版暂不可用。请核对项目后重新打开。", Optional.empty());
                } else if (skipped > 0) host.notifyUser("有 " + skipped + " 个标签已失效或暂不可用，已跳过", Optional.empty());
                return Results.ok(Unit.DONE);
            }, Platform::runLater).whenCompleteAsync((done, error) -> {
                if (error != null) {
                    projects.remove(info.id(), window);
                    stage.hide();
                    dispose(host, runtime);
                }
            }, Platform::runLater);
        } catch (RuntimeException failure) {
            dispose(host, runtime);
            return FxWorkbench.failure(Code.INTERNAL, "工作台未能启动");
        }
    }

    private void dispose(FxWorkbench host, ProjectRuntime runtime) {
        try { host.close(); }
        finally { io.execute(runtime::close); }
    }

    void close(FxWorkbench host) {
        if (!quitting) windows().stream().filter(w -> w.host() == host).findFirst().ifPresent(this::requestClose);
    }

    CompletionStage<Boolean> requestClose(ProjectWindow window) {
        if (!projects.containsValue(window) || !closing.add(window.id())) return completedFuture(false);
        var host = window.host();
        var snapshot = WorkspaceHistory.capture(host, window.context().session());
        var geometry = window.bounds().snapshot();
        return host.prepareExit().handleAsync((allowed, error) -> {
            closing.remove(window.id());
            if (error != null || !allowed) {
                focus(window.stage());
                host.notifyUser("关闭已取消。请检查未保存的编辑、待核对的操作或正在运行的任务。", Optional.empty());
                return false;
            }
            projects.remove(window.id());
            placement = geometry;
            var bounds = new Properties();
            placement.put(bounds);
            update("desktop.properties", bounds);
            persist(WorkspaceHistory.file(home, window.id()), snapshot, false);
            window.stage().hide();
            dispose(host, window.runtime());
            if (projects.isEmpty() && !quitting) welcome();
            else if (launcher.isShowing()) welcome.refresh();
            return true;
        }, Platform::runLater);
    }

    void quit() {
        if (opening || quitting || !closing.isEmpty()) return;
        if (focusDialog()) return;
        quitting = true;
        CompletionStage<Boolean> chain = completedFuture(true);
        for (var window : windows()) {
            chain = chain.thenComposeAsync(ok -> ok ? requestClose(window) : completedFuture(false), Platform::runLater);
        }
        chain.whenCompleteAsync((success, error) -> {
            if (error != null || !success) { quitting = false; return; }
            close();
            Platform.exit();
        }, Platform::runLater);
    }

    void reveal(Path directory) {
        CompletableFuture.runAsync(() -> {
            try {
                if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Not a directory");
                var desktop = java.awt.Desktop.getDesktop();
                if (desktop.isSupported(java.awt.Desktop.Action.BROWSE_FILE_DIR)) {
                    desktop.browseFileDirectory(directory.toFile());
                } else {
                    var parent = directory.getParent();
                    desktop.open((parent == null ? directory : parent).toFile());
                }
            }
            catch (IOException error) { throw new CompletionException(error); }
        }).whenCompleteAsync((ignored, error) -> {
            if (error != null) feedback("无法打开目录，请检查路径与访问权限，或复制项目路径。");
        }, Platform::runLater);
    }

    void copyPath(Path path) {
        var content = new ClipboardContent();
        content.putString(path.toString());
        if (Clipboard.getSystemClipboard().setContent(content)) {
            if (launcher.isShowing()) welcome.flash("已复制项目路径");
            else feedback("已复制项目路径");
        } else feedback("无法复制项目路径，请重试。");
    }

    private void feedback(String text) {
        if (stopped) return;
        if (launcher.isShowing()) welcome.message(text);
        else projects.values().stream().filter(w -> w.stage().isFocused()).findFirst()
                .or(() -> projects.values().stream().findFirst()).ifPresent(w -> w.host().notifyUser(text, Optional.empty()));
    }

    CompletionStage<Void> remember(UiPreferences layout) {
        var values = layout.properties();
        values.remove("theme");
        return update("workspace.properties", values);
    }

    private void setting(String name, boolean value) {
        var changes = new Properties();
        changes.setProperty(name, Boolean.toString(value));
        update("desktop.properties", changes);
    }

    private CompletionStage<Void> update(String file, Properties changes) {
        return persist(home.resolve(file), changes, true);
    }

    private CompletionStage<Void> persist(Path file, Properties data, boolean merge) {
        return CompletableFuture.runAsync(() -> {
            try {
                if (merge) LocalState.update(file, data);
                else LocalState.write(file, data);
            } catch (IOException error) { throw new CompletionException(error); }
        }, io).whenCompleteAsync((ignored, error) -> {
            if (error != null) feedback("无法保存工作区，请检查本机目录权限。");
        }, Platform::runLater);
    }

    @Override public void close() {
        if (stopped) return;
        stopped = true;
        Motion.reducedProperty().removeListener(motionListener);
        welcome.close();
        themes.close();
        launcher.hide();
        for (var window : projects.values()) {
            window.stage().hide();
            dispose(window.host(), window.runtime());
        }
        projects.clear();
        io.execute(catalog::close);
        io.shutdown();
    }

    void awaitDisposal() throws InterruptedException { io.awaitTermination(30, TimeUnit.SECONDS); }
}

package org.panelweft.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.stage.Screen;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.app.Desktop.ProjectWindow;
import org.panelweft.app.ProjectRuntime.Recent;
import org.panelweft.ui.Theme;
import org.panelweft.ui.Typography;
import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** W01–05 and W08. Production stages and new disposable projects, no project from the user's catalog. */
public final class LauncherFinishProbe {
    private final LifecycleProbe windows;
    private final Desktop desktop;
    private final Stage launcher;
    private final Path out;

    private LauncherFinishProbe(LifecycleProbe windows, Path out) {
        this.windows = windows;
        desktop = windows.desktop();
        launcher = windows.launcher();
        this.out = out;
    }

    @SuppressWarnings("unchecked")
    private ListView<Recent> list() {
        return (ListView<Recent>) node(launcher, ".recent-projects");
    }

    private ListCell<?> row(ProjectId id) {
        return list().lookupAll(".list-cell").stream().filter(n -> n instanceof ListCell<?> cell
                && cell.getItem() instanceof Recent r && r.id().equals(id) && !cell.isEmpty())
                .map(ListCell.class::cast).findFirst().orElse(null);
    }

    private void ready(int count) throws Exception {
        until(() -> launcher.isShowing() && !list().isDisabled() && list().getItems().size() == count
                && list().getItems().stream().allMatch(r -> row(r.id()) != null));
    }

    private Stage confirm() throws Exception {
        click(launcher, "#sample-project");
        until(() -> owned(launcher) != null);
        var dialog = fx(() -> owned(launcher));
        until(() -> !node(dialog, "#sample-submit").isDisabled() && preview(dialog).isAbsolute());
        check(fx(() -> dialog.getTitle().equals("体验示例项目")), "Sample title");
        return dialog;
    }

    private Path preview(Stage dialog) {
        return Path.of(((Label) node(dialog, "#sample-directory")).getText());
    }

    private ProjectWindow create(Stage dialog) throws Exception {
        var target = fx(() -> preview(dialog));
        change(() -> {
            var submit = (Button) node(dialog, "#sample-submit");
            submit.fire();
            check(submit.isDisabled(), "Duplicate creation not blocked");
            submit.fire();
        });
        until(() -> desktop.windows().size() == 1 && !launcher.isShowing() && !dialog.isShowing());
        var project = fx(() -> desktop.windows().getFirst());
        check(project.context().project().directory().equals(target.toRealPath()), "Wrong preview path");
        pictures(project.stage());
        check(ok(project.runtime().overview().load(query(project))).counts().size() == 10, "Incomplete sample");
        return project;
    }

    private void activate(ProjectId id) throws Exception {
        until(() -> row(id) != null && !list().isDisabled());
        change(() -> ((Button) row(id).lookup(".recent-action")).fire());
        until(() -> desktop.windows().stream().anyMatch(w -> w.id().equals(id)) && !launcher.isShowing());
    }

    private ProjectWindow firstCopy() throws Exception {
        ready(0);
        until(() -> list().getPlaceholder() != null);
        change(() -> {
            var create = node(launcher, "#new-project");
            for (var selector : List.of("#open-project", "#sample-project")) {
                var button = node(launcher, selector);
                check(button.getLayoutBounds().getWidth() == create.getLayoutBounds().getWidth()
                        && !button.getStyleClass().contains("flat"), "Launcher button size/style");
            }
            check(!node(launcher, "#launcher-recovery").isVisible(), "Unexpected recovery");
        });
        windows.pair(launcher, "welcome");
        var cancelled = confirm();
        var destination = fx(() -> preview(cancelled));
        windows.pair(cancelled, "sample");
        var collision = Files.writeString(windows.root().resolve("已存在的文件"), "untouched");
        input(cancelled, "sample-parent", collision.toString());
        until(() -> ((Label) node(cancelled, "#sample-status")).getText().contains("是文件"));
        check(fx(() -> ((TextField) node(cancelled, "#sample-parent")).getText().equals(collision.toString())),
                "Lost invalid location");
        click(cancelled, "#sample-cancel");
        ready(0);
        check(Files.notExists(destination) && Files.readString(collision).equals("untouched"), "Cancel wrote data");
        var project = create(confirm());
        var id = project.id();
        check(close(desktop, project), "Close first");
        ready(1);
        activate(id);
        var reopened = fx(() -> desktop.windows().getFirst());
        check(!reopened.context().session().equals(project.context().session()), "Not reopened");
        check(close(desktop, reopened), "Close reopened project");
        ready(1);
        System.out.println("W01 default sample preview, validation, cancellation, create once and reopen passed");
        return project;
    }

    private ProjectWindow secondCopy(ProjectWindow first) throws Exception {
        var location = first.context().project().directory();
        var marker = Files.writeString(location.resolve("exports/个人修改.txt"), "保留");
        var next = create(confirm());
        check(!next.id().equals(first.id()) && !Files.isSameFile(location, next.context().project().directory())
                && Files.readString(marker).equals("保留"), "Reused or changed the first project");
        check(close(desktop, next), "Close second");
        ready(2);
        for (var project : List.of(first, next)) {
            var directory = project.context().project().directory();
            var caption = (project == first ? directory.getParent() : directory).getFileName().toString();
            until(() -> row(project.id()).lookup(".recent-hint") instanceof Label hint && hint.isVisible()
                    && hint.getText().equals(caption) && !hint.getText().equals(project.context().project().name())
                    && ((Label) row(project.id()).lookup(".recent-path")).getTooltip().getText().equals(directory.toString()));
        }
        windows.pair(launcher, "duplicates");
        size(launcher, 865, 592);
        windows.pair(launcher, "recent-865");
        System.out.println("W02 two distinct sample identities, directory hints and preserved user file passed");
        return next;
    }

    private ContextMenu popup(ProjectId id, boolean more) throws Exception {
        var menu = fx(() -> {
            var cell = row(id);
            if (more) ((Button) cell.lookup(".recent-more")).fire();
            else {
                var screen = cell.localToScreen(cell.getLayoutBounds());
                cell.fireEvent(new ContextMenuEvent(ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                        15, 15, screen.getMaxX() - 5, screen.getMaxY() - 5, false, null));
            }
            check(cell.getContextMenu().isShowing(), "Did not display popup on " + (more ? "more" : "row"));
            return cell.getContextMenu();
        });
        until(menu::isShowing);
        change(() -> {
            check(list().getSelectionModel().getSelectedItem().id().equals(id), "Popup addressed a different row");
            var labels = menu.getItems().stream().map(i -> i instanceof SeparatorMenuItem ? "-" : i.getText()).toList();
            check(labels.equals(List.of("打开项目", "-", RecentNames.revealLabel(System.getProperty("os.name")),
                    "复制项目路径", "-", "从最近项目移除")), "Menu commands " + labels);
            var rect = Screen.getPrimary().getVisualBounds();
            check(menu.getX() >= rect.getMinX() - 1 && menu.getX() + menu.getWidth() <= rect.getMaxX() + 1
                    && menu.getY() + menu.getHeight() <= rect.getMaxY() + 1, "Clipped context menu");
        });
        return menu;
    }

    private void menuPair(ProjectId id) throws Exception {
        for (var theme : Theme.values()) {
            change(() -> desktop.themeProperty().set(theme));
            var menu = popup(id, false);
            Thread.sleep(180);
            var shot = fx(() -> {
                var scene = menu.getScene();
                var text = (Label) scene.lookup(".menu-item .label");
                check(text.getTextFill().equals(theme.ink), "Unreadable popup");
                return raster(scene.snapshot(null));
            });
            ImageIO.write(shot, "png", out.resolve(theme.name().toLowerCase(Locale.ROOT) + "-menu.png").toFile());
            change(() -> {
                var content = menu.getSkin().getNode();
                key(content, KeyCode.DOWN);
                key(content, KeyCode.ESCAPE);
            });
            until(() -> !menu.isShowing());
        }
        change(() -> desktop.themeProperty().set(Theme.LIGHT));
    }

    private void organize(ProjectWindow first, ProjectWindow second) throws Exception {
        var location = first.context().project().directory();
        change(() -> list().getSelectionModel().select((Recent) row(second.id()).getItem()));
        menuPair(first.id());
        if (Boolean.getBoolean("panelweft.fileManager")) {
            var reveal = popup(first.id(), true);
            change(() -> {
                reveal.getItems().get(2).fire();
                reveal.hide();
            });
            Thread.sleep(900);
            check(fx(() -> !node(launcher, "#welcome-notice").isVisible()), "Reveal request failed");
            change(() -> { launcher.toFront(); launcher.requestFocus(); });
            System.out.println("W03 native file manager request dispatched for the selected project");
        }

        var copy = popup(first.id(), true);
        change(() -> {
            var clipboard = Clipboard.getSystemClipboard();
            var original = new ClipboardContent();
            for (var type : clipboard.getContentTypes()) original.put(type, clipboard.getContent(type));
            try {
                copy.getItems().get(3).fire();
                copy.hide();
                check(location.toString().equals(clipboard.getString()), "Wrong clipboard target");
                check(((Label) node(launcher, "#welcome-notice")).getText().contains("已复制"), "No copy feedback");
            } finally {
                if (location.toString().equals(clipboard.getString())) {
                    if (original.isEmpty()) clipboard.clear();
                    else check(clipboard.setContent(original), "Could not restore clipboard");
                }
            }
        });
        var remove = popup(first.id(), false);
        change(() -> {
            remove.getItems().getLast().fire();
            remove.hide();
        });
        ready(1);
        check(fx(() -> row(second.id()) != null && ((Label) node(launcher, "#welcome-notice")).getText().contains("本地文件仍然保留"))
                && Files.isRegularFile(location.resolve("panelweft.sqlite"))
                && Files.readString(location.resolve("exports/个人修改.txt")).equals("保留"), "Removal affected local files");
        ok(fx(() -> desktop.open(null, location)));
        var reopened = fx(() -> desktop.windows().getFirst());
        check(first.id().equals(reopened.id()) && close(desktop, reopened), "Reopen removed project");
        ready(2);
        System.out.println("W03 context/overflow target, groups, Escape, clipboard, removal and local reopen passed");
    }

    private Path relocate(ProjectWindow first, ProjectWindow second) throws Exception {
        var old = first.context().project().directory();
        var moved = Files.move(old, old.resolveSibling("暮色中的潮汐邮局 · 长篇漫画分卷制作与历史版本校对 · 迁移的副本"));
        click(launcher, "#recent-refresh");
        until(() -> row(first.id()) != null && ((Recent) row(first.id()).getItem()).relocate());
        change(() -> {
            var cell = row(first.id());
            check(((Label) cell.lookup(".recent-problem")).getText().equals("未找到项目文件夹")
                    && ((Button) cell.lookup(".recent-action")).getText().equals("重新定位…")
                    && cell.lookup(".recent-remove").isVisible(), "Missing inline repair");
        });
        windows.pair(launcher, "missing");
        // Enter the chosen directory at the native chooser's return boundary.
        var result = fx(() -> desktop.open(first.id(), second.context().project().directory())).toCompletableFuture().join();
        check(result.problem().code() == Code.INVALID_ARGUMENT && fx(() -> desktop.windows().isEmpty()),
                "Relocation accepted another project");
        until(() -> row(first.id()) != null && "所选文件夹属于另一个项目，请选择原项目文件夹。"
                .equals(((Label) row(first.id()).lookup(".recent-problem")).getText()));
        check(fx(() -> ((Recent) row(first.id()).getItem()).directory().equals(old)), "Lost the old directory");
        windows.pair(launcher, "wrong-folder");
        click(launcher, "#recent-refresh");
        until(() -> row(first.id()) != null && Recent.MISSING.equals(
                ((Label) row(first.id()).lookup(".recent-problem")).getText()));
        ok(fx(() -> desktop.open(first.id(), moved)));
        var current = fx(() -> desktop.windows().getFirst());
        check(current.id().equals(first.id()) && close(desktop, current), "Relocation failed");
        ready(2);
        until(() -> ((Recent) row(first.id()).getItem()).directory().equals(moved));
        check(fx(() -> list().getItems().stream().filter(r -> r.id().equals(first.id())).count() == 1
                && ((Recent) row(first.id()).getItem()).problem() == null
                && ((Label) row(first.id()).lookup(".recent-path")).getTooltip().getText().equals(moved.toString())),
                "Relocation duplicated or truncated the stored record");
        System.out.println("W04 original location retained on mismatch, correct identity relocated with no duplicates");
        return moved;
    }

    private void occupied(ProjectId id, Path location) throws Exception {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var flag = windows.root().resolve("acquired");
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-cp", System.getProperty("java.class.path"), LauncherFinishProbe.class.getName(), "--hold",
                location.toString(), flag.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (var pipe = child.getOutputStream()) {
            for (int i = 0; i < 200 && child.isAlive() && Files.notExists(flag); i++) Thread.sleep(50);
            check(child.isAlive() && Files.exists(flag), "Second process did not acquire lock");
            change(() -> ((Button) row(id).lookup(".recent-action")).fire());
            until(() -> !list().isDisabled() && row(id) != null
                    && "重试".equals(((Button) row(id).lookup(".recent-action")).getText())
                    && String.valueOf(((Label) row(id).lookup(".recent-problem")).getText()).contains("占用"));
            check(fx(() -> desktop.windows().isEmpty()), "Second writer created");
            windows.pair(launcher, "occupied");
        } finally {
            check(child.waitFor(15, java.util.concurrent.TimeUnit.SECONDS) && child.exitValue() == 0, "Child shutdown");
        }
    }

    private void duplicates(ProjectWindow first, ProjectWindow second, Path moved) throws Exception {
        occupied(first.id(), moved);
        activate(first.id());
        var current = fx(() -> desktop.windows().getFirst());
        var session = current.context().session();
        change(() -> current.stage().setIconified(true));
        until(current.stage()::isIconified);
        change(desktop::welcome);
        ready(2);
        until(() -> ((Button) row(first.id()).lookup(".recent-action")).getText().equals("切换至窗口"));
        windows.pair(launcher, "switch");
        activate(first.id());
        until(() -> current.stage().isShowing() && !current.stage().isIconified());
        var attempt = fx(() -> {
            var opening = desktop.open(null, moved.resolve("."));
            var duplicate = desktop.open(first.id(), moved);
            check(duplicate.toCompletableFuture().isDone() && duplicate.toCompletableFuture().join().status() == Status.FAILED,
                    "Concurrent launch was not blocked");
            return opening;
        });
        ok(attempt);
        check(fx(() -> desktop.windows().equals(List.of(current)) && current.runtime().session().orElseThrow().equals(session)),
                "Recreated a project window or session");
        if (!System.getProperty("os.name").startsWith("Windows")) {
            var alias = Files.createSymbolicLink(windows.root().resolve("alias"), moved);
            ok(fx(() -> desktop.open(null, alias)));
            check(fx(() -> desktop.windows().equals(List.of(current))), "Alias created a duplicate window");
        }
        ok(fx(() -> desktop.open(null, second.context().project().directory())));
        var other = fx(() -> desktop.windows().getLast());
        click(other.stage(), "#nav-graph");
        ok(fx(() -> desktop.open(first.id(), moved)));
        check(fx(() -> desktop.windows().size() == 2 && other.id().equals(second.id())
                && selected(current.stage(), "library") && selected(other.stage(), "graph")), "Window state leak");
        check(close(desktop, other) && close(desktop, current), "Close both windows");
        ready(2);
        System.out.println("W05 occupied in separate JVM, retry, minimized stage, concurrent open, alias and isolation passed");
    }

    private void replacedDuringRetry() throws Exception {
        var original = windows.root().resolve("未列入最近");
        var replacement = windows.root().resolve("同名替换项目");
        try (var owner = new ProjectRuntime(windows.root().resolve("isolated"), List.of())) {
            var project = ok(owner.create(SampleProject.request(original)));
            ok(owner.create(SampleProject.request(replacement)));
            var context = ok(owner.open(null, project.id(), original));
            var refused = fx(() -> desktop.open(null, original)).toCompletableFuture().join();
            check(refused.problem().code() == Code.RESOURCE_BUSY && fx(() -> node(launcher, "#welcome-retry").isVisible()),
                    "No direct retry after discovering a busy project");
            ok(owner.close(context.session()));
        }
        Files.move(original, windows.root().resolve("初次选择的项目"));
        Files.move(replacement, original);
        click(launcher, "#welcome-retry");
        until(() -> !list().isDisabled() && ((Label) node(launcher, "#welcome-notice")).getText().contains("另一个项目"));
        check(fx(() -> desktop.windows().isEmpty() && list().getItems().size() == 2
                && ((Button) node(launcher, "#welcome-retry")).getText().equals("重新选择…")),
                "Retry changed identity or offered to retry the wrong directory");
        System.out.println("W05 first-open retry rejected a same-name replacement at the selected path");
    }

    private void dimensions() throws Exception {
        for (int[] dim : new int[][]{{720, 480}, {865, 592}, {1024, 768}, {1280, 800}, {1440, 900}}) {
            size(launcher, dim[0], dim[1]);
            Runnable validate = () -> {
                for (var selector : List.of("#new-project", "#open-project", "#sample-project")) {
                    var button = (Button) node(launcher, selector);
                    check(button.isVisible() && button.getWidth() >= button.prefWidth(-1) - 1, "Clipped " + selector);
                }
                var caption = (Label) node(launcher, ".sample-hint");
                check(caption.getHeight() + 1 >= caption.prefHeight(caption.getWidth())
                        && ((javafx.scene.text.Text) caption.lookup(".text")).getText().contains("版本管理"),
                        "Clipped sample caption");
                for (var item : list().getItems()) {
                    var cell = row(item.id());
                    var action = (Button) cell.lookup(".recent-action");
                    var title = (Label) cell.lookup(".project-name");
                    var hint = (Label) cell.lookup(".recent-hint");
                    check(action.getWidth() >= action.prefWidth(-1) - 1 && title.getWidth() >= 35 && hint.getWidth() >= 40
                            && hint.localToScene(hint.getBoundsInLocal()).getMaxX() <= action.localToScene(
                            action.getBoundsInLocal()).getMinX(), "Clipped or overlapping recent row");
                }
            };
            if (fx(() -> launcher.getScene().getWidth() == dim[0] && launcher.getScene().getHeight() == dim[1])) {
                change(validate);
                windows.pair(launcher, "welcome-" + dim[0]);
            } else WorkbenchProbe.liveRoot(desktop, launcher, out, dim[0], dim[1], "-welcome", validate);
        }
        System.out.println("W08 launcher sizes, directory hints, titles, actions and dual themes passed");
    }

    public static void main(String[] args) throws Exception {
        if (args[0].equals("--hold")) {
            var flag = Path.of(args[2]);
            try (var runtime = new ProjectRuntime(flag.resolveSibling("other-process"), List.of())) {
                var context = ok(runtime.open(null, null, Path.of(args[1])));
                Files.createFile(flag);
                System.in.read();
                ok(runtime.close(context.session()));
            }
            return;
        }
        var out = Path.of(args[0]);
        var windows = new LifecycleProbe(out);
        System.setProperty("user.home", windows.root().resolve("示例体验").toString());
        Files.createDirectories(Path.of(System.getProperty("user.home")));
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            windows.start();
            var probe = new LauncherFinishProbe(windows, out);
            var first = probe.firstCopy();
            var second = probe.secondCopy(first);
            probe.organize(first, second);
            var moved = probe.relocate(first, second);
            probe.duplicates(first, second, moved);
            probe.dimensions();
            probe.replacedDuringRetry();
        } finally {
            try { windows.stop(); }
            finally { Platform.exit(); }
        }
    }
}

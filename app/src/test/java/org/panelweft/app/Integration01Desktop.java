package org.panelweft.app;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.page.PageTab;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Drives the production welcome and project windows. No replacement providers or direct business writes. */
public final class Integration01Desktop extends DesktopWalkthrough {
    private Ref shot, original, redraw, second, page;
    private Location candidate;
    private Tab generate;
    private static final String FIRST = "潮声 · 灯塔来信";
    private static final String SECOND = "潮声 · 海堤";
    private static final String NOTE = "清晨的海风掀起信封，远处灯塔仍亮着暖黄色的灯。";

    private Integration01Desktop(LifecycleProbe windows, Path out) {
        super(windows, out);
    }

    private void start() throws Exception {
        sample(false);
        change(() -> {
            for (var view : View.values()) check(host.registered(view) == (view != View.EXPORT), "Registration " + view);
            for (var id : List.of("generate", "page", "library", "graph", "impact", "plan", "jobs", "settings", "theme")) {
                var buttons = host.root().lookupAll("#nav-" + id);
                check(buttons.size() == 1 && !buttons.iterator().next().isDisabled(), id);
            }
        });
        large("01-overview", 1440, 900);
        asset("回声");
        until(() -> find("shot-generate") instanceof Button b && !b.isDisabled());
        capture("02-shot");
        press("shot-generate");
        until(() -> find("generation-addition") != null);
        generate = fx(this::selectedTab);
        shot = fx(() -> tab().location().exact());
        panel("generate");
        until(() -> button(node(stage, "#side-generate"), "进入生成") != null);
        change(() -> button(node(stage, "#side-generate"), "设置").fire());
        until(() -> owned(stage) != null && owned(stage).getScene().lookup("#service-close") != null);
        var settings = fx(() -> owned(stage));
        change(() -> ((ComboBox<?>) node(settings, "#service-mode")).getSelectionModel().select(1));
        until(() -> !node(settings, "#service-save").isDisabled());
        check(fx(() -> node(settings, "#service-probe").isDisabled()
                && node(settings, "#service-key") instanceof PasswordField password && password.getText().isEmpty()
                && node(settings, "#service-set").isDisabled()), "Unconfigured endpoint cannot probe or submit a key");
        check(ok(project.runtime().platform().settings()).equals(List.of(LocalGeneration.MOCK))
                && count("gen_call") == 0, "Opening REAL settings must not configure or invoke it");
        click(settings, "#service-close");
        until(() -> owned(stage) == null);
        change(() -> ((TextArea) find("generation-addition")).setText(NOTE));
        until(() -> sceneInput() != null);
        change(() -> sceneInput().fire());
        click(stage, "#nav-generate");
        until(() -> !host.panes().leftShown());
        panel("page");
        click(stage, "#nav-theme");
        click(stage, "#project-home");
        until(() -> tab() instanceof OverviewTab);
        select(generate);
        panel("generate");
        size(stage, 880, 640);
        check(fx(() -> ((TextArea) find("generation-addition")).getText().equals(NOTE)
                && sceneInput().isSelected() && host.themes().current() == Theme.DARK), "Lost input");
        capture("03-generation");
        click(stage, "#nav-theme");
        press("generation-preview");
        until(() -> find("generation-final") instanceof TextArea text && text.getText().contains(NOTE));
        capture("04-preview");
        press("generation-send");
        answer(ButtonType.NO);
        until(() -> !find("generation-send").isDisabled());
        check(fx(() -> ((ListView<?>) node(stage, "#side-generate #task-rows")).getItems().isEmpty()), "Cancelled task");
        size(stage, 1200, 740);
    }

    private CheckBox sceneInput() {
        return tab().content().lookupAll(".check-box").stream().filter(n -> n instanceof CheckBox c
                && c.getText().contains("灯塔湾")).map(CheckBox.class::cast).findFirst().orElse(null);
    }

    private void send(boolean preview) throws Exception {
        if (preview) {
            press("generation-preview");
            until(() -> find("generation-final") != null);
        }
        press("generation-send");
        answer(ButtonType.YES);
        until(() -> find("generation-review") instanceof Button b && b.getText().equals("核对并采用"));
    }

    private void reuse() throws Exception {
        var current = fx(this::tab);
        int count = fx(() -> host.tabs().getTabs().size());
        ok(fx(() -> host.open(current.location())));
        check(fx(() -> tab() == current && host.tabs().getTabs().size() == count), "Duplicate tab");
    }

    private void reject() throws Exception {
        var refused = new java.util.concurrent.CompletableFuture<Boolean>();
        // Request close on the next FX turn, after submission and before the UI receives its result.
        var status = fx(() -> (Label) find("generation-status"));
        javafx.beans.value.ChangeListener<String> running = (p, before, after) -> {
            if (after.startsWith("正在受理")) Platform.runLater(() ->
                    desktop.requestClose(project).whenComplete((closed, failure) -> {
                        if (failure != null) refused.completeExceptionally(failure);
                        else refused.complete(!closed);
                    }));
        };
        change(() -> status.textProperty().addListener(running));
        send(false);
        change(() -> status.textProperty().removeListener(running));
        check(refused.get(10, TimeUnit.SECONDS) && fx(() -> stage.isShowing() && host.acceptingWork()),
                "I09 close while generating");
        change(() -> button(node(stage, "#side-generate"), "全部任务").fire());
        until(() -> tab().location().view() == View.TASK && button(tab().content(), "详情") != null);
        capture("05-tasks");
        command("详情");
        until(() -> find("task-review") != null);
        picture();
        reuse();
        capture("06-task");
        press("task-review");
        until(() -> find("candidate-adopt") != null);
        reuse();
        command("不采用");
        answer(ButtonType.YES);
        until(() -> find("candidate-adopt") == null && button(tab().content(), "重新核对") != null);
        select(generate);
        until(() -> find("generation-review") instanceof Button b && b.getText().equals("查看拒绝记录"));
        check(fx(() -> button(tab().content(), "重新规划") == null && !find("generation-preview").isDisabled()),
                "A rejected ordinary candidate must leave the form available without a plan");
    }

    private Ref adopt(String name, boolean revision) throws Exception {
        var form = fx(this::selectedTab);
        send(true);
        press("generation-review");
        until(() -> find("candidate-adopt") != null);
        var at = fx(() -> tab().location());
        var task = ok(project.runtime().generation().orElseThrow().status(query(project), at.task()));
        check(task.shot().equals(shot) && task.mode() == Mode.MOCK && task.attempt() == 1, "Wrong task");
        change(() -> ((TextField) find("candidate-name")).setText(name));
        if (candidate == null) {
            candidate = at;
            picture();
            capture("07-candidate");
            // Keep a live, initially empty library search throughout the adoption.
            panel("library");
            input(stage, "asset-search", name);
            until(() -> !node(stage, "#asset-tree").isDisabled() && cell(name) == null);
        }
        press("candidate-adopt");
        answer(ButtonType.YES);
        until(() -> find("candidate-open") instanceof Button b && !b.isDisabled());
        if (!revision && name.equals(FIRST)) until(() -> cell(name) != null);
        press("candidate-open");
        until(() -> find("frame-redraw") != null);
        var result = fx(() -> tab().location().exact());
        var data = detail(result);
        var frame = fx(this::selectedTab);
        select(form);
        until(() -> find("generation-review") instanceof Button b && b.getText().equals("查看采用记录")
                && tab().content().lookupAll(".label").stream().anyMatch(n -> n instanceof Label l
                && l.getText().contains(name) && l.getText().contains("V" + data.info().versionNumber())));
        check(fx(() -> button(tab().content(), "核对并采用") == null), "Stale candidate action");
        command("查看正式画格");
        until(() -> selectedTab() == frame && result.equals(tab().location().exact()));
        check(data.generation().task().equals(task.task()) && data.generation().candidate().equals(at.candidate())
                && data.generation().shot().equals(shot) && data.generation().endpoint().mode() == Mode.MOCK
                && data.effective().stream().anyMatch(link -> link.input().equals(shot))
                && data.effective().stream().anyMatch(link -> link.use() == Use.SCENE), "Missing provenance");
        return result;
    }

    private void frames() throws Exception {
        reject();
        original = adopt(FIRST, false);
        picture();
        capture("08-frame");
        asset(FIRST);
        reuse();
        press("frame-redraw");
        until(() -> sceneInput() != null && sceneInput().isSelected() && !find("generation-preview").isDisabled());
        redraw = adopt(FIRST, true);
        check(redraw.asset().equals(original.asset()) && !redraw.equals(original)
                && detail(redraw).generation().originalFrame().equals(original)
                && detail(original).info().versionNumber() == 1 && detail(redraw).info().versionNumber() == 2,
                "Redraw must append");
        var latest = fx(this::selectedTab);
        command("版本历史");
        until(() -> find("history-versions") instanceof TableView<?> table && table.getItems().size() == 2);
        select(latest);
        command("依赖关系");
        until(() -> find("trace-paths") instanceof TableView<?> table && !table.getItems().isEmpty());
        command("查看依赖图");
        until(() -> tab() instanceof GraphTab graph && graph.ready());
        select(generate);
        second = adopt(SECOND, false);
        check(!second.asset().equals(original.asset()), "Second frame");
        System.out.println("I01-I04 / I07 generation, rejection, adoption, redraw, reuse and trace passed");
    }

    private void choose(String position, String name) throws Exception {
        var dialog = modal("page-pick-" + position, "frame-search");
        input(dialog, "frame-search", name);
        change(() -> button(dialog.getScene().getRoot(), "搜索").fire());
        until(() -> ((ListView<?>) node(dialog, "#frame-results")).getItems().size() == 1);
        change(() -> ((ListView<?>) node(dialog, "#frame-results")).getSelectionModel().selectFirst());
        until(() -> !((ComboBox<?>) node(dialog, "#frame-versions")).getItems().isEmpty());
        change(() -> {
            var versions = (ComboBox<?>) node(dialog, "#frame-versions");
            for (int i = 0; i < versions.getItems().size(); i++) {
                if (versions.getItems().get(i).toString().contains("当前")) versions.getSelectionModel().select(i);
            }
            button(dialog.getScene().getRoot(), "选用此版").fire();
        });
        until(() -> !dialog.isShowing());
    }

    private void newPage(String name) throws Exception {
        panel("page");
        click(stage, "#pages-new");
        until(() -> tab() instanceof PageTab && tab().location().asset() == null
                && find("page-name") != null && !find("page-name").isDisabled());
        change(() -> ((TextField) find("page-name")).setText(name));
    }

    private Ref savePage() throws Exception {
        press("page-save");
        until(() -> tab().location().asset() != null && !tab().dirty() && !find("page-export").isDisabled());
        var id = fx(() -> tab().location().asset());
        until(() -> stage.getScene().lookup("#pages-" + id.value()) != null);
        return ok(project.runtime().queries().summary(query(project), id)).current();
    }

    private void pages() throws Exception {
        newPage("潮声 · 归航");
        change(() -> ((ComboBox<?>) find("page-layout")).getSelectionModel().select(1));
        choose("top", "甲 · 远眺");
        choose("bottom", FIRST);
        var before = savePage();
        var slots = ((PageLayout) detail(before).content()).slots();
        check(slots.size() == 2 && slots.getLast().frame().equals(redraw), "Page inputs");
        picture();
        size(stage, 880, 640);
        for (var id : List.of("page-save", "page-order", "page-export", "page-swap")) {
            check(fx(() -> {
                var b = (Button) find(id);
                var bounds = b.localToScene(b.getLayoutBounds());
                return b.getWidth() + 1 >= b.prefWidth(-1) && bounds.getMaxX() <= 881 && bounds.getMaxY() <= 641;
            }), "Unreachable " + id);
        }
        capture("09-page-compact");
        large("09-page", 1920, 1080);
        var swap = modal("page-swap", "swap-top-asset");
        change(() -> {
            var box = (ComboBox<?>) node(swap, "#swap-top-asset");
            for (int i = 0; i < box.getItems().size(); i++) {
                if (box.getItems().get(i).toString().contains(SECOND)) box.getSelectionModel().select(i);
            }
        });
        until(() -> !((ComboBox<?>) node(swap, "#swap-top-version")).getItems().isEmpty());
        change(() -> ((ComboBox<?>) node(swap, "#swap-top-version")).getSelectionModel().selectFirst());
        click(swap, "#swap-preview");
        until(() -> !node(swap, "#swap-submit").isDisabled());
        click(swap, "#swap-submit");
        until(() -> !swap.isShowing() && ((Label) find("page-version")).getText().contains("V2"));
        page = ok(project.runtime().queries().summary(query(project), before.asset())).current();
        var changed = ((PageLayout) detail(page).content()).slots();
        check(changed.getFirst().frame().equals(second) && changed.getLast().equals(slots.getLast())
                && detail(page).effective().size() == 2 && detail(before).info().versionNumber() == 1, "Lost slot");
        var writer = fx(this::tab);
        ok(fx(() -> host.open(EvidenceViews.at(View.PAGE, project.context().session(), before))));
        until(() -> find("page-version") instanceof Label l && l.getText().contains("只读"));
        check(fx(() -> tab() != writer && find("page-save").isDisabled() && tab().enabled().isEmpty()), "History");
        asset("潮声 · 归航");
        until(() -> tab() == writer);
        newPage("潮声 · 尾页");
        choose("full", SECOND);
        var last = savePage();
        var dialog = modal("page-order", "order-list");
        until(() -> ((ListView<?>) node(dialog, "#order-list")).getItems().size() == 4);
        change(() -> ((ListView<?>) node(dialog, "#order-list")).getSelectionModel().selectLast());
        click(dialog, "#order-up");
        until(() -> !node(dialog, "#order-submit").isDisabled());
        click(dialog, "#order-submit");
        until(() -> !dialog.isShowing());
        check(order().subList(2, 4).equals(List.of(last.asset(), page.asset())), "Page order");
        export(true);
        export(false);
        var directory = project.context().project().directory().resolve("exports");
        try (var files = Files.list(directory)) {
            check(files.filter(path -> path.toString().endsWith(".png")).count() == 6, "Wrong PNG count");
        }
        var single = ImageIO.read(directory.resolve("PanelWeft-成品-0003.png").toFile());
        var stack = ImageIO.read(directory.resolve("PanelWeft-成品-0004.png").toFile());
        for (int i = 1; i <= 4; i++) {
            var proof = ImageIO.read(directory.resolve("PanelWeft-样稿-000" + i + ".png").toFile());
            check(proof.getWidth() == 1200 && proof.getHeight() == 1700, "Unreadable sample");
        }
        check(single.getWidth() == 1200 && single.getHeight() == 1700 && stack.getWidth() == 1200
                && stack.getHeight() == 1700 && single.getRGB(120, 810) != single.getRGB(5, 5)
                && stack.getRGB(120, 810) == stack.getRGB(5, 5)
                && stack.getRGB(450, 420) != stack.getRGB(5, 5)
                && stack.getRGB(450, 1170) != stack.getRGB(5, 5), "Wrong order or blank PNG");
        System.out.println("I05-I06 page history, replacement, order, sample gate and six PNGs passed");
    }

    private void export(boolean draft) throws Exception {
        var dialog = modal("page-export", "export-all");
        if (!draft) {
            click(dialog, "#export-all");
            input(dialog, "export-first", "3");
            input(dialog, "export-last", "4");
        }
        click(dialog, "#export-next");
        until(() -> ((Label) node(dialog, "#export-status")).getText().contains(draft ? "只能导出样稿" : "可导出成品"));
        check(fx(() -> node(dialog, "#export-next").isDisabled() == draft), "Preflight gate");
        captureDialog(dialog, draft ? "10-sample" : "11-preflight");
        if (draft) click(dialog, "#export-sample");
        click(dialog, "#export-next");
        until(() -> ((Label) node(dialog, "#export-status")).getText().equals(draft ? "已发布 4 / 4 页" : "已发布 2 / 2 页"));
        if (!draft) captureDialog(dialog, "12-export");
        click(dialog, "#export-close");
        until(() -> !dialog.isShowing());
    }

    private void isolated(Desktop.ProjectWindow other) throws Exception {
        var target = other.context().session();
        check(other.runtime().generation().orElseThrow().status(query(other), candidate.task()).toCompletableFuture()
                .get(10, TimeUnit.SECONDS).status() != Status.OK, "Task leaked");
        check(other.runtime().queries().summary(query(other), redraw.asset()).toCompletableFuture()
                .get(10, TimeUnit.SECONDS).status() != Status.OK, "Frame leaked");
        check(fx(() -> other.host().open(candidate)).toCompletableFuture().get().status() != Status.OK,
                "Accepted a foreign session");
        check(ok(other.runtime().pending(Optional.of(target))).isEmpty(), "Pending candidate leaked");
    }

    private void reopen(Desktop.ProjectWindow other) throws Exception {
        isolated(other);
        var path = other.context().project().directory();
        check(close(desktop, other), "Other window close");
        ok(fx(() -> desktop.open(other.id(), path)));
        var again = fx(() -> desktop.windows().getLast());
        isolated(again);
        check(close(desktop, again), "Other project reopen");
        String title = "保留的页稿";
        newPage(title);
        choose("full", FIRST);
        var mark = fx(() -> tab().location().draft());
        until(() -> tab() instanceof PageTab layout && layout.staged());
        var old = project;
        var cancel = fx(() -> desktop.requestClose(old));
        until(() -> owned(stage) != null);
        change(() -> button(owned(stage).getScene().getRoot(), "取消").fire());
        check(!cancel.toCompletableFuture().get(15, TimeUnit.SECONDS), "Cancelled close");
        until(() -> !host.root().isDisabled() && host.acceptingWork());
        var closing = fx(() -> desktop.requestClose(old));
        until(() -> owned(stage) != null);
        change(() -> button(owned(stage).getScene().getRoot(), "暂存草稿").fire());
        check(closing.toCompletableFuture().get(15, TimeUnit.SECONDS), "Draft close");
        check(fx(() -> windows.launcher().isShowing() && old.host().tabs().getTabs().isEmpty()), "Window disposal");
        ok(fx(() -> desktop.open(old.id(), old.context().project().directory())));
        use(fx(() -> desktop.windows().getFirst()));
        var scope = project.context().session();
        check(!scope.equals(old.context().session()) && !old.host().equals(host), "Reused session");
        var pending = ok(project.runtime().pending(Optional.of(scope)));
        check(pending.isEmpty(), "Unexpected pending " + pending.stream().map(p -> p.key().action()).toList());
        check(order().getLast().equals(page.asset()) && detail(page).info().versionNumber() == 2
                && detail(redraw).generation().originalFrame().equals(original), "Lost version");
        click(stage, "#project-home");
        until(() -> tab() instanceof OverviewTab && tab().content().lookupAll(".overview-item").stream()
                .anyMatch(n -> n instanceof Button b && b.getAccessibleText().contains("次编辑")));
        change(() -> tab().content().lookupAll(".overview-item").stream().filter(n -> n instanceof Button b
                && b.getAccessibleText().contains("页面") && b.getAccessibleText().contains("次编辑"))
                .map(Button.class::cast).findFirst().orElseThrow().fire());
        until(() -> tab() instanceof PageTab layout && mark.equals(layout.location().draft())
                && layout.dirty() && title.equals(((TextField) find("page-name")).getText()));
        panel("generate");
        until(() -> ((ListView<?>) node(stage, "#side-generate #task-rows")).getItems().size() == 4);
        var saved = new Location(View.CANDIDATE, scope, null, null, null, null, null, null,
                candidate.task(), candidate.candidate(), null, null);
        ok(fx(() -> host.open(saved)));
        until(() -> find("candidate-open") != null);
        press("candidate-open");
        until(() -> tab().location().view() == View.FRAME && original.equals(tab().location().exact()));
        var quit = fx(() -> desktop.requestClose(project));
        until(() -> owned(stage) != null);
        change(() -> button(owned(stage).getScene().getRoot(), "暂存草稿").fire());
        check(quit.toCompletableFuture().get(15, TimeUnit.SECONDS), "Final close");
        System.out.println("I08-I10 isolation, cancel, reopen, candidate history, restored draft and disposal passed");
    }

    private void run() throws Exception {
        start();
        ok(fx(() -> desktop.sample(windows.root())));
        var other = fx(() -> desktop.windows().getLast());
        check(other != project && fx(() -> desktop.windows().size() == 2), "Second project");
        change(stage::toFront);
        frames();
        pages();
        reopen(other);
    }

    public static void main(String[] args) throws Exception {
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        var out = Path.of(args[0]);
        var windows = new LifecycleProbe(out);
        windows.start();
        var test = new Integration01Desktop(windows, out);
        try {
            test.run();
        } catch (Throwable failure) {
            failure.printStackTrace();
            if (test.stage != null && fx(test.stage::isShowing)) {
                test.capture("failure");
                var dialog = fx(() -> owned(test.stage));
                if (dialog != null) test.captureDialog(dialog, "failure-dialog");
            }
            throw failure;
        } finally {
            try { windows.stop(); }
            finally { Platform.exit(); }
        }
    }
}

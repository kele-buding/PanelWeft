package org.panelweft.app;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletionStage;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.PickResult;
import org.panelweft.api.*;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Actual workbench interactions on a fresh local project. No scene data is injected. */
public final class VersionProbe {
    private final EvidenceProbe window;
    private final ProjectRuntime runtime;
    private final DemoProject story;
    private final Session session;
    private final Path out;

    private VersionProbe(ProjectRuntime runtime, DemoProject story, Path out) throws Exception {
        this.runtime = runtime;
        this.story = story;
        this.session = story.session();
        this.out = Files.createDirectories(out);
        this.window = fx(() -> new EvidenceProbe(runtime));
    }

    private static void check(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
    }

    private Ref commit(CompletionStage<Result<Receipt>> stage) {
        var receipt = ok(stage);
        ok(runtime.acknowledge(runtime.session(), receipt.key(), Status.OK));
        return receipt.versions().getFirst().saved();
    }

    private Query query() { return new Query(session, UUID.randomUUID()); }
    private Write edit() {
        return new Write(session, new OperationId(UUID.randomUUID()), null, new DraftMark(new DraftId(UUID.randomUUID()), 1), null);
    }

    private Ref role(Ref base, String body, String note) {
        return commit(runtime.commands().save(edit(), new AssetEdit(Kind.CHARACTER, base, 0L, "林遥",
                new TextContent(body, "", ""), List.of(), null, "潮汐邮局 · 人物小传", note)));
    }

    private void size(int width, int height) throws Exception {
        var stage = window.stage;
        change(() -> {
            stage.setWidth(width + stage.getWidth() - stage.getScene().getWidth());
            stage.setHeight(height + stage.getHeight() - stage.getScene().getHeight());
        });
        Thread.sleep(180);
        change(() -> {
            var scene = stage.getScene();
            System.out.printf(Locale.ROOT, "scene=%.0fx%.0f outputScale=%.2f%n",
                    scene.getWidth(), scene.getHeight(), stage.getOutputScaleX());
            check(scene.getWidth() == width && scene.getHeight() == height, "Unexpected scene size");
        });
    }

    private void pair(String name) throws Exception {
        for (var theme : Theme.values()) {
            change(() -> window.host.themes().set(theme));
            Thread.sleep(150);
            window.capture(out.resolve(theme.name().toLowerCase(Locale.ROOT) + "-" + name + ".png"));
        }
    }

    private ButtonBase button(String name) {
        return java.util.stream.Stream.of(".button", ".toggle-button").flatMap(selector -> window.active().root.lookupAll(selector).stream())
                .filter(ButtonBase.class::isInstance).map(ButtonBase.class::cast)
                .filter(b -> b.getText().equals(name) || name.equals(b.getAccessibleText())).findFirst().orElseThrow();
    }

    private void press(String name) throws Exception {
        until(() -> !button(name).isDisabled());
        change(() -> button(name).fire());
    }

    private void confirm(String name) throws Exception {
        press(name);
        until(() -> javafx.stage.Window.getWindows().stream().anyMatch(w -> w.getScene().getRoot() instanceof DialogPane));
        change(() -> {
            var pane = javafx.stage.Window.getWindows().stream().map(w -> w.getScene().getRoot())
                    .filter(DialogPane.class::isInstance).map(DialogPane.class::cast).findFirst().orElseThrow();
            ((Button) pane.lookupButton(ButtonType.YES)).fire();
        });
    }

    private TableView<?> table() {
        return (TableView<?>) window.active().root.lookup("#history-versions");
    }

    private void ratio(String expected) throws Exception {
        until(() -> !window.active().dirty() && ((Label) window.active().root.lookup("#history-count"))
                .getText().equals("当前 " + expected) && table().getSelectionModel().getSelectedItem() != null
                && !window.active().status.getText().startsWith("正在"));
    }

    private void history() throws Exception {
        var initial = ok(runtime.queries().summary(query(), story.role().asset()));
        var v3 = role(initial.current(), "林遥在灯塔湾长大。\n海岛邮差，守着退潮才开放的邮局。\n入冬后穿深蓝制服。\n左臂缝圆形袖章。\n投递时先轻敲两下门。\n", "补充职业和动作");
        var v4 = role(v3, "林遥在灯塔湾长大。\n海岛邮差，守着退潮才开放的邮局。\n左臂缝菱形袖章。\n投递时先轻敲两下门。\n", "更换袖章，移除冬季设定");
        var v5 = role(v4, "林遥在灯塔湾长大。\n海岛邮差，守着退潮才开放的邮局。\n左臂缝菱形袖章。\n投递时先轻敲两下门。\n随身带着一只铜铃。", "新增随身物件");
        size(1280, 800);
        window.open(EvidenceViews.at(View.HISTORY, session, v4));
        ratio("5/5");
        confirm("切为当前");
        ratio("4/5");
        change(() -> table().getSelectionModel().select(2));
        until(() -> !button("恢复另存").isDisabled());
        pair("history");
        confirm("恢复另存");
        ratio("6/6");
        var now = ok(runtime.queries().summary(query(), story.role().asset())).current();
        check(ok(runtime.queries().detail(query(), now)).info().restoredFrom().equals(v3), "Missing provenance");
        press("停用…");
        until(() -> window.active().status.getText().startsWith("仅调整"));
        press("确认停用");
        until(() -> !window.active().dirty() && window.active().root.lookupAll(".button").stream()
                .anyMatch(n -> n instanceof Button b && b.getText().equals("启用…") && !b.isDisabled()));
        press("启用…");
        until(() -> window.active().status.getText().startsWith("仅调整"));
        press("确认重新启用");
        until(() -> !window.active().dirty() && window.active().root.lookupAll(".button").stream()
                .anyMatch(n -> n instanceof Button b && b.getText().equals("停用…") && !b.isDisabled()));
        ratio("6/6");
        press("操作记录");
        until(() -> ((TableView<?>) window.active().root.lookup("#history-log")).getItems().size() == 9);
        press("正式版本");
        ratio("6/6");
        press("对照");
        until(() -> window.active() instanceof CompareTab && !window.active().status.getText().startsWith("正在"));
        check(fx(() -> window.active().exact.equals(v5) && window.active().location().compareWith().equals(now)),
                "Default comparison direction");
        window.open(CompareTab.at(session, v3, v5));
        press("下一处差异");
        press("上一处差异");
        pair("text");
        press("交换左右");
        until(() -> window.active().exact.equals(v5) && window.active().location().compareWith().equals(v3));
        check(ok(runtime.queries().summary(query(), v5.asset())).current().equals(now), "Comparison changed the current version");
        size(880, 640);
        window.open(EvidenceViews.at(View.HISTORY, session, story.role()));
        ratio("6/6");
        pair("narrow");
    }

    private void pictures(Path base) throws Exception {
        var old = ok(runtime.queries().detail(query(), story.frame()));
        var page = ok(runtime.queries().detail(query(), story.page()));
        var layout = (PageLayout) page.content();
        Path file = base.resolve("菱形袖章.png");
        check(javax.imageio.ImageIO.write(DemoProject.draw(4), "png", file.toFile()), "PNG unavailable");
        var ready = ok(runtime.resources().prepare(session, file));
        var next = commit(runtime.commands().save(edit(), new AssetEdit(Kind.FRAME, story.frame(), old.linkRevision(),
                old.name(), new ImageContent(ready.image().id()), old.effective(), ready.preparation(), "潮汐邮局 · 手修稿", "圆形袖章改为菱形")));
        var newPage = commit(runtime.commands().replaceSlots(edit(), new Swap(story.page(), page.linkRevision(),
                List.of(new SlotChange(Position.TOP, story.frame(), next)), List.of(), "潮汐邮局", "仅更换上格")));
        size(1366, 768);
        window.open(CompareTab.at(session, story.frame(), next));
        until(() -> images().size() == 2);
        var pair = fx(this::images);
        var widths = fx(() -> pair.stream().map(v -> v.getBoundsInParent().getWidth()).toList());
        press("放大");
        until(() -> pair.getFirst().getBoundsInParent().getWidth() > widths.getFirst()
                && pair.getLast().getBoundsInParent().getWidth() > widths.getLast());
        var y = fx(() -> pair.stream().map(ImageView::getLayoutY).toList());
        change(() -> {
            var viewport = pair.getFirst().getParent();
            for (var type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_DRAGGED, MouseEvent.MOUSE_RELEASED)) {
                var point = viewport.localToScene(70, type == MouseEvent.MOUSE_PRESSED ? 80 : 95);
                var screen = viewport.localToScreen(viewport.sceneToLocal(point));
                viewport.fireEvent(new MouseEvent(type, point.getX(), point.getY(), screen.getX(), screen.getY(),
                        MouseButton.PRIMARY, 1, false, false, false, false, type != MouseEvent.MOUSE_RELEASED,
                        false, false, false, false, true, new PickResult(viewport, point.getX(), point.getY())));
            }
        });
        until(() -> pair.getFirst().getLayoutY() > y.getFirst() && pair.getLast().getLayoutY() > y.getLast());
        press("适应窗口");
        until(() -> pair.getFirst().getBoundsInParent().getWidth() == widths.getFirst()
                && pair.getLast().getBoundsInParent().getWidth() == widths.getLast());
        pair("images");
        var saved = fx(this::images);
        window.open(CompareTab.at(session, story.page(), newPage));
        check(fx(() -> saved.stream().allMatch(view -> view.getImage() == null)), "Hidden image retained");
        until(() -> images().size() == 2);
        var list = fx(() -> (ListView<?>) window.active().root.lookup("#comparison-rows"));
        check(fx(() -> list.getItems().stream().anyMatch(r -> r instanceof VersionDiff.Row row
                && row.field().equals("上格") && row.state().equals("换版"))), "Missing top-slot change");
        check(fx(() -> list.getItems().stream().anyMatch(r -> r instanceof VersionDiff.Row row
                && row.field().equals("下格") && !row.changed())), "Bottom changed unexpectedly");
        pair("page");
        check(ok(runtime.queries().detail(query(), story.page())).content().equals(layout), "Historical page changed");
        check(ok(runtime.queries().detail(query(), story.frame())).content().equals(old.content()), "Historical image changed");

        // Fault injection only in this probe's private temporary project.
        var historical = ((ImageContent) old.content()).resource();
        var path = base.resolve("潮汐邮局/resources").resolve(historical.value().toString());
        var held = base.resolve("暂存原件");
        Files.move(path, held);
        try {
            check(ok(runtime.resources().inspect(query(), historical)).access() == Access.MISSING, "Missing image");
            change(() -> window.host.thumbnails().invalidateCache());
            window.open(CompareTab.at(session, story.frame(), next));
            until(() -> images().size() == 1 && window.active().root.lookupAll(".label").stream()
                    .anyMatch(n -> n instanceof Label l && l.getText().contains("请核实原件")));
            pair("missing");
        } finally { Files.move(held, path); }
        check(ok(runtime.resources().inspect(query(), historical)).access() == Access.AVAILABLE, "Repaired image");
        press("重新读取两版");
        until(() -> images().size() == 2);
    }

    private List<ImageView> images() {
        return window.active().root.lookupAll(".image-view").stream().filter(ImageView.class::isInstance)
                .map(ImageView.class::cast).filter(view -> view.getImage() != null).toList();
    }

    private void pages() throws Exception {
        Ref first = text(runtime, session, Kind.SCENE, null, "信号台", "1");
        Ref current = first;
        for (int i = 2; i <= 45; i++) current = text(runtime, session, Kind.SCENE, current, "信号台", "" + i);
        window.open(EvidenceViews.at(View.HISTORY, session, first));
        ratio("45/45");
        check(fx(() -> table().getItems().size() == 45
                && ((VersionInfo) table().getSelectionModel().getSelectedItem()).ref().equals(first)), "V1 not located");
        check(ok(runtime.pending(runtime.session())).isEmpty(), "Undelivered operation");
        ok(runtime.close(session));
        until(() -> window.tabs().getTabs().isEmpty());
    }

    public static void main(String[] args) throws Exception {
        var base = Files.createTempDirectory("panelweft-versions-");
        Platform.startup(() -> Platform.setImplicitExit(false));
        try (var runtime = new ProjectRuntime(base.resolve("catalog"), List.of())) {
            var probe = new VersionProbe(runtime, DemoProject.seed(runtime, base.resolve("潮汐邮局")), Path.of(args[0]));
            try {
                probe.history();
                probe.pictures(base);
                probe.pages();
                System.out.println("History 5/5, 4/5, 6/6, active toggles, journal, V1 of 45, image, text and page passed");
            } finally { probe.window.close(); }
        } finally { Platform.exit(); }
    }
}

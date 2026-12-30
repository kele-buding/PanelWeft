package org.panelweft.app;

import java.nio.file.*;
import java.util.*;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.PickResult;
import javafx.scene.Node;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.*;

/** Desktop-only visual regression. No fixture controls or hardcoded rows are added to the workbench. */
public final class RedesignProbe {
    private final EvidenceProbe window;
    private final DemoProject story;
    private final Path out;
    private final WorkspacePanes panes;

    private RedesignProbe(ProjectRuntime runtime, DemoProject story, Path out) throws Exception {
        this.story = story;
        this.window = fx(() -> new EvidenceProbe(runtime));
        this.panes = window.host.panes();
        this.out = Files.createDirectories(out);
    }

    static void change(Runnable work) throws Exception {
        fx(() -> { work.run(); return null; });
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private void size(int w, int h) throws Exception {
        Stage stage = window.stage;
        change(() -> {
            stage.setWidth(w + stage.getWidth() - stage.getScene().getWidth());
            stage.setHeight(h + stage.getHeight() - stage.getScene().getHeight());
        });
        Thread.sleep(220);
        change(() -> {
            var scene = stage.getScene();
            System.out.printf("scene=%.0fx%.0f outputScale=%.2f%n", scene.getWidth(), scene.getHeight(), stage.getOutputScaleX());
            check(scene.getWidth() == w && scene.getHeight() == h, "Expected " + w + "x" + h);
        });
    }

    private void pair(String view) throws Exception {
        for (Theme theme : Theme.values()) {
            change(() -> window.host.themes().set(theme));
            Thread.sleep(235);
            window.capture(out.resolve(theme.name().toLowerCase(Locale.ROOT) + "-" + view + ".png"));
        }
    }

    private GraphTab graph(Ref center, Issue issue) throws Exception {
        var tab = fx(() -> {
            window.host.graph(center, issue);
            return (GraphTab) window.active();
        });
        until(() -> tab.ready() && tab.canvas.previewsReady());
        return tab;
    }

    private void select(GraphTab tab, Ref ref) throws Exception {
        change(() -> tab.select(ref, false));
        until(() -> ref.equals(tab.selected) && tab.canvas.previewsReady());
    }

    private void loaded(Node parent, int n) throws Exception {
        until(() -> parent.lookupAll(".thumbnail-view").stream().filter(Node::isVisible)
                .flatMap(box -> box.lookupAll(".image-view").stream()).filter(ImageView.class::isInstance)
                .map(ImageView.class::cast).filter(i -> i.getImage() != null).count() >= n);
    }

    private static void mouse(Node divider, javafx.event.EventType<MouseEvent> type, double x, double y) {
        var point = divider.localToScreen(x, y);
        divider.fireEvent(new MouseEvent(type, x, y, point.getX(), point.getY(), MouseButton.PRIMARY,
                1, false, false, false, false, type != MouseEvent.MOUSE_RELEASED,
                false, false, false, false, true, new PickResult(divider, x, y)));
    }

    static void drag(SplitPane split, boolean vertical) throws Exception {
        change(() -> {
            var divider = split.lookupAll(".split-pane-divider").stream().filter(d -> d.getParent() == split)
                    .max(Comparator.comparingDouble(Node::getLayoutX)).orElseThrow();
            mouse(divider, MouseEvent.MOUSE_PRESSED, 1, 1);
            mouse(divider, MouseEvent.MOUSE_DRAGGED, vertical ? 1 : -36, vertical ? -30 : 1);
        });
        Thread.sleep(100);
        change(() -> {
            var divider = split.lookupAll(".split-pane-divider").stream().filter(d -> d.getParent() == split)
                    .max(Comparator.comparingDouble(Node::getLayoutX)).orElseThrow();
            mouse(divider, MouseEvent.MOUSE_RELEASED, 1, 1);
        });
    }

    private void gallery() throws Exception {
        var session = story.session();
        var all = ok(window.runtime.dependencies().impacts(new Window(new Query(session, UUID.randomUUID()), 0, 100, null), null));
        var causes = all.items().stream().flatMap(i -> i.causes().stream()).toList();
        var issue = causes.stream().filter(i -> i.id().equals(story.issue())).findFirst().orElseThrow();
        var disabled = causes.stream().filter(i -> i.kind() == IssueKind.DISABLED).findFirst().orElseThrow();
        size(1280, 800);
        ok(fx(() -> window.host.open(StartViews.overview(session))));
        until(() -> window.host.root().lookup(".overview-picture") != null);
        check(fx(() -> window.host.root().lookup(".recent-projects") == null
                && window.tabs().getTabs().size() == 1), "Project launcher leaked into the workspace");
        pair("home");
        change(() -> {
            var font = ((Label) window.host.root().lookup(".brand")).getFont();
            check(font.getFamily().contains("Source Han Sans") && !font.getStyle().equals("Regular"),
                    "Brand font fallback " + font);
            check(Typography.font(13, false).getFamily().equals(font.getFamily())
                    && !Typography.font(13, false).getName().equals(Typography.font(13, true).getName()),
                    "Canvas and controls use inconsistent font families or weights");
            System.out.println("Brand " + font + " / Canvas " + Typography.font(13.5, true) + " / " + Typography.font(12, false));
        });
        window.open(EvidenceViews.at(View.TRACE, session, story.page()));
        change(() -> {
            var rows = (TableView<?>) window.active().root.lookup(".table-view");
            for (int i = 0; i < rows.getItems().size(); i++) {
                if (((Trace) rows.getItems().get(i)).path().size() > 1) { rows.getSelectionModel().select(i); break; }
            }
        });
        pair("trace");
        window.open(EvidenceViews.at(View.IMPACT, session, null));
        change(() -> {
            var rows = (TableView<?>) window.active().root.lookup(".table-view");
            for (int i = 0; i < rows.getItems().size(); i++) {
                if (((Issue) rows.getItems().get(i)).id().equals(issue.id())) rows.getSelectionModel().select(i);
            }
        });
        until(() -> ((ListView<?>) window.active().root.lookup("#issue-paths")).getItems().size() == 2);
        pair("impact");
        change(() -> {
            var text = (TextField) window.active().root.lookup(".text-field");
            text.setText("保留当前输入");
            window.host.themes().set(Theme.LIGHT);
            check(text.getText().equals("保留当前输入"), "Theme lost review input");
            text.clear();
        });
        graph(story.frame(), null);
        change(() -> {
            panes.right(true);
            panes.strip(false);
            panes.tools.lookupAll(".button").stream().filter(Button.class::isInstance)
                    .map(Button.class::cast).filter(b -> "定位当前资产".equals(b.getAccessibleText()))
                    .findFirst().orElseThrow().fire();
        });
        loaded(panes.properties, 1);
        pair("workspace");
        change(() -> {
            var tree = (TreeView<?>) panes.tools.lookup(".tree-view");
            check(tree.getSelectionModel().getSelectedItem() != null, "No matching resource");
            var search = (TextField) panes.tools.lookup(".text-field");
            search.setText("岸与桥");
            search.fireEvent(new javafx.event.ActionEvent());
        });
        until(() -> panes.tools.lookupAll(".tree-asset").stream().anyMatch(n -> n instanceof Label label
                && label.getText().contains("岸与桥")));
        if (Boolean.getBoolean("panelweft.compactScreen")) size(1360, 780);
        else size(1440, 900);
        var page = graph(story.page(), null);
        loaded(panes.properties, 1);
        pair("overview");
        select(page, story.frame());
        loaded(panes.properties, 1);
        pair("image");
        check(graph(story.page(), issue) == page, "reuse the existing graph");
        check(fx(() -> page.marked.size()) == 4, "both paths must be highlighted");
        loaded(panes.properties, 1);
        pair("highlight");
        change(() -> { panes.left(false); panes.strip(true); });
        loaded(panes.preview, 3);
        pair("strip");
        change(() -> {
            var list = (ListView<?>) panes.preview.lookup(".list-view");
            check(list.getSelectionModel().getSelectedItem().equals(story.page()), "Canvas to strip selection");
            var cell = list.lookupAll(".list-cell").stream().map(n -> (ListCell<?>) n)
                    .filter(c -> story.frame().equals(c.getItem())).findFirst().orElseThrow();
            mouse(cell, MouseEvent.MOUSE_CLICKED, 4, 4);
            check(story.frame().equals(page.selected), "Strip to canvas selection");
            page.canvas.fit();
        });
        select(page, story.role());
        pair("switch");
        change(() -> panes.properties.lookupAll(".button").stream()
                .filter(b -> "查看历史".equals(b.getAccessibleText())).map(Button.class::cast)
                .findFirst().orElseThrow().fire());
        until(() -> window.host.root().lookup("#history-versions") instanceof TableView<?> v
                && v.getItems().size() == 2 && v.getItems().getFirst() instanceof VersionInfo
                && ((VersionInfo) v.getSelectionModel().getSelectedItem()).ref().equals(story.role()));
        pair("history");
        check(fx(() -> page.selected.equals(story.role()) && page.marked.size() == 4), "theme lost graph state");
        change(() -> panes.left(true));
        if (Boolean.getBoolean("panelweft.compactScreen")) size(1440, 800);
        else size(1920, 1080);
        var inactive = graph(disabled.output(), disabled);
        select(inactive, disabled.actual());
        pair("disabled");
        graph(story.page(), issue);
        loaded(panes.preview, 3);
        drag(panes.horizontal, false);
        drag(panes.vertical, true);
        change(() -> {
            var prefs = panes.preferences(Theme.DARK);
            System.out.println("After divider drags " + prefs);
            check(prefs.right() > 280 && prefs.bottom() > 155, "splitter resize");
        });
        pair("wide");
        size(880, 640);
        change(() -> panes.strip(false));
        pair("compact");
        size(1280, 800);
        change(() -> { window.host.resetLayout(); panes.right(false); });
        for (var ref : fx(() -> List.copyOf(page.scene.nodes().keySet()))) {
            window.open(EvidenceViews.at(View.TRACE, session, ref));
        }
        check(fx(() -> window.tabs().getTabs().size() > 8), "missing tabs");
        String title = "林遥与阿岑在潮水退去以后收到的第二封信 · 章节插图与角色设定修订说明";
        var longName = text(window.runtime, session, Kind.CHARACTER, null, title, "检查长名称的省略和提示");
        var single = graph(longName, null);
        change(() -> {
            check(single.strip() == null && panes.preview.lookup(".filmstrip") == null, "Empty picture strip");
            var tab = window.tabs().getSelectionModel().getSelectedItem();
            check(tab.getTooltip().getText().contains(title), "Lost full title");
        });
        pair("tabs");
        graph(story.page(), issue);
        change(() -> {
            var bar = (MenuBar) window.host.root().lookup(".menu-bar");
            bar.getMenus().get(2).show();
        });
        Thread.sleep(100);
        change(() -> {
            var menu = (MenuBar) window.host.root().lookup(".menu-bar");
            check(menu.getMenus().get(2).isShowing(), "View menu failed to open");
            window.host.themes().set(Theme.LIGHT);
            var popup = javafx.stage.Window.getWindows().stream().filter(javafx.stage.PopupWindow.class::isInstance)
                    .filter(w -> w.getScene().getRoot().lookup(".menu-item") != null).findFirst().orElseThrow();
            popup.getScene().getRoot().applyCss();
            var item = (Label) popup.getScene().getRoot().lookup(".menu-item .label");
            check(item.getFont().getFamily().equals(Typography.FAMILY), "Menu font mismatch");
            check(item.getTextFill().equals(Theme.LIGHT.ink), "Menu palette mismatch");
            menu.getMenus().get(2).hide();
        });
        var dialog = fx(() -> {
            var alert = Ui.confirmation(window.stage, "路径、直接、角色、修改、依赖、骨骼",
                    "资源、返回、边界、漫画、版本、显示。PanelWeft V2 / 2026");
            alert.show();
            return alert;
        });
        for (Theme theme : Theme.values()) {
            change(() -> window.host.themes().set(theme));
            Thread.sleep(100);
            change(() -> {
                var pane = dialog.getDialogPane();
                pane.applyCss();
                var label = (Label) pane.getContent();
                check(label.getTextFill().equals(theme.ink), "Dialog missing palette");
                check(label.getFont().getFamily().equals(Typography.FAMILY), "Dialog font mismatch");
                System.out.println(theme + " dialog " + label.getFont());
            });
            window.capture(fx(() -> dialog.getDialogPane().getScene()), out.resolve(theme.name().toLowerCase(Locale.ROOT) + "-type.png"));
        }
        change(() -> { dialog.close(); window.host.resetLayout(); });
        check(ok(window.runtime.pending(window.runtime.session())).isEmpty(), "read-only workbench created pending operations");
    }

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("pw-gallery-");
        Path home = base.resolve("catalog");
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            try (var runtime = new ProjectRuntime(home, List.of())) {
                var previous = new CreateProject(new ProjectId(UUID.randomUUID()), new OperationId(UUID.randomUUID()),
                        base.resolve("海堤分镜"), "海堤分镜", null);
                ok(runtime.create(previous));
                ok(runtime.acknowledge(Optional.empty(), new OpKey(previous.id(), Action.CREATE_PROJECT,
                        previous.operation()), Status.OK));
                var probe = new RedesignProbe(runtime, DemoProject.seed(runtime, base.resolve("潮汐邮局")), Path.of(args[0]));
                try { probe.gallery(); } finally { probe.window.close(); }
            }
            try (var runtime = new ProjectRuntime(home, List.of())) {
                var restart = fx(() -> new EvidenceProbe(runtime));
                try {
                    check(fx(() -> restart.host.themes().current()) == Theme.DARK, "lost theme on restart");
                } finally { restart.close(); }
            }
            System.out.println("Gallery, exact references, theme, resize, overflow and restart passed");
        } finally { Platform.exit(); }
    }
}

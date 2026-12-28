package org.panelweft.app;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import javafx.beans.value.ChangeListener;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.Code;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Unit;
import org.panelweft.ui.*;

/** The app owns these global routes until the editor and platform providers register. */
final class StartViews implements TabProvider {
    static final Location HOME = location(View.PROJECTS);
    static final Location SETTINGS = location(View.SETTINGS);
    private final ProjectRuntime runtime;
    private final FxWorkbench workbench;

    StartViews(ProjectRuntime runtime, FxWorkbench workbench) {
        this.runtime = runtime;
        this.workbench = workbench;
    }

    private static Location location(View view) {
        return new Location(view, null, null, null, null, null, null, null, null, null, null, null);
    }

    static List<NavigationContribution> navigation() {
        return List.of(new Entry("app.projects", "项目", HOME),
                new Entry("app.settings", "设置", SETTINGS));
    }

    record Entry(String key, String label, Location target) implements NavigationContribution {
        @Override public boolean visible(Optional<Session> session) { return true; }
        @Override public Location destination(Optional<Session> session) { return target; }
    }

    @Override public Set<View> views() { return Set.of(View.PROJECTS, View.SETTINGS); }

    @Override public WorkspaceTab create(Location target) {
        if (target.view() == View.PROJECTS) return new ProjectsTab(runtime, workbench);
        var themes = workbench.themes();
        var light = new ToggleButton("浅色", Icon.SUN.node());
        var dark = new ToggleButton("深色", Icon.MOON.node());
        var group = new ToggleGroup();
        group.getToggles().setAll(light, dark);
        group.selectToggle(themes.current() == Theme.LIGHT ? light : dark);
        group.selectedToggleProperty().addListener((p, old, selected) -> {
            if (selected == null) group.selectToggle(old);
            else {
                var chosen = selected == dark ? Theme.DARK : Theme.LIGHT;
                if (themes.current() != chosen) themes.set(chosen);
            }
        });
        ChangeListener<Theme> reflect = (p, old, next) -> group.selectToggle(next == Theme.LIGHT ? light : dark);
        themes.themeProperty().addListener(reflect);

        var reset = Ui.button("恢复默认布局", Icon.LAYOUT, () -> {
            workbench.resetLayout();
            workbench.notifyUser("已恢复默认布局", Optional.empty());
        });
        var title = label("工作台设置", "headline");
        var palette = Ui.row(8, label("界面主题", "section"), Ui.spacer(), light, dark);
        var layout = Ui.row(8, label("面板布局", "section"), Ui.spacer(), reset);
        var service = Ui.row(8, label("模型服务", "section"), Ui.spacer(), label("尚未接入", "badge"));
        var content = new VBox(16, title, new Separator(), palette, layout, new Separator(), service);
        content.getStyleClass().add("workspace-settings");
        var scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        return new StartTab(target, scroll, () -> themes.themeProperty().removeListener(reflect));
    }

    private record StartTab(Location location, Node content, Runnable dispose) implements WorkspaceTab {
        @Override public void activate(Location target) {}
        @Override public void deactivate() {}
        @Override public boolean dirty() { return false; }
        @Override public Set<TabAction> enabled() { return Set.of(); }
        @Override public CompletionStage<Result<Unit>> execute(TabAction action) {
            return FxWorkbench.failure(Code.STATE_CONFLICT, "设置页不支持此命令");
        }
        @Override public CompletionStage<Result<Leave>> requestLeave() {
            return FxWorkbench.success(Leave.CLEAN);
        }
        @Override public CompletionStage<Result<Unit>> discardConfirmed() {
            return FxWorkbench.failure(Code.STATE_CONFLICT, "没有可放弃的编辑");
        }
        @Override public void close() { dispose.run(); }
    }

    static Label label(String name, String style) {
        return Ui.label(name, style);
    }

    static final class Tools implements ToolPaneProvider {
        private final FxWorkbench host;

        Tools() { this(null); }
        Tools(FxWorkbench host) { this.host = host; }

        @Override public String key() { return "app.start-tools"; }
        @Override public boolean supports(Location target) { return target.session() == null; }

        @Override public PaneHandle create(Location target) {
            var panel = new VBox(4);
            panel.getStyleClass().addAll("tool-panel", "start-tools");
            var home = shortcut("最近项目", Icon.FOLDER, () -> host.open(HOME));
            var settings = shortcut("工作台设置", Icon.SETTINGS, () -> host.open(SETTINGS));
            var pending = shortcut("核对操作", Icon.REFRESH, host::checkPending);
            var active = target.view() == View.PROJECTS ? home : settings;
            active.getStyleClass().add("selected");
            panel.getChildren().addAll(label("工作台", "tool-title"), home, settings, new Separator(), pending);
            return new StartPane(panel);
        }

        private static Button shortcut(String name, Icon icon, Runnable action) {
            var button = Ui.button(name, icon, action);
            button.getStyleClass().add("flat");
            button.setMaxWidth(Double.MAX_VALUE);
            return button;
        }
    }

    private record StartPane(Node node) implements PaneHandle {
        @Override public void close() {}
    }
}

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

/** PROJECTS with a session is its overview. The global launcher has no tab. */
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

    static Location overview(Session session) { return EvidenceViews.at(View.PROJECTS, session, null); }

    static List<NavigationContribution> navigation() {
        return List.of(new Entry("app.settings", "设置", SETTINGS));
    }

    record Entry(String key, String label, Location target) implements NavigationContribution {
        @Override public boolean visible(Optional<Session> session) { return true; }
        @Override public Location destination(Optional<Session> session) { return target; }
    }

    @Override public Set<View> views() { return Set.of(View.PROJECTS, View.SETTINGS); }

    @Override public WorkspaceTab create(Location target) {
        if (target.view() == View.PROJECTS) return new OverviewTab(runtime, workbench, target);
        return settings(workbench.themes(), workbench.desktop(), workbench.imageServices(), () -> {
            workbench.resetLayout();
            workbench.notifyUser("已恢复默认布局", Optional.empty());
        });
    }

    static WorkspaceTab settings(ThemeManager themes, Desktop desktop,
                                 org.panelweft.generation.workspace.ServiceSession services, Runnable resetLayout) {
        var light = new ToggleButton("浅色", Icon.SUN.node());
        var dark = new ToggleButton("深色", Icon.MOON.node());
        var group = new ToggleGroup();
        group.getToggles().setAll(light, dark);
        group.selectToggle(themes.current() == Theme.LIGHT ? light : dark);
        group.selectedToggleProperty().addListener((p, old, selected) -> {
            if (selected == null) group.selectToggle(old);
            else {
                var chosen = selected == dark ? Theme.DARK : Theme.LIGHT;
                if (desktop != null) desktop.themeProperty().set(chosen);
                else if (themes.current() != chosen) themes.set(chosen);
            }
        });
        ChangeListener<Theme> reflect = (p, old, next) -> group.selectToggle(next == Theme.LIGHT ? light : dark);
        themes.themeProperty().addListener(reflect);

        var reset = Ui.button("恢复默认布局", Icon.LAYOUT, resetLayout);
        var palette = Ui.row(8, label("界面主题", "section"), Ui.spacer(), light, dark);
        var layout = Ui.row(8, label("面板布局", "section"), Ui.spacer(), reset);
        var content = new VBox(16, label("应用设置", "headline"), new Separator(), palette);
        if (services != null) {
            var ai = Ui.button("配置 AI 服务", Icon.SETTINGS, () -> services.settings(content.getScene().getWindow()));
            ai.setId("settings-ai");
            content.getChildren().add(Ui.row(8, label("图像生成", "section"), Ui.spacer(), ai));
        }
        var bindings = new java.util.ArrayList<Runnable>();
        if (desktop != null) {
            var compact = option("紧凑导航栏（仅图标）", "compact", desktop.compactProperty(), bindings);
            var reduced = option("减少动效", "reduced", Motion.reducedProperty(), bindings);
            var restore = option("重新打开项目时恢复上次工作区", "restore", desktop.restoreProperty(), bindings);
            var welcome = new RadioButton("显示欢迎窗口");
            var reopen = new RadioButton("重新打开最近项目");
            reopen.setId("reopen");
            var startup = new ToggleGroup();
            startup.getToggles().setAll(welcome, reopen);
            startup.selectToggle(desktop.reopenProperty().get() ? reopen : welcome);
            startup.selectedToggleProperty().addListener((p, old, selected) -> {
                if (selected != null) desktop.reopenProperty().set(selected == reopen);
            });
            ChangeListener<Boolean> update = (p, old, next) -> startup.selectToggle(next ? reopen : welcome);
            desktop.reopenProperty().addListener(update);
            bindings.add(() -> desktop.reopenProperty().removeListener(update));
            content.getChildren().addAll(compact, reduced, layout, new Separator(),
                    label("启动时", "section"), new FlowPane(16, 10, welcome, reopen), restore);
        } else content.getChildren().add(layout);
        content.getStyleClass().add("workspace-settings");
        var scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        return new StartTab(SETTINGS, scroll, () -> {
            themes.themeProperty().removeListener(reflect);
            bindings.forEach(Runnable::run);
        });
    }

    private static CheckBox option(String text, String id, javafx.beans.property.BooleanProperty setting,
                                   List<Runnable> bindings) {
        var box = new CheckBox(text);
        box.setId(id);
        box.setWrapText(true);
        box.selectedProperty().bindBidirectional(setting);
        bindings.add(() -> box.selectedProperty().unbindBidirectional(setting));
        return box;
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

}

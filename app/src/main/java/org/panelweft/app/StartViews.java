package org.panelweft.app;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.scene.shape.SVGPath;
import org.panelweft.api.Code;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Unit;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.NavigationContribution;
import org.panelweft.ui.PaneHandle;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.TabProvider;
import org.panelweft.ui.ToolPaneProvider;
import org.panelweft.ui.View;
import org.panelweft.ui.WorkspaceTab;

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
        var title = label("服务设置", "headline");
        var sub = label("模型配置与连接测试尚未接入", "subtitle");
        var hint = label("当前版本不会读取密钥或调用外部服务。", "hint");
        var content = new VBox(10, mark(), title, sub, hint);
        content.setAlignment(Pos.CENTER);
        content.getStyleClass().add("start");
        return new StartTab(target, content);
    }

    private record StartTab(Location location, Node content) implements WorkspaceTab {
        @Override public void activate(Location target) {}
        @Override public void deactivate() {}
        @Override public boolean dirty() { return false; }
        @Override public Set<TabAction> enabled() { return Set.of(); }
        @Override public CompletionStage<Result<Unit>> execute(TabAction action) {
            return FxWorkbench.failure(Code.STATE_CONFLICT, "只读页面无法编辑");
        }
        @Override public CompletionStage<Result<Leave>> requestLeave() {
            return FxWorkbench.success(Leave.CLEAN);
        }
        @Override public CompletionStage<Result<Unit>> discardConfirmed() {
            return FxWorkbench.failure(Code.STATE_CONFLICT, "只读页面没有可放弃的编辑");
        }
        @Override public void close() {}
    }

    static Label label(String name, String style) {
        var label = new Label(name);
        label.getStyleClass().add(style);
        return label;
    }

    static Node mark() {
        // A small comic page with one diagonal gutter.
        var image = new SVGPath();
        image.setContent("M0 0 H54 L22 30 H0 Z M60 0 V30 H28 Z M0 35 H19 V58 H0 Z M24 35 H60 V58 H24 Z");
        image.getStyleClass().add("mark");
        return image;
    }

    static Button unavailable(String text) {
        var button = new Button(text);
        button.setDisable(true);
        button.setMaxWidth(Double.MAX_VALUE);
        return button;
    }

    static final class Tools implements ToolPaneProvider {
        @Override public String key() { return "app.start-tools"; }
        @Override public boolean supports(Location target) { return target.session() == null; }

        @Override public PaneHandle create(Location target) {
            var panel = new VBox(10);
            panel.getStyleClass().add("tool-panel");
            if (target.view() == View.PROJECTS) {
                panel.getChildren().addAll(label("项目目录", "tool-title"),
                        tip("创建项目时，请选择一个空文件夹。创建完成后可从最近项目中打开。"),
                        label("打开已有项目", "section"),
                        tip("选择包含 panelweft.sqlite 的文件夹。同名项目可以通过目录和编号区分。"),
                        label("未收到保存结果", "section"),
                        tip("点击右下角的「核对操作」，按原操作号查询。"));
            } else {
                panel.getChildren().addAll(label("服务设置", "tool-title"), unavailable("模型配置"),
                        unavailable("连接测试"));
            }
            return new StartPane(panel);
        }

        private static Label tip(String text) {
            var note = label(text, "muted");
            note.setWrapText(true);
            note.setMaxWidth(176);
            return note;
        }
    }

    private record StartPane(Node node) implements PaneHandle {
        @Override public void close() {}
    }
}

package org.panelweft.editor.ui.contribution;

import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Location;
import org.panelweft.ui.PaneHandle;
import org.panelweft.ui.ToolPaneProvider;
import org.panelweft.ui.Ui;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;

/** Tool pane for the projects view: short guidance and a refresh hint. */
public final class ProjectToolPaneProvider implements ToolPaneProvider {
    public static final String KEY = "asset-editor.project-tools";
    private final NewDraftIntentCache intents;
    private final Workbench workbench;

    public ProjectToolPaneProvider(NewDraftIntentCache intents, Workbench workbench) {
        this.intents = intents;
        this.workbench = workbench;
    }

    @Override public String key() { return KEY; }

    @Override
    public boolean supports(Location target) {
        return target != null && target.view() == View.PROJECTS;
    }

    @Override
    public PaneHandle create(Location target) {
        var panel = new VBox(8);
        panel.getStyleClass().add("tool-panel");
        panel.getChildren().addAll(
                Ui.row(6, Icon.PROJECT.node(), title("项目目录")),
                tip("新建项目请选择一个空文件夹；创建只初始化，不会自动切换当前项目。"),
                Ui.row(6, Icon.FOLDER.node(), title("打开已有项目")),
                tip("同名项目按项目标识区分。目标载入失败时保留当前工作区与输入。"),
                Ui.row(6, Icon.REFRESH.node(), title("未收到结果")),
                tip("点击「核对操作」按原操作号查询，不要换号重复提交。"));
        return new Pane(panel);
    }

    static Label title(String text) {
        return Ui.label(text, "tool-title");
    }

    static Label tip(String text) {
        var label = Ui.label(text, "muted");
        label.setWrapText(true);
        label.setMaxWidth(176);
        return label;
    }

    record Pane(Node node) implements PaneHandle {
        @Override public void close() { }
    }
}

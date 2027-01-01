package org.panelweft.generation.workspace;

import java.util.List;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

final class GenerationPanel implements SidePanelHandle {
    private final VBox root;
    private final TaskBrowser browser;
    private final SourcePicker picker;

    GenerationPanel(GenerationWorkspace studio) {
        browser = new TaskBrowser(studio);
        picker = new SourcePicker(studio, Kind.SHOT, "进入生成",
                v -> studio.host.open(studio.at(View.GENERATE, v.ref())));
        var source = Ui.section("选择分镜", picker);
        source.setExpanded(false);
        root = new VBox(8, source, new FlowPane(6, 4, Ui.button("全部任务", Icon.CLOCK, () ->
                studio.host.open(studio.task(null, null))), Ui.button("设置", Icon.SETTINGS,
                () -> studio.settings(browser.getScene().getWindow()))), browser);
        root.setPadding(new Insets(8));
        VBox.setVgrow(browser, Priority.ALWAYS);
    }

    @Override public List<Node> actions() { return List.of(Ui.icon(Icon.REFRESH, "刷新任务", browser::refresh)); }
    @Override public Node node() { return root; }
    @Override public void activate() { browser.refresh(); }
    @Override public void close() { picker.close(); browser.close(); }
}

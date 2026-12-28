package org.panelweft.editor.ui.contribution;

import javafx.scene.Node;
import javafx.scene.layout.VBox;
import org.panelweft.api.Kind;
import org.panelweft.api.Session;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.service.NewDraftOpener;
import org.panelweft.ui.Location;
import org.panelweft.ui.PaneHandle;
import org.panelweft.ui.ToolPaneProvider;
import org.panelweft.ui.Ui;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;
import org.panelweft.ui.Icon;

/**
 * Tool pane for LIBRARY and EDIT: new-settings entries register a DraftId intent and ask
 * the workbench to open the EDIT location. Other editors arrive in later milestones.
 */
public final class LibraryToolPaneProvider implements ToolPaneProvider {
    public static final String KEY = "asset-editor.library-tools";
    private final NewDraftOpener opener;
    private final Workbench workbench;

    public LibraryToolPaneProvider(EditorServices services, NewDraftIntentCache intents, Workbench workbench) {
        this.workbench = workbench;
        this.opener = new NewDraftOpener(services.drafts(), workbench, intents);
    }

    @Override public String key() { return KEY; }

    @Override
    public boolean supports(Location target) {
        return target != null && (target.view() == View.LIBRARY || target.view() == View.EDIT);
    }

    @Override
    public PaneHandle create(Location target) {
        var panel = new VBox(8);
        panel.getStyleClass().add("tool-panel");
        panel.getChildren().add(Ui.label("新建设定", "tool-title"));
        Session session = target.session();
        var entries = new Object[][]{
                {"新建角色", Kind.CHARACTER, Icon.CHARACTER},
                {"新建场景", Kind.SCENE, Icon.SCENE},
                {"新建道具", Kind.PROP, Icon.PROP}};
        for (var entry : entries) {
            var button = Ui.button((String) entry[0], (Icon) entry[2],
                    () -> openNew(session, (Kind) entry[1]));
            button.setMaxWidth(Double.MAX_VALUE);
            button.setDisable(session == null);
            panel.getChildren().add(button);
        }
        panel.getChildren().addAll(
                Ui.label("后续阶段", "tool-title"),
                ProjectToolPaneProvider.tip("脚本、分镜、原文与图片导入在后续开发日接入；当前只开放设定编辑。"));
        return new Pane(panel);
    }

    private void openNew(Session session, Kind kind) {
        if (session == null) return;
        opener.openSettings(session, kind).whenComplete((result, error) -> {
            if (error != null || result == null || result.status() != org.panelweft.api.Status.OK) {
                workbench.notifyUser("未能打开新建设定", result == null ? java.util.Optional.empty()
                        : java.util.Optional.ofNullable(result.problem()));
            }
        });
    }

    record Pane(Node node) implements PaneHandle {
        @Override public void close() { }
    }
}

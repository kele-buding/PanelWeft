package org.panelweft.editor.ui.contribution;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.scene.Node;
import javafx.scene.layout.VBox;
import org.panelweft.api.Kind;
import org.panelweft.api.Session;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.runtime.UiScheduler;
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
    private final EditorServices services;
    private final NewDraftIntentCache intents;
    private final Workbench workbench;
    private final UiScheduler ui;

    public LibraryToolPaneProvider(EditorServices services, NewDraftIntentCache intents,
                                   Workbench workbench, UiScheduler ui) {
        this.services = services;
        this.intents = intents;
        this.workbench = workbench;
        this.ui = ui;
    }

    @Override public String key() { return KEY; }

    @Override
    public boolean supports(Location target) {
        return target != null && (target.view() == View.LIBRARY || target.view() == View.EDIT);
    }

    @Override
    public PaneHandle create(Location target) {
        var alive = new AtomicBoolean(true);
        var opener = new NewDraftOpener(services.drafts(), workbench, intents, ui, alive::get);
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
                    () -> openNew(opener, alive, session, (Kind) entry[1]));
            button.setMaxWidth(Double.MAX_VALUE);
            button.setDisable(session == null);
            panel.getChildren().add(button);
        }
        panel.getChildren().addAll(
                Ui.label("后续阶段", "tool-title"),
                ProjectToolPaneProvider.tip("脚本、分镜编辑与计划内手工步骤在后续开发日接入。"));
        return new Pane(panel, alive);
    }

    private void openNew(NewDraftOpener opener, AtomicBoolean alive, Session session, Kind kind) {
        if (session == null || !alive.get()) return;
        opener.openSettings(session, kind).whenComplete((result, error) -> {
            ui.run(() -> {
                if (!alive.get() || error != null || result == null
                        || result.status() == org.panelweft.api.Status.OK) return;
                workbench.notifyUser("未能打开新建设定", Optional.ofNullable(result.problem()));
            });
        });
    }

    record Pane(Node node, AtomicBoolean alive) implements PaneHandle {
        @Override public void close() { alive.set(false); }
    }
}

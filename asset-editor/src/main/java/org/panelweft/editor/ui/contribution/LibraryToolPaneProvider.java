package org.panelweft.editor.ui.contribution;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.scene.Node;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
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
    private final EditorTabProvider tabs;

    public LibraryToolPaneProvider(EditorServices services, NewDraftIntentCache intents,
                                   Workbench workbench, UiScheduler ui) {
        this(services, intents, workbench, ui, null);
    }

    public LibraryToolPaneProvider(EditorServices services, NewDraftIntentCache intents,
                                   Workbench workbench, UiScheduler ui, EditorTabProvider tabs) {
        this.services = services;
        this.intents = intents;
        this.workbench = workbench;
        this.ui = ui;
        this.tabs = tabs;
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
        Session session = target.session();
        var create = new MenuButton("新建", Icon.PLUS.node());
        create.setId("library-new");
        for (Kind kind : java.util.List.of(Kind.CHARACTER, Kind.SCENE, Kind.PROP, Kind.SCRIPT, Kind.SHOT)) {
            var item = new MenuItem("新建" + org.panelweft.editor.ui.EditorText.kind(kind), Icon.kind(kind).node());
            item.setOnAction(e -> openNew(opener, alive, session, kind));
            create.getItems().add(item);
        }
        var panel = Ui.row(6, create);
        panel.setPadding(new javafx.geometry.Insets(6, 8, 8, 8));
        panel.setDisable(session == null);
        if (tabs != null) {
            var files = new MenuButton("导入", Icon.FOLDER.node());
            var book = new MenuItem("导入原文…", Icon.BOOK.node());
            var images = new MenuItem("导入图片…", Icon.IMAGE.node());
            book.setOnAction(e -> startImport(session, alive, false));
            images.setOnAction(e -> startImport(session, alive, true));
            files.getItems().addAll(book, images);
            panel.getChildren().add(files);
        }
        for (var child : panel.getChildren()) {
            var menu = (MenuButton) child;
            HBox.setHgrow(menu, Priority.ALWAYS);
            menu.setMaxWidth(Double.MAX_VALUE);
            menu.graphicProperty().bind(javafx.beans.binding.Bindings.when(panel.widthProperty().lessThan(214))
                    .then((Node) null).otherwise(menu.getGraphic()));
        }
        return new Pane(panel, alive);
    }

    private void startImport(Session session, AtomicBoolean alive, boolean images) {
        if (session == null || !alive.get()) return;
        Location location = new LibraryNavigation().destination(Optional.of(session));
        workbench.open(location).whenComplete((result, error) -> ui.run(() -> {
            if (!alive.get()) return;
            if (error != null || result == null || result.status() != org.panelweft.api.Status.OK) {
                workbench.notifyUser("无法打开资产管理，请重试",
                        result == null ? Optional.empty() : Optional.ofNullable(result.problem()));
                return;
            }
            tabs.startImport(location, images);
        }));
    }

    private void openNew(NewDraftOpener opener, AtomicBoolean alive, Session session, Kind kind) {
        if (session == null || !alive.get()) return;
        opener.openNew(session, kind).whenComplete((result, error) -> {
            ui.run(() -> {
                if (!alive.get() || result != null && result.status() == org.panelweft.api.Status.OK) return;
                workbench.notifyUser("未能打开新建编辑页",
                        result == null ? Optional.empty() : Optional.ofNullable(result.problem()));
            });
        });
    }

    record Pane(Node node, AtomicBoolean alive) implements PaneHandle {
        @Override public void close() { alive.set(false); }
    }
}

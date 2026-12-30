package org.panelweft.editor.app;

import java.util.List;
import java.util.Objects;
import org.panelweft.editor.runtime.JavaFxScheduler;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.ui.contribution.EditorTabProvider;
import org.panelweft.editor.ui.contribution.LibraryNavigation;
import org.panelweft.editor.ui.contribution.LibraryToolPaneProvider;
import org.panelweft.editor.ui.contribution.ProjectNavigation;
import org.panelweft.editor.ui.contribution.ProjectToolPaneProvider;
import org.panelweft.ui.Workbench;

/** Module A's only public composition entry. The app constructs it and registers the contributions once. */
public final class AssetEditorModule {
    private final EditorServices services;
    private final Workbench workbench;
    private final NewDraftIntentCache intents;
    private final EditorContributions contributions;

    public AssetEditorModule(EditorServices services, Workbench workbench) {
        this(services, workbench, new JavaFxScheduler());
    }

    public AssetEditorModule(EditorServices services, Workbench workbench, UiScheduler ui) {
        this.services = Objects.requireNonNull(services, "services");
        this.workbench = Objects.requireNonNull(workbench, "workbench");
        Objects.requireNonNull(ui, "ui");
        this.intents = new NewDraftIntentCache();
        var tabs = new EditorTabProvider(services, workbench, intents, ui);
        this.contributions = new EditorContributions(
                List.of(new ProjectNavigation(), new LibraryNavigation()),
                List.of(new ProjectToolPaneProvider(intents, workbench),
                        new LibraryToolPaneProvider(services, intents, workbench, ui, tabs)),
                List.of(tabs));
    }

    public EditorContributions contributions() {
        return contributions;
    }

    public void dispose() {
        intents.dispose();
    }
}

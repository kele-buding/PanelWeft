package org.panelweft.editor.ui.contribution;

import java.lang.ref.WeakReference;
import java.util.Objects;
import java.util.Set;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.editor.ui.LibraryTab;
import org.panelweft.editor.ui.ProjectsTab;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabProvider;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;
import org.panelweft.ui.WorkspaceTab;

/** Creates module A's PROJECTS, LIBRARY and EDIT tabs and validates the location fields. */
public final class EditorTabProvider implements TabProvider {
    private final EditorServices services;
    private final Workbench workbench;
    private final NewDraftIntentCache intents;
    private final UiScheduler ui;
    private WeakReference<LibraryTab> mounted = new WeakReference<>(null);

    public EditorTabProvider(EditorServices services, Workbench workbench,
                             NewDraftIntentCache intents, UiScheduler ui) {
        this.services = Objects.requireNonNull(services, "services");
        this.workbench = Objects.requireNonNull(workbench, "workbench");
        this.intents = Objects.requireNonNull(intents, "intents");
        this.ui = Objects.requireNonNull(ui, "ui");
    }

    @Override
    public Set<View> views() {
        return Set.of(View.PROJECTS, View.LIBRARY, View.EDIT);
    }

    @Override
    public WorkspaceTab create(Location target) {
        if (target == null) throw new IllegalArgumentException("缺少定位信息");
        return switch (target.view()) {
            case PROJECTS -> new ProjectsTab(services, workbench, ui);
            case LIBRARY -> {
                if (target.session() == null) throw new IllegalArgumentException("资料库需要项目会话");
                var library = new LibraryTab(services, workbench, ui, target);
                mounted = new WeakReference<>(library);
                yield library;
            }
            case EDIT -> createEdit(target);
            default -> throw new IllegalArgumentException("不支持的视图");
        };
    }

    /** Only the library actually mounted by this project's workbench can host an import. */
    void startImport(Location target, boolean images) {
        LibraryTab library = mounted.get();
        if (library == null || library.controller().closed() || !target.session().equals(library.location().session())) {
            workbench.notifyUser("资产管理已关闭，请重新打开后再导入", java.util.Optional.empty());
            return;
        }
        library.startImport(images);
    }

    private WorkspaceTab createEdit(Location target) {
        if (target.session() == null) throw new IllegalArgumentException("编辑页需要项目会话");
        if (target.asset() == null && target.draft() == null && target.exact() == null) {
            throw new IllegalArgumentException("编辑页缺少目标资产、草稿或确切版本");
        }
        return new EditTab(services, workbench, ui, target, intents);
    }
}

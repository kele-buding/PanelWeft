package org.panelweft.editor.service;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Kind;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TextContent;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;

/**
 * Opens a new settings draft. The workbench route check now requires the draft to exist in
 * DraftService before an EDIT location is accepted, so the intent is registered and an
 * initial sequence-0 snapshot is staged first; the EDIT tab then restores that same DraftId.
 */
public final class NewDraftOpener {
    private final DraftService drafts;
    private final Workbench workbench;
    private final NewDraftIntentCache intents;

    public NewDraftOpener(DraftService drafts, Workbench workbench, NewDraftIntentCache intents) {
        this.drafts = Objects.requireNonNull(drafts, "drafts");
        this.workbench = Objects.requireNonNull(workbench, "workbench");
        this.intents = Objects.requireNonNull(intents, "intents");
    }

    /** Stages an empty settings draft and asks the workbench to open its EDIT location. */
    public CompletionStage<Result<DraftId>> openSettings(Session session, Kind kind) {
        if (session == null) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!NewDraftIntentCache.isSettings(kind)) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "只支持设定类型"));
        }
        DraftId draft;
        try {
            draft = intents.register(kind);
        } catch (IllegalStateException disposed) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "编辑器模块已释放"));
        }
        var initial = new AssetEdit(kind, null, null, "", new TextContent("", "", ""),
                List.of(), null, null, null);
        var mark = new DraftMark(draft, 0);
        return EditorResults.guard(drafts.put(session, mark, initial)).thenCompose(put -> {
            if (put.status() != Status.OK) {
                intents.forget(draft);
                return EditorResults.completed(new Result<DraftId>(put.status(), null, put.problem()));
            }
            var target = new Location(View.EDIT, session, null, null, null, draft,
                    null, null, null, null, null, null);
            return EditorResults.guard(workbench.open(target)).thenCompose(opened -> {
                if (opened.status() == Status.OK) return EditorResults.completed(EditorResults.ok(draft));
                intents.forget(draft);
                // Best effort cleanup of the empty staged draft when the tab could not open.
                drafts.discard(session, mark);
                return EditorResults.completed(new Result<DraftId>(opened.status(), null, opened.problem()));
            });
        });
    }
}

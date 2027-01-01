package org.panelweft.editor.service;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Kind;
import org.panelweft.api.ShotOrder;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TextContent;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;

/**
 * Opens a new settings draft. The workbench route check requires the draft to exist in
 * DraftService before an EDIT location is accepted, so the intent is registered and an
 * initial sequence-0 snapshot is staged first; the EDIT tab then restores that same DraftId.
 * All workbench navigation and panel feedback happens on the UI thread after re-checking
 * that the originating tool pane and session are still alive.
 */
public final class NewDraftOpener {
    private final DraftService drafts;
    private final Workbench workbench;
    private final NewDraftIntentCache intents;
    private final UiScheduler ui;
    private final BooleanSupplier alive;

    public NewDraftOpener(DraftService drafts, Workbench workbench, NewDraftIntentCache intents) {
        this(drafts, workbench, intents, UiScheduler.direct(), () -> true);
    }

    public NewDraftOpener(DraftService drafts, Workbench workbench, NewDraftIntentCache intents,
                          UiScheduler ui, BooleanSupplier alive) {
        this.drafts = Objects.requireNonNull(drafts, "drafts");
        this.workbench = Objects.requireNonNull(workbench, "workbench");
        this.intents = Objects.requireNonNull(intents, "intents");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
    }

    /** Stages an empty settings draft and asks the workbench to open its EDIT location. */
    public CompletionStage<Result<DraftId>> openSettings(Session session, Kind kind) {
        return openNew(session, kind);
    }

    /**
     * Stages an empty placeholder draft (settings/script AssetEdit or an empty SHOT order)
     * and asks the workbench to open its EDIT location. The placeholder only satisfies the
     * route check; the editor keeps the same DraftId for its first real edit.
     */
    public CompletionStage<Result<DraftId>> openNew(Session session, Kind kind) {
        if (session == null) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!NewDraftIntentCache.isCreatable(kind)) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "只支持设定、脚本或分镜类型"));
        }
        DraftId draft;
        try {
            draft = intents.register(kind);
        } catch (IllegalStateException disposed) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "编辑器模块已释放"));
        }
        Edit initial;
        if (kind == Kind.SHOT) {
            initial = new ShotOrder(0, List.of(), List.of(), null);
        } else {
            initial = new AssetEdit(kind, null, null, "", new TextContent("", "", ""),
                    List.of(), null, null, null);
        }
        var mark = new DraftMark(draft, 0);
        CompletionStage<Result<org.panelweft.api.DraftHead>> putStage;
        try {
            putStage = EditorResults.guardWrite(drafts.put(session, mark, initial));
        } catch (RuntimeException failure) {
            putStage = CompletableFuture.completedFuture(new Result<>(Status.UNKNOWN, null,
                    EditorResults.problem(Code.PENDING, "草稿暂存结果待核对", null)));
        }
        final CompletionStage<Result<org.panelweft.api.DraftHead>> firstPut = putStage;
        return ui.deliver(() -> firstPut).thenCompose(put -> ui.deliver(() -> {
            if (!alive.getAsBoolean()) {
                cleanup(session, draft, mark, put);
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "页面已关闭"));
            }
            if (put.status() != Status.OK) {
                intents.forget(draft);
                if (put.status() == Status.FAILED) cleanup(session, draft, mark, put);
                return EditorResults.completed(new Result<DraftId>(put.status(), null, put.problem()));
            }
            var target = new Location(View.EDIT, session, null, null, null, draft,
                    null, null, null, null, null, null);
            CompletionStage<Result<org.panelweft.api.Unit>> openStage;
            try {
                openStage = EditorResults.guard(workbench.open(target));
            } catch (RuntimeException failure) {
                openStage = EditorResults.completedFailure(Code.INTERNAL);
            }
            final CompletionStage<Result<org.panelweft.api.Unit>> finalOpen = openStage;
            return ui.deliver(() -> finalOpen).thenCompose(opened -> ui.deliver(() -> {
                if (opened.status() == Status.OK) return EditorResults.completed(EditorResults.ok(draft));
                intents.forget(draft);
                cleanup(session, draft, mark, put);
                return EditorResults.completed(new Result<DraftId>(opened.status(), null, opened.problem()));
            }));
        }));
    }

    /** Best-effort cleanup of an unused placeholder draft; never called after a tab accepted it. */
    private void cleanup(Session session, DraftId draft, DraftMark mark, Result<?> put) {
        intents.forget(draft);
        if (put.status() == Status.UNKNOWN) return; // the draft may exist; leave it for Core verification
        try {
            EditorResults.guardWrite(drafts.discard(session, mark));
        } catch (RuntimeException ignored) {
            // A failed cleanup leaves an empty draft; the project page lists it for explicit restore.
        }
    }
}

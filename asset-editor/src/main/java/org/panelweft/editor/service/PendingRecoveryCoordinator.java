package org.panelweft.editor.service;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.Action;
import org.panelweft.api.AssetId;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.editor.runtime.UiScheduler;

/**
 * Discovers undelivered operations of the current session through ProjectService.pending.
 * It never keeps a second recovery list and never resubmits a write.
 */
public final class PendingRecoveryCoordinator {
    private final Session session;
    private final ProjectService projects;
    private final UiScheduler ui;

    public PendingRecoveryCoordinator(Session session, ProjectService projects, UiScheduler ui) {
        this.session = Objects.requireNonNull(session, "session");
        this.projects = Objects.requireNonNull(projects, "projects");
        this.ui = Objects.requireNonNull(ui, "ui");
    }

    public CompletionStage<Result<List<PendingOperation>>> scan() {
        return EditorResults.guard(projects.pending(Optional.of(session)));
    }

    /** Pending SAVE_* operations that belong to an editor draft or asset. */
    public static boolean matchesSave(PendingOperation operation, Action action, DraftId draftId, AssetId assetId) {
        if (operation == null || operation.key().action() != action) return false;
        if (draftId != null && operation.submitted() != null && draftId.equals(operation.submitted().draft())) {
            return true;
        }
        return assetId != null && assetId.equals(operation.asset());
    }

    public static boolean unresolved(PendingOperation operation) {
        return operation != null && operation.status() == Status.UNKNOWN;
    }
}

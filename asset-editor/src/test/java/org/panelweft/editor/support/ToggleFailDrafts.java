package org.panelweft.editor.support;

import java.util.concurrent.CompletionStage;
import org.panelweft.api.AssetId;
import org.panelweft.api.Batch;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Query;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Unit;
import org.panelweft.api.Window;
import java.util.Optional;
import org.panelweft.editor.service.EditorResults;

/** DraftService wrapper that can fail the next discard/put/read for failure-path tests. */
public final class ToggleFailDrafts implements DraftService {
    private final DraftService delegate;
    public boolean failNextDiscard;
    public boolean failNextPut;
    public boolean failNextRead;
    public int discardCalls;
    public int putCalls;

    public ToggleFailDrafts(DraftService delegate) {
        this.delegate = delegate;
    }

    @Override
    public CompletionStage<Result<Batch<DraftHead>>> list(Window window, AssetId asset) {
        return delegate.list(window, asset);
    }

    @Override
    public CompletionStage<Result<Optional<Draft>>> read(Query query, DraftId id) {
        if (failNextRead) {
            failNextRead = false;
            return EditorResults.completedFailure(org.panelweft.api.Code.PERSISTENCE_ERROR);
        }
        return delegate.read(query, id);
    }

    @Override
    public CompletionStage<Result<DraftHead>> put(Session session, DraftMark mark, Edit edit) {
        putCalls++;
        if (failNextPut) {
            failNextPut = false;
            return EditorResults.completedFailure(org.panelweft.api.Code.PERSISTENCE_ERROR);
        }
        return delegate.put(session, mark, edit);
    }

    @Override
    public CompletionStage<Result<Unit>> discard(Session session, DraftMark through) {
        discardCalls++;
        if (failNextDiscard) {
            failNextDiscard = false;
            return EditorResults.completedFailure(org.panelweft.api.Code.PERSISTENCE_ERROR);
        }
        return delegate.discard(session, through);
    }
}

package org.panelweft.editor.support;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.AssetId;
import org.panelweft.api.Batch;
import org.panelweft.api.Code;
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
import org.panelweft.editor.service.EditorResults;

/** DraftService double whose put always fails, for pre-stage failure paths. */
public final class FailingPutDrafts implements DraftService {
    private final DraftService delegate;
    public int putCalls;

    public FailingPutDrafts(DraftService delegate) {
        this.delegate = delegate;
    }

    @Override
    public CompletionStage<Result<Batch<DraftHead>>> list(Window window, AssetId asset) {
        return delegate.list(window, asset);
    }

    @Override
    public CompletionStage<Result<Optional<Draft>>> read(Query query, DraftId id) {
        return delegate.read(query, id);
    }

    @Override
    public CompletionStage<Result<DraftHead>> put(Session session, DraftMark mark, Edit edit) {
        putCalls++;
        return CompletableFuture.completedFuture(EditorResults.failed(Code.PERSISTENCE_ERROR, "写入失败"));
    }

    @Override
    public CompletionStage<Result<Unit>> discard(Session session, DraftMark through) {
        return delegate.discard(session, through);
    }
}

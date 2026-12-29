package org.panelweft.editor.support;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Batch;
import org.panelweft.api.Detail;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.Filter;
import org.panelweft.api.PageRange;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Summary;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Window;

/** Wraps a query service and can hold selected detail responses for late-response tests. */
public final class DelayedDetailQueries implements AssetQueryService {
    private final AssetQueryService delegate;
    private boolean holdNextDetail;
    private final Deque<Held> held = new ArrayDeque<>();

    private static final class Held {
        final Query query;
        final Ref ref;
        final CompletableFuture<Result<Detail>> answer = new CompletableFuture<>();

        Held(Query query, Ref ref) {
            this.query = query;
            this.ref = ref;
        }
    }

    public DelayedDetailQueries(AssetQueryService delegate) {
        this.delegate = delegate;
    }

    public void holdNextDetail() {
        holdNextDetail = true;
    }

    public int heldCount() {
        return held.size();
    }

    public void releaseNext() {
        Held next = held.poll();
        if (next == null) throw new IllegalStateException("no held detail");
        complete(next);
    }

    /** Completes the most recently held detail first. */
    public void releaseLast() {
        Held next = held.pollLast();
        if (next == null) throw new IllegalStateException("no held detail");
        complete(next);
    }

    private void complete(Held next) {
        delegate.detail(new Query(next.query.session(), java.util.UUID.randomUUID()), next.ref)
                .whenComplete((result, error) -> {
                    if (error != null || result == null) next.answer.completeExceptionally(error);
                    else next.answer.complete(result);
                });
    }

    @Override
    public CompletionStage<Result<Batch<Summary>>> search(Window window, Filter filter) {
        return delegate.search(window, filter);
    }

    @Override
    public CompletionStage<Result<Summary>> summary(Query query, AssetId asset) {
        return delegate.summary(query, asset);
    }

    @Override
    public CompletionStage<Result<Detail>> detail(Query query, Ref exact) {
        if (holdNextDetail) {
            holdNextDetail = false;
            var next = new Held(query, exact);
            held.add(next);
            return next.answer;
        }
        return delegate.detail(query, exact);
    }

    @Override
    public CompletionStage<Result<Batch<VersionInfo>>> versions(Window window, AssetId asset, Purpose purpose) {
        return delegate.versions(window, asset, purpose);
    }

    @Override
    public CompletionStage<Result<ExportSnapshot>> freezeExport(Query query, PageRange range) {
        return delegate.freezeExport(query, range);
    }
}

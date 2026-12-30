package org.panelweft.editor.support;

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
import org.panelweft.editor.service.EditorResults;

/** Query wrapper that fails the next detail and/or summary read without affecting other calls. */
public final class ToggleFailQueries implements AssetQueryService {
    private final AssetQueryService delegate;
    public boolean failNextDetail;
    public boolean failNextSummary;
    public boolean failNextVersions;
    public int detailCalls;
    public int summaryCalls;

    public ToggleFailQueries(AssetQueryService delegate) {
        this.delegate = delegate;
    }

    @Override
    public CompletionStage<Result<Batch<Summary>>> search(Window window, Filter filter) {
        return delegate.search(window, filter);
    }

    @Override
    public CompletionStage<Result<Summary>> summary(Query query, AssetId asset) {
        summaryCalls++;
        if (failNextSummary) {
            failNextSummary = false;
            return EditorResults.completedFailure(org.panelweft.api.Code.PERSISTENCE_ERROR);
        }
        return delegate.summary(query, asset);
    }

    @Override
    public CompletionStage<Result<Detail>> detail(Query query, Ref exact) {
        detailCalls++;
        if (failNextDetail) {
            failNextDetail = false;
            return EditorResults.completedFailure(org.panelweft.api.Code.PERSISTENCE_ERROR);
        }
        return delegate.detail(query, exact);
    }

    @Override
    public CompletionStage<Result<Batch<VersionInfo>>> versions(Window window, AssetId asset, Purpose purpose) {
        if (failNextVersions) {
            failNextVersions = false;
            return EditorResults.completedFailure(org.panelweft.api.Code.PERSISTENCE_ERROR);
        }
        return delegate.versions(window, asset, purpose);
    }

    @Override
    public CompletionStage<Result<ExportSnapshot>> freezeExport(Query query, PageRange range) {
        return delegate.freezeExport(query, range);
    }
}

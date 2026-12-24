package org.panelweft.api;

import java.util.concurrent.CompletionStage;

public interface AssetQueryService {
    CompletionStage<Result<Batch<Summary>>> search(Window window, Filter filter);
    CompletionStage<Result<Summary>> summary(Query query, AssetId asset);
    CompletionStage<Result<Detail>> detail(Query query, Ref exact);
    CompletionStage<Result<Batch<VersionInfo>>> versions(Window window, AssetId asset, Purpose purpose);
    CompletionStage<Result<ExportSnapshot>> freezeExport(Query query, PageRange range);
}

package org.panelweft.generation.page;

import java.util.List;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Code;
import org.panelweft.api.Filter;
import org.panelweft.api.Kind;
import org.panelweft.api.Purpose;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Summary;
import org.panelweft.api.VersionInfo;

/** Frame picker and replacement share metadata only. Actual image reads follow the user's selection. */
final class FrameQueries {
    private FrameQueries() {}

    static CompletionStage<Result<List<Summary>>> search(AssetQueryService queries, Session session,
                                                          String fragment) {
        Filter filter = new Filter(Kind.FRAME, fragment, Purpose.LAYOUT, false);
        return PageBatches.<Summary>collect(session, w -> queries.search(w, filter), "画格查询失败")
                .thenApply(result -> result.status() == Status.OK
                        && result.value().stream().anyMatch(s -> s.kind() != Kind.FRAME)
                        ? PageResults.failed(Code.STATE_CONFLICT, "画格查询返回了其他类型的资产") : result);
    }

    static CompletionStage<Result<List<VersionInfo>>> versions(AssetQueryService queries,
                                                                Session session, AssetId asset) {
        return PageBatches.<VersionInfo>collect(session, w -> queries.versions(w, asset, Purpose.LAYOUT),
                "画格版本查询失败").thenApply(result -> result.status() == Status.OK
                        && result.value().stream().anyMatch(v -> !asset.equals(v.ref().asset()))
                        ? PageResults.failed(Code.STATE_CONFLICT, "版本查询返回了其他画格") : result);
    }
}

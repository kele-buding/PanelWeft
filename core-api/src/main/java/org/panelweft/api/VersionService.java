package org.panelweft.api;

import java.util.concurrent.CompletionStage;

public interface VersionService {
    CompletionStage<Result<Batch<HistoryEntry>>> history(Window window, AssetId asset);
    CompletionStage<Result<Diff>> compare(Query query, Ref left, Ref right);
    CompletionStage<Result<Receipt>> switchTo(Write write, Ref current, Ref target);
    CompletionStage<Result<Receipt>> restore(Write write, Ref current, Ref source, long linkRevision);
    CompletionStage<Result<Receipt>> setActive(Write write, Ref current, boolean expected,
                                               boolean active, long usageRevision);
}

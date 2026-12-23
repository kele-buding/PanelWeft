package org.panelweft.api;

import java.util.concurrent.CompletionStage;

public interface AssetCommandService {
    CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit);
    CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image);
    CompletionStage<Result<Receipt>> savePage(Write write, PageEdit page);
    CompletionStage<Result<Receipt>> replaceSlots(Write write, Swap change);
    CompletionStage<Result<Lookup>> receipt(Query query, OpKey original);
}

package org.panelweft.api;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

public interface DependencyService {
    CompletionStage<Result<Usage>> usage(Query query, AssetId asset);
    CompletionStage<Result<Batch<Trace>>> trace(Window window, Ref start, Direction direction);
    CompletionStage<Result<Batch<Impact>>> impacts(Window window, Ref output);
    CompletionStage<Result<Batch<Trace>>> paths(Window window, UUID issue);
    CompletionStage<Result<Receipt>> correct(Write write, Ref output, long linkRevision,
                                             List<Link> verified, String reason);
    CompletionStage<Result<Receipt>> review(Write write, Decision decision);
    CompletionStage<Result<Receipt>> recheck(Write write, UUID issue, long revision);
}

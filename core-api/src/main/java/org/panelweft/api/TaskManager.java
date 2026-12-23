package org.panelweft.api;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

public interface TaskManager {
    <T> Job<T> submit(Session session, String label, boolean cancellable,
                      Function<JobControl, CompletionStage<Result<T>>> work);
    CompletionStage<Result<List<JobView>>> jobs(Query query);
    CompletionStage<Result<JobView>> cancel(Session session, UUID job);
}

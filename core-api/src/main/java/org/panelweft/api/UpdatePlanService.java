package org.panelweft.api;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

public interface UpdatePlanService {
    CompletionStage<Result<PlanDraft>> preview(Query query, List<StepSpec> selected);
    CompletionStage<Result<Receipt>> create(Write write, PlanDraft confirmed);
    CompletionStage<Result<Batch<Plan>>> list(Window window);
    CompletionStage<Result<Plan>> get(Query query, UUID plan);
    CompletionStage<Result<Receipt>> feedback(Write write, Feedback fact);
}

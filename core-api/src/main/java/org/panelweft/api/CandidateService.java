package org.panelweft.api;

import java.util.concurrent.CompletionStage;

public interface CandidateService {
    CompletionStage<Result<Receipt>> retain(Write write, Incoming image);
    CompletionStage<Result<Receipt>> adopt(Write write, Adoption adoption);
    CompletionStage<Result<Receipt>> clean(Write write, Cleanup confirmed);
}

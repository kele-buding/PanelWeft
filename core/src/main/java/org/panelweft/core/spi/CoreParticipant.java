package org.panelweft.core.spi;

import java.util.Optional;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.Adoption;
import org.panelweft.api.CandidateCommand;
import org.panelweft.api.Cleanup;
import org.panelweft.api.Incoming;
import org.panelweft.api.OperationId;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Unit;
import org.panelweft.api.Write;

public interface CoreParticipant {
    Optional<Result<Receipt>> previous(Write write, CandidateCommand command);
    Result<Receipt> occupy(Write write, Incoming item);
    Result<Receipt> register(Write write, Adoption adoption);
    Result<Unit> reserve(Write write, Cleanup item);
    CompletionStage<Result<Unit>> isolate(Session session, OperationId operation);
    Result<Receipt> finish(Write write, Cleanup item);
    CompletionStage<Result<Unit>> recover(Session session, OperationId operation);
}

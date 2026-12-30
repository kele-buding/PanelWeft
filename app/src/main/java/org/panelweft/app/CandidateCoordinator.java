package org.panelweft.app;

import java.util.concurrent.CompletionStage;
import org.panelweft.api.*;
import org.panelweft.core.CandidateTransactions;
import org.panelweft.core.WriteCoordinator;
import org.panelweft.generation.spi.CandidateParticipant;

/** Only the composition root sees the two participants. Each callback runs in the same writer. */
final class CandidateCoordinator implements CandidateService {
    private final WriteCoordinator writes;
    private final CandidateParticipant generation;

    CandidateCoordinator(WriteCoordinator writes, CandidateParticipant generation) {
        this.writes = writes;
        this.generation = generation;
    }

    @Override public CompletionStage<Result<Receipt>> retain(Write write, Incoming image) {
        return CandidateTransactions.submit(writes, write, image, generation == null ? null : core -> {
            var attached = generation.attach(write, image);
            return attached.status() == Status.OK ? core.occupy(write, image) : reject(attached);
        }, null);
    }

    @Override public CompletionStage<Result<Receipt>> adopt(Write write, Adoption adoption) {
        return CandidateTransactions.submit(writes, write, adoption, generation == null ? null : core -> {
            var locked = generation.lock(write, adoption);
            return locked.status() == Status.OK ? core.register(write, adoption) : reject(locked);
        }, receipt -> generation.link(write, adoption.selected().source().candidate(),
                receipt.versions().getFirst().saved()));
    }

    @Override public CompletionStage<Result<Receipt>> clean(Write write, Cleanup confirmed) {
        return CandidateTransactions.submit(writes, write, confirmed, null, null);
    }

    private static Result<Receipt> reject(Result<Unit> result) {
        return new Result<>(result.status(), null, result.problem());
    }
}

package org.panelweft.app;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.panelweft.api.*;
import org.panelweft.generation.api.GenerationPort;
import org.panelweft.generation.candidate.CandidateWorkflow;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.ProjectTransactions;

/** App composition only. A module registers its schema and participant before receiving CandidateService. */
interface GenerationModule {
    List<Migration> migrations();
    CandidateParticipant participant();
    GenerationPort connect(Services services);

    record Services(ProjectTransactions transactions, AssetQueryService assets, AssetCommandService commands,
                    ResourceService resources, CandidateService candidates, UpdatePlanService plans,
                    PlatformService platform, CredentialStore credentials, EventBus events,
                    Supplier<Context> context, CandidateWorkflow.RetainCheck retainCheck) {}

    /** Keep the storage lifecycle and its binding methods out of the generation wiring. */
    static ProjectTransactions transactions(ProjectTransactions storage) {
        return new ProjectTransactions() {
            @Override public <T> CompletionStage<T> read(UUID project, UUID session, Supplier<T> work) {
                return storage.read(project, session, work);
            }

            @Override public <T> CompletionStage<T> write(UUID project, UUID session, Supplier<T> work,
                                                           Predicate<T> commitIf) {
                return storage.write(project, session, work, commitIf);
            }
        };
    }
}

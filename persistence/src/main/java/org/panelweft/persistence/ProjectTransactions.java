package org.panelweft.persistence;

import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;
import java.util.function.Supplier;

public interface ProjectTransactions {
    <T> CompletionStage<T> read(UUID project, UUID session, Supplier<T> work);
    <T> CompletionStage<T> write(UUID project, UUID session, Supplier<T> work,
                                 Predicate<T> commitIf);
}

package org.panelweft.persistence;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

public interface ProjectStorage {
    CompletionStage<Void> openExclusive(UUID project, Path directory);
    CompletionStage<Void> migrate(UUID project);
    CompletionStage<Void> close(UUID project);
}

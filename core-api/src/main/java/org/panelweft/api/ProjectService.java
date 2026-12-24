package org.panelweft.api;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

public interface ProjectService {
    CompletionStage<Result<List<ProjectInfo>>> recent();
    CompletionStage<Result<ProjectInfo>> create(CreateProject request);
    CompletionStage<Result<List<PendingOperation>>> pending(Optional<Session> scope);
    CompletionStage<Result<Lookup>> creation(OpKey key);
    CompletionStage<Result<Unit>> acknowledge(Optional<Session> scope, OpKey key, Status seen);
    CompletionStage<Result<Context>> open(Session previous, ProjectId target, Path directory);
    CompletionStage<Result<Optional<Context>>> current();
    CompletionStage<Result<Unit>> close(Session expected);
}

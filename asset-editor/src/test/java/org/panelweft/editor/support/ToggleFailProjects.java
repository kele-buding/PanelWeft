package org.panelweft.editor.support;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.Context;
import org.panelweft.api.CreateProject;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.ProjectId;
import org.panelweft.api.ProjectInfo;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.editor.service.EditorResults;

/** ProjectService wrapper that can fail the next acknowledge for retry tests. */
public final class ToggleFailProjects implements ProjectService {
    private final ProjectService delegate;
    public int failNextAcks;
    public int ackCalls;
    public int createCalls;
    public int creationCalls;

    public ToggleFailProjects(ProjectService delegate) {
        this.delegate = delegate;
    }

    @Override
    public CompletionStage<Result<List<ProjectInfo>>> recent() {
        return delegate.recent();
    }

    @Override
    public CompletionStage<Result<ProjectInfo>> create(CreateProject request) {
        createCalls++;
        return delegate.create(request);
    }

    @Override
    public CompletionStage<Result<List<PendingOperation>>> pending(Optional<Session> scope) {
        return delegate.pending(scope);
    }

    @Override
    public CompletionStage<Result<Lookup>> creation(OpKey key) {
        creationCalls++;
        return delegate.creation(key);
    }

    @Override
    public CompletionStage<Result<Unit>> acknowledge(Optional<Session> scope, OpKey key, Status seen) {
        ackCalls++;
        if (failNextAcks > 0) {
            failNextAcks--;
            return EditorResults.completedFailure(org.panelweft.api.Code.PERSISTENCE_ERROR);
        }
        return delegate.acknowledge(scope, key, seen);
    }

    @Override
    public CompletionStage<Result<Context>> open(Session previous, ProjectId target, Path directory) {
        return delegate.open(previous, target, directory);
    }

    @Override
    public CompletionStage<Result<Optional<Context>>> current() {
        return delegate.current();
    }

    @Override
    public CompletionStage<Result<Unit>> close(Session expected) {
        return delegate.close(expected);
    }
}

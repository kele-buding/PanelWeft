package org.panelweft.editor.support;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.Code;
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

/**
 * Contract-shaped ProjectService double for project entry tests. The fixture does not
 * implement create/open/creation, so module A owns this narrow double (design §1.2).
 */
public final class ProjectFlowDouble implements ProjectService {
    public record Ack(Optional<Session> scope, OpKey key, Status seen) { }

    public final List<CreateProject> createCalls = new ArrayList<>();
    public final List<Session> openPrevious = new ArrayList<>();
    public final List<ProjectId> openTargets = new ArrayList<>();
    public final List<Path> openDirectories = new ArrayList<>();
    public final List<OpKey> creationCalls = new ArrayList<>();
    public final List<Ack> acknowledgements = new ArrayList<>();
    public final List<Optional<Session>> pendingScopes = new ArrayList<>();

    public Result<List<ProjectInfo>> recentResult = ok(List.of());
    public Result<Optional<Context>> currentResult = ok(Optional.empty());
    public Result<List<PendingOperation>> pendingResult = ok(List.of());
    public final Deque<Result<ProjectInfo>> createResults = new ArrayDeque<>();
    public final Deque<Result<Lookup>> creationResults = new ArrayDeque<>();
    public final Deque<Result<Context>> openResults = new ArrayDeque<>();
    public final Deque<Result<Unit>> ackResults = new ArrayDeque<>();
    public boolean holdNextCreate;
    public boolean holdNextOpen;
    public CompletableFuture<Result<ProjectInfo>> heldCreate;
    public CompletableFuture<Result<Context>> heldOpen;
    public CompletableFuture<Result<Unit>> heldAck;
    public CompletableFuture<Result<List<PendingOperation>>> heldPending;
    public java.util.function.Function<CreateProject, Result<ProjectInfo>> createHandler;
    public boolean failNextCreateWithException;

    public static <T> Result<T> ok(T value) {
        return new Result<>(Status.OK, value, null);
    }

    public static <T> Result<T> fail(Code code) {
        return org.panelweft.editor.service.EditorResults.failed(code);
    }

    public static <T> Result<T> pending() {
        return org.panelweft.editor.service.EditorResults.failed(Code.PENDING);
    }

    @Override
    public CompletionStage<Result<List<ProjectInfo>>> recent() {
        return CompletableFuture.completedFuture(recentResult);
    }

    @Override
    public CompletionStage<Result<ProjectInfo>> create(CreateProject request) {
        createCalls.add(request);
        if (holdNextCreate) {
            holdNextCreate = false;
            heldCreate = new CompletableFuture<>();
            return heldCreate;
        }
        if (createHandler != null) {
            return CompletableFuture.completedFuture(createHandler.apply(request));
        }
        if (failNextCreateWithException) {
            failNextCreateWithException = false;
            return CompletableFuture.failedFuture(new RuntimeException("connection reset"));
        }
        Result<ProjectInfo> result = createResults.isEmpty() ? fail(Code.STATE_CONFLICT) : createResults.poll();
        return CompletableFuture.completedFuture(result);
    }

    /** Replies to create() with a ProjectInfo carrying the request's own ProjectId and directory. */
    public void answerCreate(String name, String description) {
        createHandler = request -> ok(new ProjectInfo(request.id(), name, description, request.directory(), true, true));
    }

    public void completeCreate(Result<ProjectInfo> result) {
        if (heldCreate == null) throw new IllegalStateException("no held create");
        heldCreate.complete(result);
    }

    @Override
    public CompletionStage<Result<List<PendingOperation>>> pending(Optional<Session> scope) {
        pendingScopes.add(scope);
        if (heldPending != null) return heldPending;
        return CompletableFuture.completedFuture(pendingResult);
    }

    @Override
    public CompletionStage<Result<Lookup>> creation(OpKey key) {
        creationCalls.add(key);
        Result<Lookup> result = creationResults.isEmpty() ? fail(Code.STATE_CONFLICT) : creationResults.poll();
        return CompletableFuture.completedFuture(result);
    }

    @Override
    public CompletionStage<Result<Unit>> acknowledge(Optional<Session> scope, OpKey key, Status seen) {
        acknowledgements.add(new Ack(scope, key, seen));
        if (heldAck != null) return heldAck;
        Result<Unit> result = ackResults.isEmpty() ? ok(Unit.DONE) : ackResults.poll();
        return CompletableFuture.completedFuture(result);
    }

    @Override
    public CompletionStage<Result<Context>> open(Session previous, ProjectId target, Path directory) {
        openPrevious.add(previous);
        openTargets.add(target);
        openDirectories.add(directory);
        if (holdNextOpen) {
            holdNextOpen = false;
            heldOpen = new CompletableFuture<>();
            return heldOpen;
        }
        Result<Context> result = openResults.isEmpty() ? fail(Code.STATE_CONFLICT) : openResults.poll();
        return CompletableFuture.completedFuture(result);
    }

    public void completeOpen(Result<Context> result) {
        if (heldOpen == null) throw new IllegalStateException("no held open");
        heldOpen.complete(result);
    }

    @Override
    public CompletionStage<Result<Optional<Context>>> current() {
        return CompletableFuture.completedFuture(currentResult);
    }

    @Override
    public CompletionStage<Result<Unit>> close(Session expected) {
        return CompletableFuture.completedFuture(ok(Unit.DONE));
    }
}

package org.panelweft.editor.support;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.ImageHandle;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.Code;
import org.panelweft.api.PreparationId;
import org.panelweft.api.PreparedImage;
import org.panelweft.api.Query;
import org.panelweft.api.ReadImage;
import org.panelweft.api.ResourceId;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Unit;
import org.panelweft.editor.service.EditorResults;

/**
 * Delegates resource calls to the shared fixture while counting calls and allowing a test
 * to hold one prepare or acquire response to exercise cancellation / late delivery.
 */
public final class RecordingResources implements ResourceService {
    private final ResourceService delegate;
    private final List<Path> prepared = new ArrayList<>();
    private final List<PreparationId> released = new ArrayList<>();
    private final List<ResourceId> inspected = new ArrayList<>();
    private final List<ReadImage> acquired = new ArrayList<>();
    private int holdPrepareAt = -1;
    private int holdAcquireAt = -1;
    private int prepareCalls;
    private int acquireCalls;
    private CompletableFuture<Result<PreparedImage>> heldPrepare;
    private CompletableFuture<Result<ImageHandle>> heldAcquire;

    public RecordingResources(ResourceService delegate) {
        this.delegate = delegate;
    }

    public void holdPrepareAtCall(int ordinal) { holdPrepareAt = ordinal; }
    public void holdAcquireAtCall(int ordinal) { holdAcquireAt = ordinal; }
    public int prepareCalls() { return prepareCalls; }
    public int acquireCalls() { return acquireCalls; }
    public List<Path> prepared() { return List.copyOf(prepared); }
    public List<PreparationId> released() { return List.copyOf(released); }
    public List<ResourceId> inspected() { return List.copyOf(inspected); }
    public List<ReadImage> acquired() { return List.copyOf(acquired); }
    public boolean hasHeldPrepare() { return heldPrepare != null && !heldPrepare.isDone(); }
    public boolean hasHeldAcquire() { return heldAcquire != null && !heldAcquire.isDone(); }

    public void releaseHeldPrepare(Session session, Path file) {
        CompletableFuture<Result<PreparedImage>> answer = heldPrepare;
        heldPrepare = null;
        if (answer == null) return;
        delegate.prepare(session, file).whenComplete((result, error) ->
                answer.complete(error != null || result == null ? null : result));
    }

    public void releaseHeldAcquire() {
        CompletableFuture<Result<ImageHandle>> answer = heldAcquire;
        heldAcquire = null;
        if (answer == null) return;
        heldAcquireRequest.whenComplete((result, error) -> answer.complete(result));
    }

    private CompletableFuture<Result<ImageHandle>> heldAcquireRequest;
    private final Deque<Code> acquireFaults = new ArrayDeque<>();
    private final Deque<Code> prepareFaults = new ArrayDeque<>();

    public void failNextAcquire(Code code) { acquireFaults.add(code); }
    public void failNextPrepare(Code code) { prepareFaults.add(code); }

    @Override
    public CompletionStage<Result<PreparedImage>> prepare(Session session, Path authorizedFile) {
        prepareCalls++;
        prepared.add(authorizedFile);
        if (!prepareFaults.isEmpty()) {
            Code code = prepareFaults.poll();
            return CompletableFuture.completedFuture(EditorResults.failed(code, code.name()));
        }
        if (prepareCalls == holdPrepareAt) {
            heldPrepare = new CompletableFuture<>();
            return heldPrepare;
        }
        return delegate.prepare(session, authorizedFile);
    }

    @Override
    public CompletionStage<Result<ImageInfo>> inspect(Query query, ResourceId id) {
        inspected.add(id);
        return delegate.inspect(query, id);
    }

    @Override
    public CompletionStage<Result<ImageHandle>> acquire(Query query, ReadImage request) {
        acquireCalls++;
        acquired.add(request);
        if (!acquireFaults.isEmpty()) {
            Code code = acquireFaults.poll();
            return CompletableFuture.completedFuture(EditorResults.failed(code, code.name()));
        }
        if (acquireCalls == holdAcquireAt) {
            heldAcquire = new CompletableFuture<>();
            heldAcquireRequest = delegate.acquire(query, request).toCompletableFuture();
            return heldAcquire;
        }
        return delegate.acquire(query, request);
    }

    @Override
    public CompletionStage<Result<Unit>> release(Session session, PreparationId preparation) {
        released.add(preparation);
        return delegate.release(session, preparation);
    }

    @Override
    public CompletionStage<Result<Unit>> releaseExport(Session session, UUID lease) {
        return delegate.releaseExport(session, lease);
    }
}

package org.panelweft.editor.support;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.ImportImage;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.PageEdit;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Swap;
import org.panelweft.api.Write;

/**
 * Wraps a real command service and holds the response of selected save calls.
 * Used for "save at sequence 8, type sequence 9 while waiting" (T34) without
 * pretending the public fixture supports delayed save responses.
 */
public final class DelayedSaveDouble implements AssetCommandService {
    private final AssetCommandService delegate;
    public final List<Write> writes = new ArrayList<>();
    public final List<AssetEdit> edits = new ArrayList<>();
    private final Deque<Pending> held = new ArrayDeque<>();
    private boolean holdNext;

    private static final class Pending {
        final Write write;
        final AssetEdit edit;
        final CompletableFuture<Result<Receipt>> answer = new CompletableFuture<>();

        Pending(Write write, AssetEdit edit) {
            this.write = write;
            this.edit = edit;
        }
    }

    public DelayedSaveDouble(AssetCommandService delegate) {
        this.delegate = delegate;
    }

    public void holdNextSave() {
        holdNext = true;
    }

    public int heldCount() {
        return held.size();
    }

    public boolean hasHeld() {
        return !held.isEmpty();
    }

    /** Releases the oldest held save: it now reaches the delegate and completes when the delegate answers. */
    public void releaseNext() {
        Pending pending = held.poll();
        if (pending == null) throw new IllegalStateException("no held save");
        delegate.save(pending.write, pending.edit).whenComplete((result, error) -> {
            if (error != null || result == null) pending.answer.completeExceptionally(error);
            else pending.answer.complete(result);
        });
    }

    @Override
    public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) {
        writes.add(write);
        edits.add(edit);
        if (holdNext) {
            holdNext = false;
            var pending = new Pending(write, edit);
            held.add(pending);
            return pending.answer;
        }
        return delegate.save(write, edit);
    }

    @Override
    public CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) {
        return delegate.importImage(write, image);
    }

    @Override
    public CompletionStage<Result<Receipt>> savePage(Write write, PageEdit page) {
        return delegate.savePage(write, page);
    }

    @Override
    public CompletionStage<Result<Receipt>> replaceSlots(Write write, Swap change) {
        return delegate.replaceSlots(write, change);
    }

    @Override
    public CompletionStage<Result<Lookup>> receipt(Query query, OpKey original) {
        return delegate.receipt(query, original);
    }
}

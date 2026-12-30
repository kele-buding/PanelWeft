package org.panelweft.editor.support;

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
 * Runs the real save (so the server-side write commits) and then fails the returned future
 * exceptionally, simulating a wait interruption after the command may have committed.
 */
public final class ExceptionalSaveCommands implements AssetCommandService {
    private final AssetCommandService delegate;
    public boolean failNextSave;
    public int saveCalls;

    public ExceptionalSaveCommands(AssetCommandService delegate) {
        this.delegate = delegate;
    }

    @Override
    public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) {
        saveCalls++;
        CompletionStage<Result<Receipt>> real = delegate.save(write, edit);
        if (!failNextSave) return real;
        failNextSave = false;
        return real.thenCompose(ignored -> CompletableFuture.failedFuture(new RuntimeException("connection reset")));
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

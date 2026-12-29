package org.panelweft.editor.support;

import java.nio.file.Path;
import java.util.ArrayList;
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

/** Records import/save writes while delegating to the shared fixture commands. */
public final class CapturingCommands implements AssetCommandService {
    private final AssetCommandService delegate;
    public final List<Write> importWrites = new ArrayList<>();
    public final List<ImportImage> images = new ArrayList<>();
    public final List<Write> saveWrites = new ArrayList<>();
    public final List<AssetEdit> edits = new ArrayList<>();

    public CapturingCommands(AssetCommandService delegate) {
        this.delegate = delegate;
    }

    @Override
    public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) {
        saveWrites.add(write);
        edits.add(edit);
        return delegate.save(write, edit);
    }

    @Override
    public CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) {
        importWrites.add(write);
        images.add(image);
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

package org.panelweft.core;

import org.panelweft.api.*;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

import static java.util.concurrent.CompletableFuture.completedFuture;

/** Project-scoped asset and version services. No repository work runs on the calling view thread. */
public final class AssetOperations implements AssetCommandService, AssetQueryService, VersionService,
        DependencyService {
    private final WriteCoordinator writes;

    public AssetOperations(WriteCoordinator writes) {
        this.writes = writes;
    }

    static List<String> schema() {
        return AssetSchema.statements();
    }

    static void verify() {
        AssetSchema.verify();
    }

    @Override
    public CompletionStage<Result<Batch<Summary>>> search(Window window, Filter filter) {
        return writes.read(window.query(), () -> AssetRepository.search(window, filter));
    }

    @Override
    public CompletionStage<Result<Summary>> summary(Query query, AssetId asset) {
        return writes.read(query, () -> AssetRepository.summary(asset));
    }

    @Override
    public CompletionStage<Result<Detail>> detail(Query query, Ref exact) {
        return writes.read(query, () -> AssetRepository.detail(exact));
    }

    @Override
    public CompletionStage<Result<Batch<VersionInfo>>> versions(Window window, AssetId asset, Purpose purpose) {
        return writes.read(window.query(), () -> AssetRepository.versions(window, asset, purpose));
    }

    @Override
    public CompletionStage<Result<Batch<HistoryEntry>>> history(Window window, AssetId asset) {
        return writes.read(window.query(), () -> AssetRepository.history(window, asset));
    }

    @Override
    public CompletionStage<Result<Diff>> compare(Query query, Ref left, Ref right) {
        return writes.read(query, () -> AssetRepository.compare(left, right));
    }

    @Override
    public CompletionStage<Result<Usage>> usage(Query query, AssetId asset) {
        return writes.read(query, () -> AssetRepository.usage(asset));
    }

    @Override
    public CompletionStage<Result<Lookup>> receipt(Query query, OpKey original) {
        return writes.receipt(query, original);
    }

    @Override
    public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) {
        var asset = edit.base() == null ? null : edit.base().asset();
        return writes.execute(write, Action.SAVE_ASSET, asset, edit, op -> VersionWriter.save(op, write, edit));
    }

    @Override
    public CompletionStage<Result<Receipt>> switchTo(Write write, Ref current, Ref target) {
        return writes.execute(write, Action.SWITCH_VERSION, current.asset(), List.of(current, target),
                op -> VersionWriter.changeVersion(op, write, current, target, null));
    }

    @Override
    public CompletionStage<Result<Receipt>> restore(Write write, Ref current, Ref source, long linkRevision) {
        return writes.execute(write, Action.RESTORE_VERSION, current.asset(), List.of(current, source, linkRevision),
                op -> VersionWriter.changeVersion(op, write, current, source, linkRevision));
    }

    @Override
    public CompletionStage<Result<Receipt>> setActive(Write write, Ref current, boolean expected,
                                                       boolean active, long usageRevision) {
        return writes.execute(write, Action.SET_ACTIVE, current.asset(),
                List.of(current, expected, active, usageRevision),
                op -> VersionWriter.setActive(op, write, current, expected, active, usageRevision));
    }

    // Later-stage services must fail explicitly until their storage and transaction preconditions exist.
    private static <T> CompletionStage<Result<T>> unavailable() {
        return completedFuture(Results.fail(Code.STATE_CONFLICT));
    }

    @Override public CompletionStage<Result<Receipt>> importImage(Write w, ImportImage image) {
        return unavailable();
    }
    @Override public CompletionStage<Result<Receipt>> savePage(Write w, PageEdit page) {
        return unavailable();
    }
    @Override public CompletionStage<Result<Receipt>> replaceSlots(Write w, Swap change) {
        return unavailable();
    }
    @Override public CompletionStage<Result<ExportSnapshot>> freezeExport(Query q, PageRange range) {
        return unavailable();
    }
    @Override public CompletionStage<Result<Batch<Trace>>> trace(Window w, Ref start, Direction direction) {
        return unavailable();
    }
    @Override public CompletionStage<Result<Batch<Impact>>> impacts(Window w, Ref output) {
        return unavailable();
    }
    @Override public CompletionStage<Result<Batch<Trace>>> paths(Window w, UUID issue) {
        return unavailable();
    }
    @Override public CompletionStage<Result<Receipt>> correct(Write w, Ref output, long revision,
                                                               List<Link> verified, String reason) {
        return unavailable();
    }
    @Override public CompletionStage<Result<Receipt>> review(Write w, Decision decision) {
        return unavailable();
    }
    @Override public CompletionStage<Result<Receipt>> recheck(Write w, UUID issue, long revision) {
        return unavailable();
    }
}

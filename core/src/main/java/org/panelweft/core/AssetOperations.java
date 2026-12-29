package org.panelweft.core;

import org.panelweft.api.*;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;


/** Project-scoped asset and version services. No repository work runs on the calling view thread. */
public final class AssetOperations implements AssetCommandService, AssetQueryService, VersionService,
        DependencyService {
    private final WriteCoordinator writes;
    private final DependencyOperations dependencies;
    private final PageOperations pages;
    private final ResourceOperations resources;

    public AssetOperations(WriteCoordinator writes) {
        this(writes, null);
    }

    public AssetOperations(WriteCoordinator writes, ResourceOperations resources) {
        this.writes = writes;
        this.resources = resources;
        this.dependencies = new DependencyOperations(writes);
        this.pages = new PageOperations(writes, resources);
    }

    /** Internal display projection for the core workbench. Never loads an asset body. */
    public record Caption(Ref ref, Kind kind, String name, long number, boolean current, boolean active) {}

    public CompletionStage<Result<java.util.Map<Ref, Caption>>> captions(Query query, java.util.Set<Ref> exact) {
        var requested = java.util.Set.copyOf(exact);
        return writes.read(query, () -> Results.ok(AssetRepository.captions(requested)));
    }

    static List<String> schema() {
        return AssetSchema.statements();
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
        return writes.read(query, () -> AssetRepository.detail(exact)).thenApply(result -> {
            if (resources != null && result.status() == Status.FAILED && result.problem().code() == Code.PERSISTENCE_ERROR) {
                resources.verifyContent(query.session(), exact);
                return new Result<Detail>(Status.FAILED, null, new Problem(Code.PERSISTENCE_ERROR,
                        "无法读取此版本内容，已安排复核", exact.version().value().toString(),
                        result.problem().diagnostic(), List.of(exact), List.of(), List.of(), List.of(), null));
            }
            return result;
        });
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
        return dependencies.usage(query, asset);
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

    @Override public CompletionStage<Result<Receipt>> importImage(Write w, ImportImage image) {
        return writes.execute(w, Action.IMPORT_IMAGE, null, image, op -> VersionWriter.importImage(op, w, image));
    }
    @Override public CompletionStage<Result<Receipt>> savePage(Write w, PageEdit page) {
        return pages.save(w, page);
    }
    @Override public CompletionStage<Result<Receipt>> replaceSlots(Write w, Swap change) {
        return pages.replace(w, change);
    }
    @Override public CompletionStage<Result<ExportSnapshot>> freezeExport(Query q, PageRange range) {
        return pages.freeze(q, range);
    }
    @Override public CompletionStage<Result<Batch<Trace>>> trace(Window w, Ref start, Direction direction) {
        return dependencies.trace(w, start, direction);
    }
    @Override public CompletionStage<Result<Batch<Impact>>> impacts(Window w, Ref output) {
        return dependencies.impacts(w, output);
    }
    @Override public CompletionStage<Result<Batch<Trace>>> paths(Window w, UUID issue) {
        return dependencies.paths(w, issue);
    }
    @Override public CompletionStage<Result<Receipt>> correct(Write w, Ref output, long revision,
                                                               List<Link> verified, String reason) {
        return dependencies.correct(w, output, revision, verified, reason);
    }
    @Override public CompletionStage<Result<Receipt>> review(Write w, Decision decision) {
        return dependencies.review(w, decision);
    }
    @Override public CompletionStage<Result<Receipt>> recheck(Write w, UUID issue, long revision) {
        return dependencies.recheck(w, issue, revision);
    }
}

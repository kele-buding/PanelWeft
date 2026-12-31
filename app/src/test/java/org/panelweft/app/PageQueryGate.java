package org.panelweft.app;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;

import org.panelweft.api.*;

/** Delay delivery of one real detail query, without blocking a project worker or emulating its result. */
final class PageQueryGate implements AssetQueryService {
    private final AssetQueryService service;
    private final Predicate<Ref> match;
    private final CompletableFuture<Void> gate = new CompletableFuture<>();
    final CompletableFuture<Ref> received = new CompletableFuture<>();

    PageQueryGate(AssetQueryService service, Predicate<Ref> match) {
        this.service = service;
        this.match = match;
    }

    void release() { gate.complete(null); }
    void interruptDelivery() { gate.completeExceptionally(new IllegalStateException("Detail delivery lost")); }

    @Override public CompletionStage<Result<Detail>> detail(Query q, Ref exact) {
        return service.detail(q, exact).thenCompose(result -> {
            if (match.test(exact) && received.complete(exact)) return gate.thenApply(ignored -> result);
            return CompletableFuture.completedFuture(result);
        });
    }

    @Override public CompletionStage<Result<Batch<Summary>>> search(Window w, Filter f) { return service.search(w, f); }
    @Override public CompletionStage<Result<Summary>> summary(Query q, AssetId a) { return service.summary(q, a); }
    @Override public CompletionStage<Result<Batch<VersionInfo>>> versions(Window w, AssetId a, Purpose p) {
        return service.versions(w, a, p);
    }
    @Override public CompletionStage<Result<ExportSnapshot>> freezeExport(Query q, PageRange r) {
        return service.freezeExport(q, r);
    }
}

package org.panelweft.app;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.panelweft.api.*;
import org.panelweft.core.Results;
import org.panelweft.ui.LatestRequest;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;

/** One diagnostic per impact tab. Only the message is replaceable. The lease return is unconditional. */
final class ExportPreflight {
    static final Set<Topic> CHANGES = Set.of(Topic.VERSION_CREATED, Topic.CURRENT_CHANGED,
            Topic.ASSET_STATE_CHANGED, Topic.LINKS_CHANGED, Topic.ISSUES_CHANGED, Topic.ORDER_CHANGED);
    record Basis(long data, long order) {}
    record Report(long revision, int pages, boolean sample) {}

    private final Session session;
    private final LatestRequest latest;
    private final Function<Query, CompletionStage<Result<Basis>>> basis;
    private final Function<Query, CompletionStage<Result<ExportSnapshot>>> freeze;
    private final BiFunction<Session, UUID, CompletionStage<Result<Unit>>> release;
    private CompletableFuture<Void> drained = completedFuture(null);
    private boolean pending;
    private boolean observation;
    private long verified = -1;
    private long latestBatch = -1;

    ExportPreflight(ProjectRuntime runtime, Session session, Executor ui) {
        this(session, runtime::session, ui, q -> basis(runtime, q),
                q -> runtime.queries().freezeExport(q, new PageRange(null, null)), runtime.resources()::releaseExport);
    }

    ExportPreflight(Session session, Supplier<Optional<Session>> current, Executor ui,
                    Function<Query, CompletionStage<Result<Basis>>> basis,
                    Function<Query, CompletionStage<Result<ExportSnapshot>>> freeze,
                    BiFunction<Session, UUID, CompletionStage<Result<Unit>>> release) {
        this.session = session;
        this.latest = new LatestRequest(current, ui);
        this.basis = basis;
        this.freeze = freeze;
        this.release = release;
    }

    // Core's asset batches and impact batches share data_rev. A pure page reorder advances only page_rev.
    private static CompletionStage<Result<Basis>> basis(ProjectRuntime runtime, Query query) {
        var assets = runtime.queries().search(new Window(query, 0, 1, null),
                new Filter(Kind.PAGE, null, Purpose.MANAGE, true));
        var order = runtime.structures().order(new Query(query.session(), UUID.randomUUID()), OrderKind.PAGES);
        return assets.thenCombine(order, (rows, pages) -> {
            if (rows.status() != Status.OK) return fail(rows.problem().code());
            if (pages.status() != Status.OK) return fail(pages.problem().code());
            if (!query.equals(rows.value().query())) return fail(Code.STALE_QUERY);
            return ok(new Basis(rows.value().revision(), pages.value().revision()));
        });
    }

    boolean pending() { return pending; }
    CompletionStage<Void> drained() { return drained.minimalCompletionStage(); }

    void clear() {
        latest.invalidate();
        pending = observation = false;
        verified = -1;
    }

    /** Called on the UI thread. A resource check can itself publish BROKEN before returning its page/slot. */
    boolean changed(Event event) {
        if (!session.equals(event.session()) || !CHANGES.contains(event.topic())) return false;
        if (pending && event.topic() == Topic.ISSUES_CHANGED && event.cause() == null) {
            observation = true;
            return false;
        }
        if (!pending && verified < 0) return false;
        clear();
        return true;
    }

    boolean newerBatch(long revision) {
        latestBatch = Math.max(latestBatch, revision);
        if (verified < 0 || revision <= verified) return false;
        clear();
        return true;
    }

    void start(Consumer<Result<Report>> show) {
        clear();
        pending = true;
        var request = latest.start(session);
        var result = completedFuture(new Query(session, UUID.randomUUID())).thenCompose(basis).thenCompose(before -> {
            if (!latest.accepts(request)) return completedFuture(Results.<Report>fail(Code.CANCELLED));
            if (before.status() != Status.OK) return completedFuture(Results.<Report>fail(before.problem().code()));
            return freeze.apply(request).thenCompose(reply -> finish(request, before.value(), reply));
        }).exceptionally(Results::storageFailure);
        drained = CompletableFuture.allOf(drained, result);
        result.thenAccept(reply -> latest.deliver(request, reply, answer -> {
            pending = false;
            if (answer.status() == Status.OK && (observation || latestBatch > answer.value().revision())) {
                answer = fail(Code.STALE_QUERY);
            }
            if (answer.status() == Status.OK) verified = answer.value().revision();
            show.accept(answer);
        }, ignored -> {}));
    }

    private CompletionStage<Result<Report>> finish(Query request, Basis before, Result<ExportSnapshot> reply) {
        if (reply.status() != Status.OK) return completedFuture(new Result<>(reply.status(), null, reply.problem()));
        var snapshot = reply.value();
        // Never gate release on visibility, tab lifetime, current session or a newer request.
        return returnLease(snapshot.lease()).thenCompose(released -> {
            if (released.status() != Status.OK) return completedFuture(fail(released.problem().code()));
            if (!latest.accepts(request) || !session.equals(snapshot.session())
                    || before.order() != snapshot.orderRevision()) return completedFuture(fail(Code.STALE_QUERY));
            return basis.apply(new Query(session, UUID.randomUUID())).thenApply(after -> {
                if (after.status() != Status.OK) return fail(after.problem().code());
                if (!before.equals(after.value())) return fail(Code.STALE_QUERY);
                return ok(new Report(before.data(), snapshot.pages().size(), snapshot.sampleRequired()));
            });
        });
    }

    // PI-05 release is idempotent. Retry a busy writer or an uncertain reply once, always with the same lease.
    private CompletionStage<Result<Unit>> returnLease(UUID lease) {
        return attempt(lease).thenCompose(reply -> {
            if (reply.status() == Status.OK) return completedFuture(reply);
            return switch (reply.problem().code()) {
                case RESOURCE_BUSY, PERSISTENCE_ERROR, PENDING -> attempt(lease);
                default -> completedFuture(reply);
            };
        });
    }

    private CompletionStage<Result<Unit>> attempt(UUID lease) {
        return completedFuture(lease).thenCompose(id -> release.apply(session, id)).exceptionally(Results::storageFailure);
    }
}

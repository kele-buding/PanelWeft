package org.panelweft.editor.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Batch;
import org.panelweft.api.Code;
import org.panelweft.api.Filter;
import org.panelweft.api.Problem;
import org.panelweft.api.Query;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Summary;
import org.panelweft.api.Window;
import org.panelweft.editor.model.AssetListState;
import org.panelweft.editor.model.LoadPhase;
import org.panelweft.editor.runtime.UiScheduler;

/**
 * Paged asset search state machine. Each condition change starts a new Query request and
 * generation; later pages reuse the same request, filter and revision. Stale callbacks are
 * dropped; a stale revision restarts from offset 0; failures keep the verified old page.
 */
public final class AssetSearchModel {
    public static final int DEFAULT_LIMIT = 50;

    private final Session session;
    private final AssetQueryService queries;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;
    private final int limit;

    private Filter filter;
    private Query currentQuery;
    private long revision;
    private Integer nextOffset;
    private List<Summary> items = List.of();
    private LoadPhase phase = LoadPhase.IDLE;
    private Problem problem;
    private Problem moreProblem;
    private boolean loadingMore;
    private int generation;
    private boolean closed;

    public AssetSearchModel(Session session, AssetQueryService queries, UiScheduler ui,
                            BooleanSupplier alive, Runnable listener) {
        this(session, queries, ui, alive, listener, DEFAULT_LIMIT);
    }

    public AssetSearchModel(Session session, AssetQueryService queries, UiScheduler ui,
                            BooleanSupplier alive, Runnable listener, int limit) {
        this.session = Objects.requireNonNull(session, "session");
        this.queries = Objects.requireNonNull(queries, "queries");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
        if (limit <= 0) throw new IllegalArgumentException("limit must be positive");
        this.limit = limit;
    }

    public AssetListState state() {
        return new AssetListState(session, filter, phase, items, revision, nextOffset, problem,
                moreProblem, loadingMore, generation);
    }

    public Session session() { return session; }
    public Filter filter() { return filter; }
    public List<Summary> items() { return items; }
    public LoadPhase phase() { return phase; }
    public Problem problem() { return problem; }
    public Problem moreProblem() { return moreProblem; }
    public boolean loadingMore() { return loadingMore; }
    public Integer nextOffset() { return nextOffset; }
    public long revision() { return revision; }
    public int limit() { return limit; }
    public boolean closed() { return closed; }
    public int generation() { return generation; }
    public Query currentQuery() { return currentQuery; }

    private void changed() {
        if (!closed) listener.run();
    }

    private boolean live(int expected) {
        return !closed && alive.getAsBoolean() && expected == generation;
    }

    public void reload(Filter nextFilter) {
        if (closed) return;
        this.filter = nextFilter == null
                ? new Filter(null, null, org.panelweft.api.Purpose.MANAGE, false) : nextFilter;
        var query = new Query(session, UUID.randomUUID());
        int expected = ++generation;
        currentQuery = query;
        boolean hadItems = !items.isEmpty();
        phase = LoadPhase.LOADING;
        problem = null;
        moreProblem = null;
        loadingMore = false;
        if (!hadItems) {
            items = List.of();
            nextOffset = null;
        }
        changed();
        CompletionStage<Result<Batch<Summary>>> stage = queries.search(
                new Window(query, 0, limit, null), this.filter);
        EditorResults.guard(stage).whenComplete((result, error) -> ui.run(() -> {
            if (!live(expected)) return;
            if (result.status() == Status.OK) {
                Batch<Summary> batch = result.value();
                if (!query.equals(batch.query())) return;
                revision = batch.revision();
                nextOffset = batch.nextOffset();
                items = dedupe(batch.items());
                phase = items.isEmpty() ? LoadPhase.EMPTY : LoadPhase.LOADED;
                problem = null;
            } else if (result.status() == Status.FAILED && result.problem().code() == Code.STALE_QUERY) {
                reload(this.filter);
                return;
            } else {
                phase = LoadPhase.FAILED;
                problem = result.problem();
                // Verified old items are kept; they are not replaced with an empty list.
            }
            changed();
        }));
    }

    public void loadMore() {
        if (closed || loadingMore || nextOffset == null || phase != LoadPhase.LOADED || currentQuery == null) return;
        final int expected = generation;
        final Query query = currentQuery;
        final Filter currentFilter = filter;
        final long expectedRevision = revision;
        final int offset = nextOffset;
        loadingMore = true;
        moreProblem = null;
        changed();
        CompletionStage<Result<Batch<Summary>>> stage = queries.search(
                new Window(query, offset, limit, expectedRevision), currentFilter);
        EditorResults.guard(stage).whenComplete((result, error) -> ui.run(() -> {
            if (!live(expected)) return;
            loadingMore = false;
            if (result.status() == Status.OK) {
                Batch<Summary> batch = result.value();
                if (!query.equals(batch.query())) {
                    changed();
                    return;
                }
                if (batch.revision() != expectedRevision) {
                    reload(currentFilter);
                    return;
                }
                items = dedupe(concat(items, batch.items()));
                nextOffset = batch.nextOffset();
                phase = items.isEmpty() ? LoadPhase.EMPTY : LoadPhase.LOADED;
            } else if (result.status() == Status.FAILED && result.problem().code() == Code.STALE_QUERY) {
                reload(currentFilter);
                return;
            } else {
                moreProblem = result.problem();
            }
            changed();
        }));
    }

    /** Clears the list and invalidates any in-flight callback without closing the model. */
    public void clear() {
        if (closed) return;
        generation++;
        filter = null;
        currentQuery = null;
        revision = 0;
        nextOffset = null;
        items = List.of();
        phase = LoadPhase.IDLE;
        problem = null;
        moreProblem = null;
        loadingMore = false;
        changed();
    }

    /** Invalidates all pending callbacks; no further writes or UI notifications happen. */
    public void close() {
        closed = true;
        generation++;
    }

    private static List<Summary> concat(List<Summary> first, List<Summary> second) {
        var all = new ArrayList<Summary>(first.size() + second.size());
        all.addAll(first);
        all.addAll(second);
        return all;
    }

    public static List<Summary> dedupe(List<Summary> rows) {
        Map<AssetId, Summary> unique = new LinkedHashMap<>();
        for (Summary row : rows) {
            if (row != null) unique.putIfAbsent(row.id(), row);
        }
        return List.copyOf(unique.values());
    }
}

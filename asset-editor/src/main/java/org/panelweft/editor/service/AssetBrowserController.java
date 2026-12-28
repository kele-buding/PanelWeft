package org.panelweft.editor.service;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Batch;
import org.panelweft.api.Detail;
import org.panelweft.api.Filter;
import org.panelweft.api.Kind;
import org.panelweft.api.Problem;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Summary;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Window;
import org.panelweft.editor.model.AssetDetailState;
import org.panelweft.editor.model.LoadPhase;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;

/**
 * Asset library controller: paged search plus exact-version detail and version history.
 * Detail reads are guarded by a generation token; a late response never overwrites a newer selection.
 */
public final class AssetBrowserController implements AutoCloseable {
    private final Session session;
    private final AssetQueryService queries;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;
    private final AssetSearchModel search;
    private final RequestToken detailToken = new RequestToken();
    private final int pageLimit;

    private AssetDetailState detail = new AssetDetailState(null, null, null, List.of(), LoadPhase.IDLE, null);
    private Problem versionsProblem;
    private AssetId versionsAsset;
    private Purpose versionsPurpose;
    private Integer versionsNextOffset;
    private long versionsRevision;
    private boolean closed;

    public AssetBrowserController(Session session, AssetQueryService queries, UiScheduler ui,
                                  BooleanSupplier alive, Runnable listener) {
        this(session, queries, ui, alive, listener, AssetSearchModel.DEFAULT_LIMIT);
    }

    public AssetBrowserController(Session session, AssetQueryService queries, UiScheduler ui,
                                  BooleanSupplier alive, Runnable listener, int pageLimit) {
        this.session = Objects.requireNonNull(session, "session");
        this.queries = Objects.requireNonNull(queries, "queries");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
        if (pageLimit <= 0) throw new IllegalArgumentException("pageLimit must be positive");
        this.pageLimit = pageLimit;
        this.search = new AssetSearchModel(session, queries, ui, this.alive, this::changed, pageLimit);
    }

    public static Filter filter(Kind kind, String fragment, Purpose purpose, boolean includeDisabled) {
        String text = fragment == null ? "" : fragment.strip();
        return new Filter(kind, text.isEmpty() ? null : text, purpose, includeDisabled);
    }

    public Session session() { return session; }
    public AssetSearchModel search() { return search; }
    public AssetDetailState detail() { return detail; }
    public List<VersionInfo> versions() { return detail.versions(); }
    public Problem versionsProblem() { return versionsProblem; }
    public AssetId versionsAsset() { return versionsAsset; }
    public Purpose versionsPurpose() { return versionsPurpose; }
    public Integer versionsNextOffset() { return versionsNextOffset; }
    public long versionsRevision() { return versionsRevision; }
    public boolean closed() { return closed; }
    public int pageLimit() { return pageLimit; }

    private void changed() {
        if (!closed) listener.run();
    }

    private boolean live(long token) {
        return !closed && alive.getAsBoolean() && detailToken.accepts(token);
    }

    public void reload(Filter filter) {
        if (closed) return;
        search.reload(filter);
    }

    public void loadMore() {
        if (!closed) search.loadMore();
    }

    public void clearSearch() {
        if (!closed) search.clear();
    }

    /** Selects an asset by identity and reads its current summary then exact detail. */
    public void select(AssetId assetId) {
        if (closed || assetId == null) return;
        long token = detailToken.next();
        detail = new AssetDetailState(assetId, null, null, List.of(), LoadPhase.LOADING, null);
        versionsProblem = null;
        versionsAsset = null;
        versionsNextOffset = null;
        changed();
        CompletionStage<Result<Summary>> stage = queries.summary(new Query(session, UUID.randomUUID()), assetId);
        EditorResults.guard(stage).whenComplete((summary, error) -> ui.run(() -> {
            if (!live(token)) return;
            if (summary.status() != Status.OK) {
                detail = new AssetDetailState(assetId, null, null, List.of(), LoadPhase.FAILED, summary.problem());
                changed();
                return;
            }
            Ref current = summary.value().current();
            readDetail(token, assetId, current, summary.value());
        }));
    }

    private void readDetail(long token, AssetId assetId, Ref shownRef, Summary summary) {
        CompletionStage<Result<Detail>> stage = queries.detail(new Query(session, UUID.randomUUID()), shownRef);
        EditorResults.guard(stage).whenComplete((result, error) -> ui.run(() -> {
            if (!live(token)) return;
            if (result.status() == Status.OK) {
                detail = new AssetDetailState(assetId, shownRef, result.value(), List.of(), LoadPhase.LOADED, null);
            } else {
                detail = new AssetDetailState(assetId, shownRef, null, List.of(), LoadPhase.FAILED, result.problem());
            }
            changed();
        }));
    }

    /** Pins an exact historical ref for read-only display; never substitutes the current version. */
    public void pin(Ref exact) {
        if (closed || exact == null) return;
        long token = detailToken.next();
        detail = new AssetDetailState(exact.asset(), exact, null, List.of(), LoadPhase.LOADING, null);
        changed();
        CompletionStage<Result<Detail>> stage = queries.detail(new Query(session, UUID.randomUUID()), exact);
        EditorResults.guard(stage).whenComplete((result, error) -> ui.run(() -> {
            if (!live(token)) return;
            if (result.status() == Status.OK) {
                detail = new AssetDetailState(exact.asset(), exact, result.value(), List.of(), LoadPhase.LOADED, null);
            } else {
                detail = new AssetDetailState(exact.asset(), exact, null, List.of(), LoadPhase.FAILED, result.problem());
            }
            changed();
        }));
    }

    public void refreshDetail() {
        if (closed) return;
        if (detail.shownRef() != null && detail.detail() != null
                && !detail.detail().info().ref().equals(detail.detail().info().current())) {
            pin(detail.shownRef());
        } else if (detail.asset() != null) {
            select(detail.asset());
        }
    }

    /** Loads the first page of the version history for the selected asset. */
    public void loadVersions(AssetId asset, Purpose purpose) {
        if (closed || asset == null || purpose == null) return;
        long token = detailToken.next();
        versionsAsset = asset;
        versionsPurpose = purpose;
        versionsProblem = null;
        versionsNextOffset = null;
        changed();
        CompletionStage<Result<Batch<VersionInfo>>> stage = queries.versions(
                new Window(new Query(session, UUID.randomUUID()), 0, pageLimit, null), asset, purpose);
        EditorResults.guard(stage).whenComplete((result, error) -> ui.run(() -> {
            if (!live(token)) return;
            if (result.status() == Status.OK) {
                Batch<VersionInfo> batch = result.value();
                versionsRevision = batch.revision();
                versionsNextOffset = batch.nextOffset();
                detail = new AssetDetailState(detail.asset(), detail.shownRef(), detail.detail(),
                        batch.items(), detail.phase(), detail.problem());
                versionsProblem = null;
            } else {
                versionsProblem = result.problem();
            }
            changed();
        }));
    }

    public void loadMoreVersions() {
        if (closed || versionsAsset == null || versionsNextOffset == null || versionsPurpose == null) return;
        long token = detailToken.next();
        AssetId asset = versionsAsset;
        Purpose purpose = versionsPurpose;
        int offset = versionsNextOffset;
        long expectedRevision = versionsRevision;
        CompletionStage<Result<Batch<VersionInfo>>> stage = queries.versions(
                new Window(new Query(session, UUID.randomUUID()), offset, pageLimit, expectedRevision),
                asset, purpose);
        EditorResults.guard(stage).whenComplete((result, error) -> ui.run(() -> {
            if (!live(token)) return;
            if (result.status() == Status.OK) {
                Batch<VersionInfo> batch = result.value();
                if (batch.revision() != expectedRevision) {
                    loadVersions(asset, purpose);
                    return;
                }
                var merged = new java.util.ArrayList<VersionInfo>(detail.versions());
                merged.addAll(batch.items());
                versionsNextOffset = batch.nextOffset();
                detail = new AssetDetailState(detail.asset(), detail.shownRef(), detail.detail(),
                        merged, detail.phase(), detail.problem());
                versionsProblem = null;
            } else {
                versionsProblem = result.problem();
            }
            changed();
        }));
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        detailToken.invalidate();
        search.close();
    }
}

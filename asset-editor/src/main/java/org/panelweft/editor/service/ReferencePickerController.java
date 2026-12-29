package org.panelweft.editor.service;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Batch;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.Filter;
import org.panelweft.api.ImageContent;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.Kind;
import org.panelweft.api.Problem;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Summary;
import org.panelweft.api.Use;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Window;
import org.panelweft.editor.model.LoadPhase;
import org.panelweft.editor.model.PreviewState;
import org.panelweft.editor.runtime.PreviewLoader;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;

/**
 * A-S2-04 exact-version picker (shared by settings reference images now and script/shot
 * references later). Versions are read with Purpose.SELECT; image/frame versions are
 * verified through detail(ref) and a controlled PreviewLoader.acquire preview before
 * confirm() can return the exact Ref. Current versions are never substituted for a
 * missing historical choice.
 */
public final class ReferencePickerController implements AutoCloseable {
    public static final int VERSION_LIMIT = 50;

    private final Session session;
    private final AssetQueryService queries;
    private final StructureService structures;
    private final PreviewLoader previews;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;
    private final AssetSearchModel search;
    private final RequestToken versionsToken = new RequestToken();
    private final RequestToken selectToken = new RequestToken();

    private Set<Kind> allowedKinds = Set.of();
    private Use use;
    private AssetId selectedAsset;
    private Summary selectedSummary;
    private List<VersionInfo> versions = List.of();
    private Query versionsQuery;
    private long versionsRevision;
    private Integer versionsNextOffset;
    private boolean versionsLoading;
    private boolean loadingMoreVersions;
    private Problem versionsProblem;
    private VersionInfo selectedVersion;
    private Ref selectedRef;
    private Detail selectedDetail;
    private PreviewLoader.Request previewRequest;
    private PreviewState previewState;
    private ImageInfo selectedImageInfo;
    private boolean verifying;
    private boolean verified;
    private Problem confirmProblem;
    private boolean started;
    private boolean closed;

    public ReferencePickerController(Session session, AssetQueryService queries, StructureService structures,
                                     PreviewLoader previews, UiScheduler ui, BooleanSupplier alive,
                                     Runnable listener) {
        this.session = Objects.requireNonNull(session, "session");
        this.queries = Objects.requireNonNull(queries, "queries");
        this.structures = structures;
        this.previews = Objects.requireNonNull(previews, "previews");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
        this.search = new AssetSearchModel(session, queries, ui, this.alive, this::changed, 50);
    }

    public Session session() { return session; }
    public Set<Kind> allowedKinds() { return allowedKinds; }
    public Use use() { return use; }
    public AssetSearchModel searchModel() { return search; }
    public LoadPhase searchPhase() { return search.phase(); }
    public Problem searchProblem() { return search.problem(); }
    public List<Summary> assets() { return search.items(); }
    public Integer nextAssetOffset() { return search.nextOffset(); }
    public boolean loadingMoreAssets() { return search.loadingMore(); }
    public AssetId selectedAsset() { return selectedAsset; }
    public Summary selectedSummary() { return selectedSummary; }
    public List<VersionInfo> versions() { return versions; }
    public boolean versionsLoading() { return versionsLoading; }
    public boolean loadingMoreVersions() { return loadingMoreVersions; }
    public Problem versionsProblem() { return versionsProblem; }
    public Integer nextVersionOffset() { return versionsNextOffset; }
    public VersionInfo selectedVersion() { return selectedVersion; }
    public Ref selectedRef() { return selectedRef; }
    public Detail selectedDetail() { return selectedDetail; }
    public PreviewState previewState() { return previewState; }
    public ImageInfo selectedImageInfo() { return selectedImageInfo; }
    public boolean verifying() { return verifying; }
    public boolean verified() { return verified; }
    public Problem confirmProblem() { return confirmProblem; }
    public boolean started() { return started; }
    public boolean closed() { return closed; }

    public boolean canConfirm() {
        return !closed && verified && !verifying && confirmProblem == null && selectedRef != null;
    }

    private void changed() {
        if (!closed) listener.run();
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
    }

    /** Starts the picker for a set of allowed asset kinds and one reference use. */
    public Result<org.panelweft.api.Unit> start(Set<Kind> kinds, Use use) {
        if (closed) return EditorResults.failed(Code.SESSION_INVALID, "选择器已关闭");
        if (kinds == null || kinds.isEmpty()) return EditorResults.failed(Code.INVALID_ARGUMENT, "缺少允许的类型");
        if (use == null) return EditorResults.failed(Code.INVALID_ARGUMENT, "缺少引用用途");
        this.allowedKinds = Set.copyOf(kinds);
        this.use = use;
        this.started = true;
        clearSelection();
        search.reload(filter(null));
        changed();
        return EditorResults.ok(org.panelweft.api.Unit.DONE);
    }

    private Filter filter(String fragment) {
        Kind single = allowedKinds.size() == 1 ? allowedKinds.iterator().next() : null;
        return AssetBrowserController.filter(single, fragment, Purpose.SELECT, false);
    }

    public void reload() {
        if (closed || !started) return;
        clearSelection();
        search.reload(filter(null));
        changed();
    }

    public void search(String fragment) {
        if (closed || !started) return;
        clearSelection();
        search.reload(filter(fragment));
        changed();
    }

    public void loadMoreAssets() {
        if (closed || !started) return;
        search.loadMore();
    }

    public void selectAsset(Summary summary) {
        if (!live() || !started || summary == null) return;
        clearSelection();
        selectedAsset = summary.id();
        if (!allowedKinds.contains(summary.kind())) {
            selectedSummary = null;
            versionsProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "该资产类型不可作为此用途引用", "kind");
            changed();
            return;
        }
        selectedSummary = summary;
        loadVersions(summary.id());
        changed();
    }

    /** Convenience overload that reads the summary first (the UI normally passes the summary). */
    public CompletionStage<Result<Summary>> selectAsset(AssetId assetId) {
        if (!live() || !started) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (assetId == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少资产"));
        clearSelection();
        long token = versionsToken.current();
        var answer = new java.util.concurrent.CompletableFuture<Result<Summary>>();
        EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), assetId))
                .whenComplete((summary, error) -> ui.run(() -> {
                    if (!live() || !versionsToken.accepts(token)) {
                        answer.complete(EditorResults.failed(Code.SESSION_INVALID, "选择器已关闭"));
                        return;
                    }
                    if (summary != null && summary.status() == Status.OK) {
                        if (!assetId.equals(summary.value().id())) {
                            answer.complete(EditorResults.failed(Code.STATE_CONFLICT));
                            return;
                        }
                        selectAsset(summary.value());
                    } else {
                        clearSelection();
                        selectedAsset = assetId;
                        versionsProblem = summary == null
                                ? EditorResults.problem(Code.PERSISTENCE_ERROR, "读取资产摘要失败", null)
                                : summary.problem();
                        changed();
                    }
                    answer.complete(summary);
                }));
        return answer;
    }

    private void loadVersions(AssetId assetId) {
        long token = versionsToken.next();
        versions = List.of();
        versionsQuery = null;
        versionsNextOffset = null;
        versionsProblem = null;
        versionsLoading = true;
        loadingMoreVersions = false;
        Query query = new Query(session, UUID.randomUUID());
        versionsQuery = query;
        CompletionStage<Result<Batch<VersionInfo>>> stage =
                queries.versions(new Window(query, 0, VERSION_LIMIT, null), assetId, Purpose.SELECT);
        EditorResults.guard(stage).whenComplete((result, error) -> ui.run(() -> {
            if (!live() || !versionsToken.accepts(token) || !assetId.equals(selectedAsset)) return;
            versionsLoading = false;
            if (result != null && result.status() == Status.OK) {
                Batch<VersionInfo> batch = result.value();
                if (!query.equals(batch.query())) { changed(); return; }
                versions = List.copyOf(batch.items());
                versionsRevision = batch.revision();
                versionsNextOffset = batch.nextOffset();
            } else if (result != null && result.status() == Status.FAILED
                    && result.problem().code() == Code.STALE_QUERY) {
                loadVersions(assetId);
                return;
            } else {
                versionsProblem = result == null
                        ? EditorResults.problem(Code.PERSISTENCE_ERROR, "读取版本列表失败", null)
                        : result.problem();
            }
            changed();
        }));
    }

    public void loadMoreVersions() {
        if (!live() || versionsLoading || loadingMoreVersions || versionsNextOffset == null
                || versionsQuery == null || selectedAsset == null) return;
        final long token = versionsToken.current();
        final AssetId assetId = selectedAsset;
        final Query query = versionsQuery;
        final long revision = versionsRevision;
        final int offset = versionsNextOffset;
        loadingMoreVersions = true;
        versionsProblem = null;
        changed();
        EditorResults.guard(queries.versions(new Window(query, offset, VERSION_LIMIT, revision), assetId, Purpose.SELECT))
                .whenComplete((result, error) -> ui.run(() -> {
                    if (!live() || !versionsToken.accepts(token) || !assetId.equals(selectedAsset)) return;
                    loadingMoreVersions = false;
                    if (result != null && result.status() == Status.OK) {
                        Batch<VersionInfo> batch = result.value();
                        if (!query.equals(batch.query())) { changed(); return; }
                        if (batch.revision() != revision) {
                            loadVersions(assetId);
                            return;
                        }
                        var all = new java.util.ArrayList<>(versions);
                        all.addAll(batch.items());
                        versions = List.copyOf(all);
                        versionsNextOffset = batch.nextOffset();
                    } else if (result != null && result.status() == Status.FAILED
                            && result.problem().code() == Code.STALE_QUERY) {
                        loadVersions(assetId);
                        return;
                    } else {
                        versionsProblem = result == null
                                ? EditorResults.problem(Code.PERSISTENCE_ERROR, "读取更多版本失败", null)
                                : result.problem();
                    }
                    changed();
                }));
    }

    /** Selects one concrete version and verifies kind, availability and image preview. */
    public void selectVersion(VersionInfo version) {
        if (!live() || !started || version == null) return;
        if (selectedAsset == null || !version.ref().asset().equals(selectedAsset)) return;
        cancelPreview();
        long token = selectToken.next();
        selectedVersion = version;
        selectedRef = version.ref();
        selectedDetail = null;
        selectedImageInfo = null;
        previewState = null;
        verifying = true;
        verified = false;
        confirmProblem = null;
        changed();
        if (!version.ability().selectable()) {
            verifying = false;
            confirmProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "该版本不可选", "version");
            changed();
            return;
        }
        if (selectedSummary != null && !allowedKinds.contains(selectedSummary.kind())) {
            verifying = false;
            confirmProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "该资产类型不可作为此用途引用", "kind");
            changed();
            return;
        }
        EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), version.ref()))
                .whenComplete((detail, error) -> ui.run(() -> {
                    if (!live() || !selectToken.accepts(token) || selectedRef == null
                            || !selectedRef.equals(version.ref())) return;
                    if (detail == null || detail.status() != Status.OK) {
                        verifying = false;
                        verified = false;
                        confirmProblem = detail == null
                                ? EditorResults.problem(Code.PERSISTENCE_ERROR, "读取所选版本失败", "version")
                                : detail.problem();
                        changed();
                        return;
                    }
                    Detail value = detail.value();
                    if (!version.ref().equals(value.info().ref()) || !allowedKinds.contains(value.kind())) {
                        verifying = false;
                        verified = false;
                        confirmProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "所选版本类型不匹配", "version");
                        changed();
                        return;
                    }
                    if (value.kind() == Kind.IMAGE || value.kind() == Kind.FRAME) {
                        if (!(value.content() instanceof ImageContent image)) {
                            verifying = false;
                            verified = false;
                            confirmProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "所选版本不是图像", "resource");
                            changed();
                            return;
                        }
                        if (value.info().content() != Access.AVAILABLE || !value.info().ability().readable()) {
                            verifying = false;
                            verified = false;
                            confirmProblem = EditorResults.problem(Code.RESOURCE_UNREADABLE, "图片资源当前不可用", "resource");
                            changed();
                            return;
                        }
                        selectedDetail = value;
                        startPreview(token, version.ref(), image.resource());
                    } else {
                        selectedDetail = value;
                        verifying = false;
                        verified = true;
                        confirmProblem = null;
                        changed();
                    }
                }));
    }

    private void startPreview(long token, Ref ref, org.panelweft.api.ResourceId resource) {
        cancelPreview();
        previewState = PreviewState.loading();
        verifying = true;
        verified = false;
        confirmProblem = null;
        changed();
        previewRequest = previews.requestPreview(resource, state -> onPreview(token, ref, state));
    }

    private void onPreview(long token, Ref ref, PreviewState state) {
        if (!live() || !selectToken.accepts(token) || selectedRef == null || !selectedRef.equals(ref)) return;
        previewState = state;
        if (state == null) {
            verifying = false;
            verified = false;
            confirmProblem = EditorResults.problem(Code.RESOURCE_UNREADABLE, "预览加载失败", "preview");
            changed();
            return;
        }
        if (state.phase() == PreviewState.Phase.READY) {
            verifying = false;
            verified = true;
            confirmProblem = null;
            selectedImageInfo = state.info();
        } else if (state.phase() == PreviewState.Phase.LOADING) {
            verifying = true;
            verified = false;
        } else {
            verifying = false;
            verified = false;
            Code code = state.phase() == PreviewState.Phase.BUSY ? Code.RESOURCE_BUSY : Code.RESOURCE_UNREADABLE;
            confirmProblem = EditorResults.problem(code, state.message(), "preview");
        }
        changed();
    }

    /** Retries the preview of the currently selected exact version after a placeholder. */
    public void retryPreview() {
        if (!live() || selectedRef == null || selectedDetail == null || selectedDetail.content() == null
                || verifying) return;
        if (selectedDetail.kind() != Kind.IMAGE && selectedDetail.kind() != Kind.FRAME) return;
        if (!(selectedDetail.content() instanceof ImageContent image)) return;
        long token = selectToken.current();
        startPreview(token, selectedRef, image.resource());
    }

    private void cancelPreview() {
        if (previewRequest != null) {
            previewRequest.close();
            previewRequest = null;
        }
    }

    /** Returns the exact verified Ref, never the latest version implicitly. */
    public Result<Ref> confirm() {
        if (closed) return EditorResults.failed(Code.SESSION_INVALID, "选择器已关闭");
        if (selectedRef == null) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "尚未选择版本", "version");
        }
        if (verifying) {
            return EditorResults.failed(Code.STATE_CONFLICT, "正在核对所选版本");
        }
        if (confirmProblem != null) {
            return new Result<>(Status.FAILED, null, confirmProblem);
        }
        if (!verified) {
            return EditorResults.failed(Code.STATE_CONFLICT, "所选版本尚不可用");
        }
        return EditorResults.ok(selectedRef);
    }

    private void clearSelection() {
        selectToken.invalidate();
        cancelPreview();
        selectedAsset = null;
        selectedSummary = null;
        versions = List.of();
        versionsQuery = null;
        versionsNextOffset = null;
        versionsLoading = false;
        loadingMoreVersions = false;
        versionsProblem = null;
        selectedVersion = null;
        selectedRef = null;
        selectedDetail = null;
        previewState = null;
        selectedImageInfo = null;
        verifying = false;
        verified = false;
        confirmProblem = null;
        versionsToken.invalidate();
    }

    /** Exits the current selection without closing the picker's search state. */
    public void cancel() {
        if (closed) return;
        clearSelection();
        changed();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        clearSelection();
        search.close();
    }
}

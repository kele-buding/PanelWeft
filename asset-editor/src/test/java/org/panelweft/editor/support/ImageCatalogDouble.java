package org.panelweft.editor.support;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.Ability;
import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Batch;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.Filter;
import org.panelweft.api.ImageContent;
import org.panelweft.api.Kind;
import org.panelweft.api.Origin;
import org.panelweft.api.PageRange;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.Summary;
import org.panelweft.api.VersionId;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Window;
import org.panelweft.editor.service.EditorResults;

/**
 * In-memory IMAGE catalog with multiple versions for picker/preview D4 tests.
 * It wraps the shared fixture query service for non-image assets.
 */
public final class ImageCatalogDouble implements AssetQueryService {
    private final AssetQueryService base;
    private final Map<AssetId, ImageAsset> images = new LinkedHashMap<>();
    private long revision = 1;

    private static final class ImageAsset {
        final AssetId id = new AssetId(UUID.randomUUID());
        final String name;
        final List<VersionInfo> versions = new ArrayList<>();
        final Map<Ref, Detail> details = new LinkedHashMap<>();
        boolean active = true;

        ImageAsset(String name) { this.name = name; }
        Ref current() { return versions.getLast().ref(); }
        VersionInfo currentInfo() { return versions.getLast(); }
    }

    public ImageCatalogDouble(AssetQueryService base) {
        this.base = base;
    }

    public Ref seedImage(String name, ResourceId resource, boolean selectable) {
        var asset = new ImageAsset(name);
        images.put(asset.id, asset);
        revision++;
        return addVersion(asset, resource, selectable);
    }

    public Ref addVersion(Ref anyVersion, ResourceId resource, boolean selectable) {
        ImageAsset asset = images.get(anyVersion.asset());
        if (asset == null) throw new IllegalArgumentException("unknown image");
        return addVersion(asset, resource, selectable);
    }

    private Ref addVersion(ImageAsset asset, ResourceId resource, boolean selectable) {
        long number = asset.versions.size() + 1L;
        Ref ref = new Ref(asset.id, new VersionId(UUID.randomUUID()));
        Ref current = ref;
        var info = new VersionInfo(ref, number, current, number, false, Origin.IMPORTED, Instant.now(),
                null, null, null, Access.AVAILABLE, new Ability(true, true, selectable));
        var detail = new Detail(info, Kind.IMAGE, asset.name, new ImageContent(resource),
                List.of(), List.of(), List.of(), null, 0);
        for (int i = 0; i < asset.versions.size(); i++) {
            var old = asset.versions.get(i);
            asset.versions.set(i, new VersionInfo(old.ref(), old.versionNumber(), ref, number, old.inUse(),
                    old.origin(), old.saved(), old.sourceNote(), old.changeNote(), old.restoredFrom(),
                    old.content(), old.ability()));
        }
        asset.versions.add(info);
        asset.details.put(ref, detail);
        return ref;
    }

    @Override
    public CompletionStage<Result<Batch<Summary>>> search(Window window, Filter filter) {
        if (filter != null && filter.kind() != null && filter.kind() != Kind.IMAGE) return base.search(window, filter);
        String fragment = filter == null || filter.fragment() == null ? null
                : filter.fragment().strip().toLowerCase(Locale.ROOT);
        List<Summary> all = new ArrayList<>();
        for (ImageAsset asset : images.values()) {
            if (fragment != null && !fragment.isEmpty() && !asset.name.toLowerCase(Locale.ROOT).contains(fragment)) continue;
            var cur = asset.currentInfo();
            all.add(new Summary(asset.id, Kind.IMAGE, asset.name, asset.active, cur.ref(), cur.versionNumber(),
                    asset.versions.size(), Access.AVAILABLE, new Ability(true, true, true), java.util.Set.of()));
        }
        all.sort(Comparator.comparing(Summary::name).thenComparing(s -> s.id().value()));
        if (window.revision() != null && window.revision() != revision) {
            return done(EditorResults.failed(Code.STALE_QUERY, "列表已更新"));
        }
        int from = Math.min(window.offset(), all.size());
        int to = Math.min(all.size(), from + window.limit());
        var page = all.subList(from, to);
        Integer next = to < all.size() ? to : null;
        return done(EditorResults.ok(new Batch<>(window.query(), page, next, revision)));
    }

    @Override
    public CompletionStage<Result<Summary>> summary(Query query, AssetId asset) {
        ImageAsset found = images.get(asset);
        if (found == null) return base.summary(query, asset);
        var cur = found.currentInfo();
        return done(EditorResults.ok(new Summary(found.id, Kind.IMAGE, found.name, found.active, cur.ref(),
                cur.versionNumber(), found.versions.size(), Access.AVAILABLE, new Ability(true, true, true), java.util.Set.of())));
    }

    @Override
    public CompletionStage<Result<Detail>> detail(Query query, Ref exact) {
        ImageAsset found = images.get(exact.asset());
        if (found == null) return base.detail(query, exact);
        Detail detail = found.details.get(exact);
        return detail == null ? done(EditorResults.failed(Code.VERSION_MISSING, "版本不存在"))
                : done(EditorResults.ok(detail));
    }

    @Override
    public CompletionStage<Result<Batch<VersionInfo>>> versions(Window window, AssetId asset, Purpose purpose) {
        ImageAsset found = images.get(asset);
        if (found == null) return base.versions(window, asset, purpose);
        if (window.revision() != null && window.revision() != revision) {
            return done(EditorResults.failed(Code.STALE_QUERY, "版本列表已更新"));
        }
        List<VersionInfo> descending = new ArrayList<>(found.versions);
        java.util.Collections.reverse(descending);
        int from = Math.min(window.offset(), descending.size());
        int to = Math.min(descending.size(), from + window.limit());
        var page = descending.subList(from, to);
        Integer next = to < descending.size() ? to : null;
        return done(EditorResults.ok(new Batch<>(window.query(), page, next, revision)));
    }

    @Override
    public CompletionStage<Result<ExportSnapshot>> freezeExport(Query query, PageRange range) {
        return base.freezeExport(query, range);
    }

    private static <T> CompletionStage<Result<T>> done(Result<T> value) {
        return CompletableFuture.completedFuture(value);
    }
}

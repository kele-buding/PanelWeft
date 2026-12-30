package org.panelweft.editor.runtime;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.panelweft.api.Code;
import org.panelweft.api.ImageHandle;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.Query;
import org.panelweft.api.ReadImage;
import org.panelweft.api.ReadUse;
import org.panelweft.api.ResourceId;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.editor.model.PreviewState;
import org.panelweft.editor.service.EditorResults;

/**
 * A-S2-04 preview loader: reads one exact resource through ResourceService.acquire,
 * closes stream and handle in the background completion path (also on cancellation,
 * failure or late delivery), decodes off the FX thread, and reports bounded cached
 * results on the UI scheduler. Cache entries are tainted when the original fails, so a
 * missing/corrupt resource never silently displays a cached image.
 */
public final class PreviewLoader implements AutoCloseable {
    public static final long DEFAULT_MAX_CACHE_BYTES = 64L * 1024 * 1024;
    public static final long DEFAULT_CACHE_TTL_NANOS = 15_000_000_000L;

    /** Decodes verified bytes off the FX thread; production UI passes {@link #javaFxDecoder()}. */
    @FunctionalInterface
    public interface PreviewDecoder {
        Object decode(byte[] bytes, ImageInfo info, int maxWidth, int maxHeight) throws Exception;
    }

    public interface Request extends AutoCloseable {
        @Override void close();
    }

    private record CacheKey(ResourceId id, ReadUse use, int width, int height) { }

    private static final class CacheEntry {
        final Object image;
        final ImageInfo info;
        final long bytes;
        final long expiresAt;

        CacheEntry(Object image, ImageInfo info, long bytes, long expiresAt) {
            this.image = image;
            this.info = info;
            this.bytes = bytes;
            this.expiresAt = expiresAt;
        }
    }

    private static final class Pending {
        final long token;
        final ResourceId resource;
        final ReadUse use;
        final int width;
        final int height;
        final Consumer<PreviewState> listener;
        final long epoch;
        volatile boolean cancelled;

        Pending(long token, ResourceId resource, ReadUse use, int width, int height,
                Consumer<PreviewState> listener, long epoch) {
            this.token = token;
            this.resource = resource;
            this.use = use;
            this.width = width;
            this.height = height;
            this.listener = listener;
            this.epoch = epoch;
        }
    }

    private static final class Finished implements Request {
        @Override public void close() { }
    }

    private final Session session;
    private final ResourceService resources;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final PreviewDecoder decoder;
    private final long maxCacheBytes;
    private final long cacheTtlNanos;
    private final LinkedHashMap<CacheKey, CacheEntry> cache = new LinkedHashMap<>(32, 0.75f, true);
    private final Map<Long, Pending> pending = new LinkedHashMap<>();
    private long nextToken;
    private long cacheBytes;
    private long cacheEpoch;
    private boolean closed;

    public PreviewLoader(Session session, ResourceService resources, UiScheduler ui,
                         BooleanSupplier alive, PreviewDecoder decoder) {
        this(session, resources, ui, alive, decoder, DEFAULT_MAX_CACHE_BYTES, DEFAULT_CACHE_TTL_NANOS);
    }

    public PreviewLoader(Session session, ResourceService resources, UiScheduler ui,
                         BooleanSupplier alive, PreviewDecoder decoder, long maxCacheBytes,
                         long cacheTtlNanos) {
        this.session = Objects.requireNonNull(session, "session");
        this.resources = Objects.requireNonNull(resources, "resources");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.decoder = decoder == null ? (bytes, info, w, h) -> bytes : decoder;
        this.maxCacheBytes = Math.max(1, maxCacheBytes);
        this.cacheTtlNanos = Math.max(0, cacheTtlNanos);
    }

    public Session session() { return session; }
    public boolean closed() { return closed; }

    public Request requestPreview(ResourceId id, Consumer<PreviewState> listener) {
        return request(id, ReadUse.PREVIEW, 0, 0, listener);
    }

    public Request requestThumbnail(ResourceId id, int width, int height, Consumer<PreviewState> listener) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("thumbnail size must be positive");
        return request(id, ReadUse.THUMBNAIL, width, height, listener);
    }

    private Request request(ResourceId id, ReadUse use, int width, int height,
                            Consumer<PreviewState> listener) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(listener, "listener");
        if (closed || !alive.getAsBoolean()) return new Finished();
        CacheKey key = new CacheKey(id, use, width, height);
        CacheEntry hit = cacheGet(key);
        if (hit != null) {
            PreviewState ready = PreviewState.ready(hit.info, hit.image);
            ui.run(() -> {
                if (!closed && alive.getAsBoolean()) listener.accept(ready);
            });
            return new Finished();
        }
        long token = ++nextToken;
        Pending request = new Pending(token, id, use, width, height, listener, cacheEpoch);
        synchronized (this) {
            if (closed) return new Finished();
            pending.put(token, request);
        }
        ui.run(() -> {
            if (!closed && !request.cancelled && alive.getAsBoolean()) listener.accept(PreviewState.loading());
        });
        ReadImage read;
        try {
            read = use == ReadUse.THUMBNAIL
                    ? new ReadImage(id, ReadUse.THUMBNAIL, width, height, null)
                    : new ReadImage(id, ReadUse.PREVIEW, null, null, null);
        } catch (RuntimeException invalid) {
            finish(request, PreviewState.failed(null, "预览参数无效", false, false));
            return new Finished();
        }
        CompletionStage<Result<ImageHandle>> stage;
        try {
            stage = resources.acquire(new Query(session, UUID.randomUUID()), read);
        } catch (RuntimeException failure) {
            finish(request, PreviewState.failed(null, "预览加载失败", true, false));
            return new Finished();
        }
        EditorResults.guard(stage).whenComplete((result, error) -> {
            // An already completed acquire can run its continuation inline on the FX thread.
            if (javafx.application.Platform.isFxApplicationThread()) {
                java.util.concurrent.CompletableFuture.runAsync(() -> handleAcquire(request, result));
            } else {
                handleAcquire(request, result);
            }
        });
        return () -> cancel(request);
    }

    private void handleAcquire(Pending request, Result<ImageHandle> result) {
        if (result == null || result.status() != Status.OK || result.value() == null) {
            PreviewState state = mapFailure(result);
            if (state.damaged() || state.phase() == PreviewState.Phase.FAILED) {
                synchronized (this) { dropResource(request.resource); }
            }
            finish(request, state);
            return;
        }
        ImageHandle handle = result.value();
        if (!stillWanted(request)) {
            closeQuietly(handle);
            return;
        }
        PreviewState state;
        try (ImageHandle owned = handle) {
            ImageInfo info = owned.info();
            if (info == null || !request.resource.equals(info.id())) {
                state = PreviewState.failed(info, "预览资源标识不一致", true, false);
            } else {
                byte[] bytes = readAll(owned);
                if (!stillWanted(request)) {
                    return; // handle closes in try-with-resources; no decode/cache/delivery for a cancelled request
                }
                Object image;
                try {
                    image = decoder.decode(bytes, info,
                            request.use == ReadUse.THUMBNAIL ? request.width : 0,
                            request.use == ReadUse.THUMBNAIL ? request.height : 0);
                } catch (Exception decodeFailed) {
                    inspectQuietly(request.resource);
                    state = PreviewState.failed(info, "图片损坏或无法读取", true, true);
                    synchronized (this) { dropResource(request.resource); }
                    finish(request, state);
                    return;
                }
                state = PreviewState.ready(info, image);
                putCache(request, state);
            }
        } catch (IOException | RuntimeException streamFailed) {
            if (!stillWanted(request)) {
                finish(request, PreviewState.failed(null, "预览已取消", false, false));
                return;
            }
            inspectQuietly(request.resource);
            state = PreviewState.failed(null, "图片损坏或无法读取", true, true);
            synchronized (this) { dropResource(request.resource); }
        }
        finish(request, state);
    }

    private static byte[] readAll(ImageHandle handle) throws IOException {
        try (InputStream stream = handle.stream()) {
            if (stream == null) throw new IOException("missing image stream");
            return stream.readAllBytes();
        }
    }

    private static void closeQuietly(ImageHandle handle) {
        try {
            handle.close();
        } catch (RuntimeException ignored) {
            // The Core handle close is idempotent; a late view must still drop it.
        }
    }

    private boolean stillWanted(Pending request) {
        synchronized (this) {
            return !closed && alive.getAsBoolean() && pending.get(request.token) == request && !request.cancelled;
        }
    }

    private void finish(Pending request, PreviewState state) {
        boolean deliver;
        synchronized (this) {
            Pending removed = pending.remove(request.token);
            deliver = removed == request && !closed && !request.cancelled && alive.getAsBoolean()
                    && state.phase() != PreviewState.Phase.LOADING;
        }
        if (!deliver) return;
        ui.run(() -> {
            if (closed || request.cancelled || !alive.getAsBoolean()) return;
            request.listener.accept(state);
        });
    }

    private void cancel(Pending request) {
        synchronized (this) {
            request.cancelled = true;
            pending.remove(request.token, request);
        }
    }

    private PreviewState mapFailure(Result<ImageHandle> result) {
        if (result == null) return PreviewState.failed(null, "预览加载失败", true, false);
        if (result.status() == Status.UNKNOWN) return PreviewState.busy("读取结果待核对，请稍后重试");
        Code code = result.problem() == null ? Code.INTERNAL : result.problem().code();
        return switch (code) {
            case RESOURCE_BUSY -> PreviewState.busy("资源正忙，请稍后重试");
            case INVALID_ARGUMENT -> PreviewState.busy("图片超出预览限额或尺寸无效，请稍后重试");
            case RESOURCE_UNREADABLE -> PreviewState.failed(null, "图片损坏或缺失，请检查原件", true, true);
            case FORBIDDEN -> PreviewState.failed(null, "没有图片读取权限", false, false);
            case ASSET_MISSING, VERSION_MISSING -> PreviewState.failed(null, "找不到图片资源", false, false);
            case SESSION_INVALID -> PreviewState.failed(null, "项目会话已失效", false, false);
            default -> PreviewState.failed(null, "预览加载失败", true, false);
        };
    }

    private void inspectQuietly(ResourceId id) {
        try {
            EditorResults.guard(resources.inspect(new Query(session, UUID.randomUUID()), id));
        } catch (RuntimeException ignored) {
            // Reporting a damaged original must not break the placeholder feedback.
        }
    }

    private synchronized CacheEntry cacheGet(CacheKey key) {
        CacheEntry entry = cache.get(key);
        if (entry == null) return null;
        if (cacheTtlNanos > 0 && System.nanoTime() - entry.expiresAt >= 0) {
            cache.remove(key);
            cacheBytes -= entry.bytes;
            return null;
        }
        return entry;
    }

    private synchronized void putCache(Pending request, PreviewState state) {
        if (closed || request.epoch != cacheEpoch || state.info() == null || state.image() == null) return;
        CacheKey key = new CacheKey(request.resource, request.use, request.width, request.height);
        long bytes = estimateBytes(state);
        if (bytes > maxCacheBytes) return;
        CacheEntry old = cache.remove(key);
        if (old != null) cacheBytes -= old.bytes;
        while (!cache.isEmpty() && cacheBytes + bytes > maxCacheBytes) {
            Iterator<Map.Entry<CacheKey, CacheEntry>> iterator = cache.entrySet().iterator();
            if (!iterator.hasNext()) break;
            Map.Entry<CacheKey, CacheEntry> eldest = iterator.next();
            cacheBytes -= eldest.getValue().bytes;
            iterator.remove();
        }
        cache.put(key, new CacheEntry(state.image(), state.info(), bytes,
                System.nanoTime() + cacheTtlNanos));
        cacheBytes += bytes;
    }

    private static long estimateBytes(PreviewState state) {
        Object image = state.image();
        if (image instanceof byte[] raw) return raw.length;
        ImageInfo info = state.info();
        return Math.max(1L, 4L * info.width() * info.height());
    }

    private synchronized void dropResource(ResourceId id) {
        List<CacheKey> removed = new ArrayList<>();
        for (CacheKey key : cache.keySet()) {
            if (key.id().equals(id)) removed.add(key);
        }
        for (CacheKey key : removed) {
            CacheEntry entry = cache.remove(key);
            if (entry != null) cacheBytes -= entry.bytes;
        }
    }

    /** Clears decoded pixels; in-flight loads started before this call will not repopulate the cache. */
    public synchronized void invalidateCache() {
        cacheEpoch++;
        cache.clear();
        cacheBytes = 0;
    }

    /** JavaFX decoder for production panes; must be invoked by the background completion path. */
    public static PreviewDecoder javaFxDecoder() {
        return (bytes, info, maxWidth, maxHeight) -> {
            var image = maxWidth > 0 && maxHeight > 0
                    ? new javafx.scene.image.Image(new ByteArrayInputStream(bytes), maxWidth, maxHeight, true, true)
                    : new javafx.scene.image.Image(new ByteArrayInputStream(bytes));
            if (image.isError() || image.getPixelReader() == null) throw new IOException("decode failed");
            return image;
        };
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            for (Pending request : pending.values()) request.cancelled = true;
            pending.clear();
            cache.clear();
            cacheBytes = 0;
            cacheEpoch++;
        }
    }
}

package org.panelweft.ui;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import org.panelweft.api.*;

/**
 * Workbench-scoped, exact-version previews. One worker consumes handles sequentially so a page
 * never holds its first decode reservation while waiting for a second one. All delivery is deferred.
 */
public final class ThumbnailService implements AutoCloseable {
    public record Preview(Image image, String message, boolean busy) {
        public boolean empty() { return equals(EMPTY); }
    }

    private static final int WIDTH = 512, HEIGHT = 320, GUTTER = 4;
    private static final int MAX_SOURCES = 2048;
    private static final long MAX_BYTES = 64L << 20;
    private static final Preview EMPTY = new Preview(null, "暂无预览", false);
    private static final Preview BUSY = new Preview(null, "图片资源繁忙，请稍后重试", true);
    private static final Preview DAMAGED = new Preview(null, "图片损坏或无法读取", false);
    private static final Preview FAILED = new Preview(null, "预览加载失败", false);

    private record Source(Kind kind, ResourceId image, List<Ref> panels) {}
    private record Pixels(ResourceId first, ResourceId second, int width, int height) {}
    private record Cached(Image pixels, ImageInfo original) {}
    private final AssetQueryService queries;
    private final ResourceService resources;
    private final Supplier<Optional<Session>> current;
    private final Executor ui;
    private final long maxBytes;
    private final java.util.function.LongSupplier clock;
    private long expires;
    private long cacheRevision;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(256), Thread.ofPlatform().daemon().name("panelweft-thumbnails").factory());

    // These maps only belong to the current session. Source metadata never retains a Detail or its content.
    private final LinkedHashMap<Ref, Source> sources = new LinkedHashMap<>(64, .75f, true);
    private final LinkedHashMap<Pixels, Cached> images = new LinkedHashMap<>(32, .75f, true);
    private final Map<Ref, Load> pending = new HashMap<>();
    private Session owner;
    private long generation;
    private long bytes;

    public ThumbnailService(AssetQueryService queries, ResourceService resources,
                            Supplier<Optional<Session>> current) {
        this(queries, resources, current, Platform::runLater, MAX_BYTES);
    }

    ThumbnailService(AssetQueryService queries, ResourceService resources, Supplier<Optional<Session>> current,
                     Executor ui, long maxBytes) {
        this(queries, resources, current, ui, maxBytes, System::nanoTime);
    }

    ThumbnailService(AssetQueryService queries, ResourceService resources, Supplier<Optional<Session>> current,
                     Executor ui, long maxBytes, java.util.function.LongSupplier clock) {
        this.clock = clock;
        this.queries = Objects.requireNonNull(queries);
        this.resources = Objects.requireNonNull(resources);
        this.current = Objects.requireNonNull(current);
        this.ui = Objects.requireNonNull(ui);
        this.maxBytes = maxBytes;
    }

    /** Subscribe only while the item is visible. Closing the subscription never closes a shared image. */
    public synchronized Subscription request(Session session, Ref exact, Consumer<Preview> ready) {
        Objects.requireNonNull(session);
        Objects.requireNonNull(exact);
        Objects.requireNonNull(ready);
        if (worker.isShutdown() || !current.get().filter(session::equals).isPresent()) return () -> {};
        if (!session.equals(owner)) {
            clear();
            owner = session;
        }
        // External replacements have no project event. Never extend the window on a cache hit.
        if (clock.getAsLong() - expires >= 0) invalidateCache();
        Load existing = pending.get(exact);
        Load load = existing == null ? new Load(session, exact, generation) : existing;
        var ticket = new Ticket(load, ready);
        load.listeners.add(ticket);
        if (existing == null) {
            pending.put(exact, load);
            try {
                worker.execute(load);
            } catch (RejectedExecutionException full) {
                pending.remove(exact);
                load.listeners.clear();
                ticket.post(BUSY);
            }
        }
        return ticket;
    }

    /** Dimensions seen by the successful read, never evidence of current file health. */
    public synchronized Optional<ImageInfo> originalInfo(Session session, ResourceId id) {
        if (!session.equals(owner) || current.get().filter(session::equals).isEmpty()
                || clock.getAsLong() - expires >= 0) return Optional.empty();
        var cached = images.get(new Pixels(id, null, WIDTH, HEIGHT));
        return cached == null ? Optional.empty() : Optional.of(cached.original());
    }

    /** An explicit refresh must verify the original again without cancelling other views' subscriptions. */
    public synchronized void invalidateCache() {
        cacheRevision++;
        expires = clock.getAsLong() + TimeUnit.SECONDS.toNanos(15);
        images.clear();
        sources.clear();
        bytes = 0;
    }

    /** Invalidate every subscription at session handover. Never wait on the FX thread. */
    public synchronized void clear() {
        generation++;
        owner = null;
        invalidateCache();
        for (var task : pending.values()) {
            worker.remove(task);
            for (var ticket : task.listeners) ticket.listener = null;
            task.listeners.clear();
            task.stopped.complete(true);
        }
        pending.clear();
    }

    @Override public synchronized void close() {
        clear();
        worker.shutdown();
    }

    private final class Ticket implements Subscription {
        private final Load load;
        private Consumer<Preview> listener;

        Ticket(Load load, Consumer<Preview> listener) {
            this.load = load;
            this.listener = listener;
        }

        void post(Preview result) {
            ui.execute(() -> {
                Consumer<Preview> action;
                synchronized (ThumbnailService.this) {
                    action = listener;
                    listener = null;
                    if (action == null || !load.valid()) return;
                }
                action.accept(result);
            });
        }

        @Override public void close() {
            synchronized (ThumbnailService.this) {
                listener = null;
                load.listeners.remove(this);
                if (load.listeners.isEmpty() && pending.remove(load.exact, load)) {
                    worker.remove(load);
                    load.stopped.complete(true);
                }
            }
        }
    }

    private final class Load implements Runnable {
        private final Session session;
        private final Ref exact;
        private final long epoch;
        private final long revision = cacheRevision;
        private final Set<Ticket> listeners = new LinkedHashSet<>();
        private final CompletableFuture<Boolean> stopped = new CompletableFuture<>();

        Load(Session session, Ref exact, long epoch) {
            this.session = session;
            this.exact = exact;
            this.epoch = epoch;
        }

        boolean valid() {
            return generation == epoch && current.get().filter(session::equals).isPresent();
        }

        private void check() {
            synchronized (ThumbnailService.this) {
                if (!valid() || listeners.isEmpty()) throw new CancellationException();
            }
        }

        private Query query() { return new Query(session, UUID.randomUUID()); }

        // A detached session must not stall the next project. The provider still owns a pending
        // acquisition until its result arrives, so close the late handle even after worker shutdown.
        private <T> Result<T> await(CompletionStage<Result<T>> stage) {
            var result = stage.toCompletableFuture();
            if (CompletableFuture.anyOf(result, stopped).join() == Boolean.TRUE) {
                result.thenAccept(reply -> {
                    if (reply.value() instanceof ImageHandle handle) handle.close();
                });
                throw new CancellationException();
            }
            return result.join();
        }

        @Override public void run() {
            Preview result;
            try {
                result = preview();
            } catch (Unavailable unavailable) {
                result = unavailable.reason;
            } catch (CancellationException cancelled) {
                result = new Preview(null, "已取消预览", false);
            } catch (RuntimeException invalid) {
                result = FAILED;
            }
            List<Ticket> waiting;
            synchronized (ThumbnailService.this) {
                if (!pending.remove(exact, this) || !valid()) return;
                waiting = List.copyOf(listeners);
                listeners.clear();
            }
            for (var ticket : waiting) ticket.post(result);
        }

        private Source source(Ref ref) {
            check();
            synchronized (ThumbnailService.this) {
                var known = sources.get(ref);
                if (known != null) return known;
            }
            var response = await(queries.detail(query(), ref));
            if (response.status() != Status.OK) throw problem(response.problem().code());
            Detail detail = response.value();
            if (!ref.equals(detail.info().ref())) throw new Unavailable(FAILED);
            Source resolved;
            if ((detail.kind() == Kind.FRAME || detail.kind() == Kind.IMAGE)
                    && detail.content() instanceof ImageContent image) {
                resolved = new Source(detail.kind(), image.resource(), List.of());
            } else if (detail.kind() == Kind.PAGE && detail.content() instanceof PageLayout page) {
                var positions = page.layout() == Layout.SINGLE ? List.of(Position.FULL)
                        : List.of(Position.TOP, Position.BOTTOM);
                var slots = page.slots();
                if (!slots.stream().map(Slot::position).toList().equals(positions)
                        || slots.stream().anyMatch(s -> s.frame() == null)) throw new Unavailable(EMPTY);
                resolved = new Source(Kind.PAGE, null, slots.stream().map(Slot::frame).toList());
            } else throw new Unavailable(EMPTY);
            synchronized (ThumbnailService.this) {
                check();
                if (revision != cacheRevision) return resolved;
                if (sources.size() == MAX_SOURCES) sources.pollFirstEntry();
                sources.put(ref, resolved);
            }
            return resolved;
        }

        private ResourceId panel(Ref ref) {
            var slot = source(ref);
            if (slot.kind() != Kind.FRAME) throw new Unavailable(EMPTY);
            return slot.image();
        }

        private Preview preview() {
            var data = source(exact);
            Image image;
            if (data.image() != null) image = single(data.image());
            else if (data.panels().size() == 1) image = single(panel(data.panels().getFirst()));
            else {
                var top = panel(data.panels().getFirst());
                var bottom = panel(data.panels().getLast());
                var key = new Pixels(top, bottom, WIDTH, HEIGHT);
                image = cached(key);
                if (image == null) {
                    var first = single(top);
                    var second = top.equals(bottom) ? first : single(bottom);
                    check();
                    image = stack(first, second);
                    store(key, image, null);
                }
            }
            return new Preview(image, "", false);
        }

        private Image single(ResourceId id) {
            var key = new Pixels(id, null, WIDTH, HEIGHT);
            var hit = cached(key);
            if (hit != null) return hit;
            var request = new ReadImage(id, ReadUse.THUMBNAIL, WIDTH, HEIGHT, null);
            var response = await(resources.acquire(query(), request));
            if (response.status() != Status.OK) throw problem(response.problem().code());
            Image image;
            ImageInfo info;
            try (var handle = response.value()) {
                check();
                info = handle.info();
                if (!id.equals(info.id())) throw new Unavailable(FAILED);
                try (var stream = handle.stream()) {
                    image = new Image(stream);
                    if (image.isError() || image.getPixelReader() == null
                            || image.getWidth() > WIDTH || image.getHeight() > HEIGHT) throw new IOException();
                }
            } catch (IOException | IllegalArgumentException decodeFailed) {
                // A caller-side decoding error requires an independent check of the original.
                check();
                resources.inspect(query(), id);
                throw new Unavailable(DAMAGED);
            }
            store(key, image, info);
            return image;
        }

        private Image cached(Pixels key) {
            synchronized (ThumbnailService.this) {
                check();
                var hit = images.get(key);
                return hit == null ? null : hit.pixels();
            }
        }

        private void store(Pixels key, Image image, ImageInfo info) {
            synchronized (ThumbnailService.this) {
                check();
                if (revision != cacheRevision) return;
                long size = size(image);
                if (size > maxBytes) return;
                while (bytes + size > maxBytes || images.size() >= MAX_SOURCES) {
                    bytes -= size(images.pollFirstEntry().getValue().pixels());
                }
                images.put(key, new Cached(image, info));
                bytes += size;
            }
        }
    }

    private static long size(Image image) {
        return 4L * (int) image.getWidth() * (int) image.getHeight();
    }

    private static Image stack(Image top, Image bottom) {
        int width = (int) Math.max(top.getWidth(), bottom.getWidth());
        int height = (int) (top.getHeight() + bottom.getHeight()) + GUTTER;
        var preview = new WritableImage(width, height);
        int y = 0;
        for (var panel : List.of(top, bottom)) {
            int w = (int) panel.getWidth(), h = (int) panel.getHeight();
            preview.getPixelWriter().setPixels((width - w) / 2, y, w, h, panel.getPixelReader(), 0, 0);
            y += h + GUTTER;
        }
        return preview;
    }

    private static Unavailable problem(Code reason) {
        return new Unavailable(switch (reason) {
            case RESOURCE_BUSY -> BUSY;
            case RESOURCE_UNREADABLE -> DAMAGED;
            case FORBIDDEN -> new Preview(null, "没有图片读取权限", false);
            case ASSET_MISSING, VERSION_MISSING -> new Preview(null, "无法找到引用版本", false);
            default -> FAILED;
        });
    }

    private static final class Unavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final transient Preview reason;
        Unavailable(Preview reason) {
            super(null, null, false, false);
            this.reason = reason;
        }
    }
}

package org.panelweft.ui;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.panelweft.api.*;
import org.panelweft.ui.ThumbnailService.Preview;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.*;

class ThumbnailServiceTest {
    private static final int RED = 0xffe61923, BLUE = 0xff132bea;
    private final Session session = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
    private final AtomicReference<Optional<Session>> current = new AtomicReference<>(Optional.of(session));
    private final BlockingQueue<Runnable> ui = new LinkedBlockingQueue<>();
    private final Sources ports = new Sources();
    private final ThumbnailService service = new ThumbnailService(ports, ports, current::get, ui::add, 1024);
    private final Ref old = ref();
    private final Ref latest = new Ref(old.asset(), new VersionId(randomUUID()));
    private final ResourceId red = new ResourceId(randomUUID());
    private final ResourceId blue = new ResourceId(randomUUID());

    @BeforeEach void images() throws IOException {
        ports.pixels.put(red, png(RED));
        ports.pixels.put(blue, png(BLUE));
        ports.details.put(old, detail(old, latest, Kind.FRAME, new ImageContent(red)));
        ports.details.put(latest, detail(latest, latest, Kind.FRAME, new ImageContent(blue)));
    }

    @AfterEach void close() {
        service.close();
        assertEquals(0, ports.active.get());
    }

    @Test void subscriptionsCoalesceAndHistoryCannotTurnIntoTheCurrentImage() throws Exception {
        var first = new ArrayList<Preview>();
        var second = new ArrayList<Preview>();
        service.request(session, old, first::add);
        service.request(session, old, second::add);
        assertTrue(first.isEmpty());
        assertTrue(second.isEmpty());
        pump();
        pump();
        assertSame(first.getFirst().image(), second.getFirst().image());
        assertEquals(RED, pixel(first.getFirst(), 0));
        var alias = ref();
        ports.details.put(alias, detail(alias, alias, Kind.IMAGE, new ImageContent(red)));
        assertSame(first.getFirst().image(), load(service, alias).image());
        assertEquals(1, ports.acquired.get());
        assertEquals(BLUE, pixel(load(service, latest), 0));
        assertEquals(2, ports.acquired.get());
        assertEquals(2, ports.closed.get());
        assertEquals(2, ports.streamsClosed.get());
        assertEquals(3, ports.queried.get());
        assertEquals(0, ports.inspected.get());
    }

    @Test void switchingTabsReusesPixelsButExternalDamageIsRecheckedEvenWithoutEvents() throws Exception {
        var time = new java.util.concurrent.atomic.AtomicLong();
        try (var view = new ThumbnailService(ports, ports, current::get, ui::add, 1024, time::get)) {
            var cached = load(view, old);
            for (int n = 1; n < 15; n++) {
                time.set(TimeUnit.SECONDS.toNanos(n));
                assertSame(cached.image(), load(view, old).image());
            }
            assertEquals(1, ports.acquired.get());
            ports.error = Code.RESOURCE_UNREADABLE;
            time.set(TimeUnit.SECONDS.toNanos(15));
            assertNull(load(view, old).image());
            assertEquals(2, ports.acquired.get());
        }
    }

    @Test void originalDimensionsTravelWithTheirPixelsAndNeverLeakBetweenSessions() throws Exception {
        assertTrue(service.originalInfo(session, red).isEmpty());
        assertEquals(RED, pixel(load(service, old), 0));
        assertEquals(new ImageInfo(red, Media.PNG, 2, 2, Access.AVAILABLE), service.originalInfo(session, red).orElseThrow());
        assertTrue(service.originalInfo(session, blue).isEmpty());
        assertTrue(service.originalInfo(new Session(session.project(), new SessionId(randomUUID())), red).isEmpty());
        service.invalidateCache();
        assertTrue(service.originalInfo(session, red).isEmpty());
        assertEquals(1, ports.acquired.get());
        assertEquals(0, ports.inspected.get());
    }

    @Test void stackedPagesRespectSlotVersionsAndReturnTheFirstHandleBeforeAcquiringTheSecond() throws Exception {
        var page = ref();
        ports.details.put(page, detail(page, page, Kind.PAGE, new PageLayout(Layout.STACKED,
                List.of(new Slot(Position.TOP, old), new Slot(Position.BOTTOM, latest)))));
        var result = load(service, page);
        assertEquals(RED, pixel(result, 0));
        assertEquals(BLUE, pixel(result, (int) result.image().getHeight() - 1));
        assertEquals(1, ports.peak.get());
        assertEquals(2, ports.closed.get());
        var single = ref();
        ports.details.put(single, detail(single, single, Kind.PAGE,
                new PageLayout(Layout.SINGLE, List.of(new Slot(Position.FULL, old)))));
        assertSame(load(service, old).image(), load(service, single).image());
        assertEquals(2, ports.acquired.get());

        var broken = ref();
        ports.details.put(broken, detail(broken, broken, Kind.PAGE, new PageLayout(Layout.STACKED,
                List.of(new Slot(Position.TOP, old), new Slot(Position.BOTTOM, null)))));
        assertNull(load(service, broken).image());
        assertEquals(2, ports.acquired.get());
    }

    @Test void invalidationAndDecodedByteLimitPreventStalePixelsAfterRefreshOrEviction() throws Exception {
        try (var tiny = new ThumbnailService(ports, ports, current::get, ui::add, 16)) {
            assertEquals(RED, pixel(load(tiny, old), 0));
            assertEquals(BLUE, pixel(load(tiny, latest), 0));
            assertEquals(RED, pixel(load(tiny, old), 0));
            assertEquals(3, ports.acquired.get());
            tiny.invalidateCache();
            ports.error = Code.RESOURCE_UNREADABLE;
            var missing = load(tiny, old);
            assertFalse(missing.busy());
            assertNull(missing.image());
            assertEquals(4, ports.acquired.get());
        }
    }

    @Test void busyIsRetryableAndCallerDecodeErrorsCloseBothOwnersBeforeIndependentInspection() throws Exception {
        ports.error = Code.RESOURCE_BUSY;
        var busy = load(service, old);
        assertTrue(busy.busy());
        assertNull(busy.image());
        assertEquals(0, ports.inspected.get());
        ports.error = null;
        ports.pixels.put(red, new byte[]{0, 1, 2});
        var bad = load(service, old);
        assertFalse(bad.busy());
        assertNull(bad.image());
        assertNotEquals(busy.message(), bad.message());
        assertEquals(1, ports.inspected.get());
        assertEquals(1, ports.closed.get());
        assertEquals(1, ports.streamsClosed.get());
        ports.pixels.put(red, png(RED));
        assertEquals(RED, pixel(load(service, old), 0));
    }

    @Test void cancelledConsumersDoNotReceiveQueuedImagesAndLateHandlesAreClosedAfterShutdown() throws Exception {
        ports.delayed = new CompletableFuture<>();
        var received = new ArrayList<Preview>();
        var ticket = service.request(session, old, received::add);
        assertTrue(ports.waiting.await(5, TimeUnit.SECONDS));
        var queued = service.request(session, latest, received::add);
        queued.close();
        ticket.close();
        service.close();
        ports.delayed.complete(ok(ports.handle(red)));
        assertTrue(ports.released.await(5, TimeUnit.SECONDS));
        assertEquals(1, ports.acquired.get());
        assertEquals(1, ports.closed.get());
        assertTrue(received.isEmpty());
        assertTrue(ui.isEmpty());
    }

    @Test void refreshingOneConsumerDoesNotCancelAnotherViewsSubscription() throws Exception {
        ports.delayed = new CompletableFuture<>();
        var kept = new ArrayList<Preview>();
        var cancelled = service.request(session, old, ignored -> fail("cancelled consumer"));
        assertTrue(ports.waiting.await(5, TimeUnit.SECONDS));
        service.request(session, old, kept::add);
        cancelled.close();
        service.invalidateCache();
        ports.delayed.complete(ok(ports.handle(red)));
        pump();
        assertEquals(RED, pixel(kept.getFirst(), 0));
        assertEquals(1, ports.acquired.get());
        assertEquals(1, ports.closed.get());
        assertTrue(ui.isEmpty());
    }

    @Test void anotherSessionAndCancelledSubscriptionsCannotApplyAlreadyQueuedCallbacks() throws Exception {
        var applied = new ArrayList<Preview>();
        var ticket = service.request(session, old, applied::add);
        var ready = next();
        ticket.close();
        ready.run();
        service.request(session, old, applied::add);
        ready = next();
        current.set(Optional.of(new Session(session.project(), new SessionId(randomUUID()))));
        ready.run();
        assertTrue(applied.isEmpty());
        service.clear();
        var newSession = current.get().orElseThrow();
        service.request(newSession, old, applied::add);
        pump();
        assertEquals(RED, pixel(applied.getFirst(), 0));
        assertEquals(2, ports.acquired.get());
    }

    private static int pixel(Preview preview, int y) {
        assertNotNull(preview.image(), preview.message());
        return preview.image().getPixelReader().getArgb(0, y);
    }

    private Runnable next() throws InterruptedException {
        var callback = ui.poll(5, TimeUnit.SECONDS);
        assertNotNull(callback);
        return callback;
    }

    private void pump() throws InterruptedException { next().run(); }

    private Preview load(ThumbnailService target, Ref ref) throws InterruptedException {
        var result = new ArrayList<Preview>();
        target.request(session, ref, result::add);
        pump();
        return result.getFirst();
    }

    private static Ref ref() {
        return new Ref(new AssetId(randomUUID()), new VersionId(randomUUID()));
    }

    private static Detail detail(Ref ref, Ref current, Kind kind, Content content) {
        var version = new VersionInfo(ref, 1, current, ref.equals(current) ? 1 : 2, true, Origin.IMPORTED,
                Instant.EPOCH, null, null, null, Access.AVAILABLE, new Ability(true, false, true));
        return new Detail(version, kind, "海面", content, List.of(), List.of(), List.of(), null, 0);
    }

    private static byte[] png(int color) throws IOException {
        var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 2; y++) for (int x = 0; x < 2; x++) image.setRGB(x, y, color);
        var buffer = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", buffer));
        return buffer.toByteArray();
    }

    private static <T> Result<T> ok(T value) { return new Result<>(Status.OK, value, null); }

    private static final class Sources implements ResourceService, AssetQueryService {
        final Map<Ref, Detail> details = new ConcurrentHashMap<>();
        final Map<ResourceId, byte[]> pixels = new ConcurrentHashMap<>();
        final AtomicInteger queried = new AtomicInteger(), inspected = new AtomicInteger();
        final AtomicInteger acquired = new AtomicInteger(), closed = new AtomicInteger(), streamsClosed = new AtomicInteger();
        final AtomicInteger active = new AtomicInteger(), peak = new AtomicInteger();
        final CountDownLatch waiting = new CountDownLatch(1), released = new CountDownLatch(1);
        volatile CompletableFuture<Result<ImageHandle>> delayed;
        volatile Code error;

        public CompletionStage<Result<Detail>> detail(Query query, Ref exact) {
            queried.incrementAndGet();
            return completedFuture(ok(details.get(exact)));
        }

        public CompletionStage<Result<ImageHandle>> acquire(Query query, ReadImage request) {
            assertEquals(ReadUse.THUMBNAIL, request.use());
            assertNotNull(request.width());
            assertNotNull(request.height());
            acquired.incrementAndGet();
            if (delayed != null) {
                waiting.countDown();
                return delayed;
            }
            if (error != null) {
                return completedFuture(new Result<>(Status.FAILED, null, new Problem(error, "不可用", null,
                        randomUUID(), List.of(), List.of(), List.of(), List.of(), null)));
            }
            return completedFuture(ok(handle(request.id())));
        }

        ImageHandle handle(ResourceId id) {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            return new ImageHandle() {
                public ImageInfo info() { return new ImageInfo(id, Media.PNG, 2, 2, Access.AVAILABLE); }
                public InputStream stream() {
                    return new ByteArrayInputStream(pixels.get(id)) {
                        @Override public void close() { streamsClosed.incrementAndGet(); }
                    };
                }
                public void close() {
                    closed.incrementAndGet();
                    active.decrementAndGet();
                    released.countDown();
                }
            };
        }

        public CompletionStage<Result<ImageInfo>> inspect(Query query, ResourceId id) {
            assertEquals(0, active.get());
            inspected.incrementAndGet();
            return completedFuture(ok(new ImageInfo(id, Media.PNG, 2, 2, Access.CORRUPT)));
        }

        public CompletionStage<Result<PreparedImage>> prepare(Session s, Path path) { throw new AssertionError(); }
        public CompletionStage<Result<Unit>> release(Session s, PreparationId id) { throw new AssertionError(); }
        public CompletionStage<Result<Unit>> releaseExport(Session s, UUID id) { throw new AssertionError(); }
        public CompletionStage<Result<Batch<Summary>>> search(Window w, Filter filter) { throw new AssertionError(); }
        public CompletionStage<Result<Summary>> summary(Query q, AssetId id) { throw new AssertionError(); }
        public CompletionStage<Result<Batch<VersionInfo>>> versions(Window w, AssetId id, Purpose purpose) {
            throw new AssertionError();
        }
        public CompletionStage<Result<ExportSnapshot>> freezeExport(Query q, PageRange range) {
            throw new AssertionError();
        }
    }
}

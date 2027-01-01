package org.panelweft.app;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import javax.imageio.metadata.IIOMetadataNode;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.generation.page.*;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.generation.page.PageLayoutModel.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Export through the real project writer, image budget and filesystem grants. All artwork is disposable. */
class PageExportStressTest {
    private static final PageRenderProfile PROFILE = new PageRenderProfile(1200, 1700, 60, 20, 70, "#fafbfc", 32, 150);
    private static final PageRange ALL = new PageRange(null, null);
    private static final int MIB = 1 << 20;
    private static final int COUNT = 30;
    @TempDir Path home;
    private Path project;
    private ProjectRuntime runtime;
    private Session session;
    private Meter meter;
    private PageEditService editor;
    private ExportPreflightService preflight;
    private ExportService exporter;

    @BeforeEach void create() {
        project = home.resolve("画册");
        runtime = ProjectRuntime.production(home.resolve("目录"));
        value(runtime.create(new CreateProject(new ProjectId(randomUUID()), id(), project, "画册", null)));
        session = value(runtime.open(null, null, project)).session();
        await(runtime.scan());
        meter = new Meter(runtime.resources());
        editor = new PageEditService(runtime.queries(), runtime.structures(), runtime.commands(), runtime.drafts());
        preflight = new ExportPreflightService(runtime.queries(), meter);
        exporter = new ExportService(runtime.platform(), meter);
    }

    @AfterEach void close() { if (runtime != null) runtime.close(); }
    private static OperationId id() { return new OperationId(randomUUID()); }
    private Query query() { return new Query(session, randomUUID()); }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(120, TimeUnit.SECONDS).join();
    }

    private static <T> T value(CompletionStage<Result<T>> stage) {
        var result = await(stage);
        assertEquals(Status.OK, result.status(), () -> result.problem().code() + " " + result.problem().message());
        return result.value();
    }

    private int count(String table) {
        return SqliteProjectStorage.inspect(project, () -> sql().query("SELECT count(*) FROM " + table,
                row -> row.getInt(1)).getFirst());
    }

    private record Art(Ref ref, ResourceId resource, int rgb, int width, int height) {}

    private Art importArt(int number, int width, int height) throws IOException {
        int rgb = 0x162436 + number * 0x040101;
        var file = home.resolve("输入.png");
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setColor(new Color(rgb));
            g.fillRect(0, 0, width, height);
        } finally {
            g.dispose();
        }
        assertTrue(ImageIO.write(image, "png", file.toFile()));
        var prepared = value(runtime.resources().prepare(session, file));
        var request = new ImportImage(randomUUID(), Kind.FRAME, prepared.image().id(), prepared.preparation(),
                "画格 " + number, null, null, true);
        var frame = value(runtime.commands().importImage(new Write(session, id(), null, null, null), request));
        return new Art(frame.versions().getFirst().saved(), prepared.image().id(), rgb, width, height);
    }

    private Ref page(int number, PageLayout layout) {
        var location = new Location(View.PAGE, session, null, null, null, null, null, null, null, null, null, null);
        var empty = value(editor.open(location));
        empty.drafts().beginEdit();
        var entry = empty.withName("长篇 " + number).withLayout(layout, null);
        return value(editor.rebaseAfterSave(entry, value(editor.save(entry, id(), null)))).base();
    }

    private ExportPlan plan() {
        var preview = value(preflight.preview(session, ALL));
        assertFalse(preview.sampleRequired());
        assertEquals(0, count("resource_hold WHERE purpose IN ('READ','EXPORT')"));
        var confirmation = value(preflight.confirm(session, ALL, preview, false));
        return value(exporter.inspectDefault(session, confirmation, PROFILE));
    }

    private void clean(ExportPlan plan) {
        assertEquals(0, meter.live.get());
        assertEquals(meter.opens.get(), meter.closed.get());
        assertEquals(0, count("resource_hold WHERE purpose IN ('READ','EXPORT')"));
        for (var target : plan.targets()) {
            assertFalse(Files.exists(target.seen().temporary()));
            var token = home.resolve("目录/output-recovery").resolve(target.seen().stamp() + ".grant");
            assertFalse(Files.exists(token));
        }
        var snapshot = plan.confirmation().snapshot();
        var resource = snapshot.pages().getFirst().originals().getFirst();
        var stale = new ReadImage(resource, ReadUse.EXPORT, null, null, snapshot.lease());
        assertEquals(Code.FORBIDDEN, await(runtime.resources().acquire(query(), stale)).problem().code());
    }

    @Test void thirtyPagesKeepFrozenOrderAndReleaseEveryReadEvenWhenPageOrderChangesDuringRendering()
            throws Exception {
        var originals = new ArrayList<Art>();
        var pages = new ArrayList<Ref>();
        int largeWidth = Runtime.getRuntime().maxMemory() >= 576L * MIB ? 3840 : 1920;
        for (int i = 0; i < COUNT; i++) {
            // Two landscape originals, then alternate portrait and long formats.
            var art = i < 2 ? importArt(i, largeWidth, largeWidth * 9 / 16)
                    : importArt(i, 360, i % 2 == 0 ? 540 : 1440);
            originals.add(art);
            var layout = i % 2 == 0 ? single(art.ref()) : stacked(art.ref(), originals.get(i - 1).ref());
            pages.add(page(i + 1, layout));
        }

        long start = System.nanoTime();
        var plan = plan();
        assertEquals(pages, plan.targets().stream().map(t -> t.page().page()).toList());
        assertEquals(COUNT, count("resource_hold WHERE purpose='EXPORT'"));
        meter.pauseNext = true;
        var running = exporter.publish(session, plan, Set.of());
        try {
            await(meter.held);
            assertEquals(1, count("resource_hold WHERE purpose='READ'"));
            var order = new PageOrderService(runtime.structures(), runtime.drafts());
            value(order.submit(value(order.move(value(order.open(session)), COUNT - 1, 0)), id()));
            var changed = value(runtime.structures().order(query(), OrderKind.PAGES));
            assertEquals(pages.getLast().asset(), changed.members().getFirst());
        } finally {
            meter.resume.complete(null);
        }
        var batch = await(running);
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(batch.allPublished(), batch::toString);
        assertEquals(COUNT, batch.published().size());
        assertEquals(3 * 45, meter.opens.get()); // Preview, confirmation, final rendering.
        assertEquals(1, meter.peak.get());
        clean(plan);

        var pageNumbers = new HashSet<Integer>();
        long totalBytes = 0;
        for (int i = 0; i < COUNT; i++) {
            var file = batch.files().get(i);
            assertEquals(i + 1, file.pageNumber());
            assertEquals(String.format(Locale.ROOT, "PanelWeft-成品-%04d.png", i + 1),
                    file.path().getFileName().toString());
            totalBytes += Files.size(file.path());
            var image = readPng(file.path());
            if (i % 2 == 0) checkFit(image, originals.get(i), 60, 1510);
            else {
                checkFit(image, originals.get(i), 60, 745);
                checkFit(image, originals.get(i - 1), 825, 745);
            }
            int[] band = image.getRGB(500, 1570, 200, 70, null, 0, 200);
            assertTrue(Arrays.stream(band).anyMatch(color -> (color & 0xffffff) != 0xfafbfc));
            assertTrue(pageNumbers.add(Arrays.hashCode(band)), "duplicate footer on page " + (i + 1));
        }
        assertEquals(COUNT, count("resource WHERE access='AVAILABLE'"));
        System.out.printf(Locale.ROOT, "PNG pages=%d slots=45 originals=%d largest=%dx%d output=1200x1700@150 "
                        + "bytes=%d reads=%d closes=%d maxLive=%d readHolds=0 exportHolds=0 "
                        + "heapSampleMiB=%d heapLimitMiB=%d preflightThroughPublishMs=%d%n",
                COUNT, originals.size(), largeWidth, largeWidth * 9 / 16, totalBytes, meter.opens.get(),
                meter.closed.get(), meter.peak.get(), meter.heap.get() / MIB, Runtime.getRuntime().maxMemory() / MIB,
                elapsed);
    }

    private static BufferedImage readPng(Path file) throws IOException {
        var reader = ImageIO.getImageReadersByFormatName("png").next();
        try (var input = ImageIO.createImageInputStream(file.toFile())) {
            reader.setInput(input);
            var root = (IIOMetadataNode) reader.getImageMetadata(0).getAsTree("javax_imageio_png_1.0");
            var scale = (IIOMetadataNode) root.getElementsByTagName("pHYs").item(0);
            assertEquals("meter", scale.getAttribute("unitSpecifier"));
            assertEquals("5906", scale.getAttribute("pixelsPerUnitXAxis"));
            assertEquals("5906", scale.getAttribute("pixelsPerUnitYAxis"));
            var image = reader.read(0);
            assertEquals(1200, image.getWidth());
            assertEquals(1700, image.getHeight());
            return image;
        } finally {
            reader.dispose();
        }
    }

    private static void checkFit(BufferedImage image, Art art, int top, int height) {
        double scale = Math.min(1080.0 / art.width(), (double) height / art.height());
        int width = (int) Math.round(art.width() * scale);
        int drawn = (int) Math.round(art.height() * scale);
        int left = (int) Math.round((1200 - width) / 2.0);
        int y = top + (int) Math.round((height - drawn) / 2.0);
        assertEquals(art.rgb(), image.getRGB(left + 1, y + 1) & 0xffffff);
        assertEquals(art.rgb(), image.getRGB(left + width - 2, y + drawn - 2) & 0xffffff);
        assertEquals(0xfafbfc, image.getRGB(left - 2, y + 1) & 0xffffff);
        assertEquals(0xfafbfc, image.getRGB(left + 1, y - 2) & 0xffffff);
    }

    @Test void occupiedDecodeBudgetStopsPublicationWithoutDamagingTheOriginalAndReleasesForRetry()
            throws Exception {
        var art = importArt(1, 1600, 900);
        page(1, single(art.ref()));
        var plan = plan();
        var readers = new ArrayList<ImageHandle>();
        try {
            var request = new ReadImage(art.resource(), ReadUse.ORIGINAL, null, null, null);
            for (int attempt = 0; attempt < 16; attempt++) {
                var read = await(runtime.resources().acquire(query(), request));
                if (read.status() != Status.OK) {
                    assertEquals(Code.RESOURCE_BUSY, read.problem().code());
                    break;
                }
                readers.add(read.value());
            }
            assertFalse(readers.isEmpty());
            var batch = await(exporter.publish(session, plan, Set.of()));
            assertEquals(Code.RESOURCE_BUSY, batch.failure().code());
            assertTrue(batch.failure().message().contains("第1页整页"));
            assertTrue(batch.leaseReleased());
            assertTrue(batch.published().isEmpty());
            assertFalse(Files.exists(plan.targets().getFirst().path()));
            assertEquals(0, count("resource_hold WHERE purpose='EXPORT'"));
            assertEquals(readers.size(), count("resource_hold WHERE purpose='READ'"));
            assertEquals(1, count("resource WHERE access='AVAILABLE' AND failure_round=0"));
        } finally {
            readers.forEach(ImageHandle::close);
        }
        // A fresh preview acquires the previously busy resource and queues a writer barrier after READ cleanup.
        var retry = plan();
        var batch = await(exporter.publish(session, retry, Set.of()));
        assertTrue(batch.allPublished());
        checkFit(readPng(batch.files().getFirst().path()), art, 60, 1510);
        clean(plan);
        clean(retry);
    }

    @Test void differentOriginalInTheSameLeaseCannotPassPreflightOrBeRendered() throws Exception {
        var first = importArt(1, 80, 60);
        var second = importArt(2, 80, 60);
        page(1, single(first.ref()));
        page(2, single(second.ref()));
        meter.substitute = second.resource();
        var rejected = await(preflight.preview(session, ALL));
        assertEquals(Status.FAILED, rejected.status());
        assertEquals(Code.RESOURCE_UNREADABLE, rejected.problem().code());
        assertTrue(rejected.problem().message().contains("第1页整页"));
        assertEquals(0, count("resource_hold WHERE purpose IN ('READ','EXPORT')"));

        meter.substitute = null;
        var plan = plan();
        meter.substitute = second.resource();
        var batch = await(exporter.publish(session, plan, Set.of()));
        assertEquals(Code.RESOURCE_UNREADABLE, batch.failure().code());
        assertTrue(batch.failure().message().contains("第1页整页"));
        assertTrue(batch.published().isEmpty());
        assertTrue(batch.leaseReleased());
        assertTrue(plan.targets().stream().noneMatch(target -> Files.exists(target.path())));
        clean(plan);
    }

    @Test void unusableDestinationNeverPublishesOrStrandsTheLease() throws Exception {
        page(1, single(importArt(1, 80, 60).ref()));
        // A project's exports directory is mandatory even during release of a frozen snapshot.
        // Inject a type change only into a user-selected destination outside the project.
        var dir = value(runtime.authorizeOutput(session, Files.createDirectory(home.resolve("外部成品"))));
        var preview = value(preflight.preview(session, ALL));
        var confirmation = value(preflight.confirm(session, ALL, preview, false));
        var moved = home.resolve("original-exports");
        Files.move(dir, moved);
        Files.writeString(dir, "existing data");
        var denied = await(runtime.authorizeOutput(session, dir));
        assertEquals(Status.FAILED, denied.status());
        assertEquals(Code.FORBIDDEN, denied.problem().code());
        var rejected = await(exporter.inspect(session, confirmation, PROFILE, List.of(dir.resolve("成品.png"))));
        assertEquals(Status.FAILED, rejected.status());
        assertEquals(Code.FORBIDDEN, rejected.problem().code());
        assertEquals("existing data", Files.readString(dir));
        assertEquals(0, count("resource_hold WHERE purpose IN ('READ','EXPORT')"));
        try (var files = Files.list(moved)) { assertTrue(files.findAny().isEmpty()); }

        // Exercise the default route as well. Use read-only permissions where supported.
        // Otherwise an occupied output name prevents file creation without changing the project layout.
        var exports = project.resolve("exports");
        var name = exports.resolve("PanelWeft-成品-0001.png");
        var permissions = Files.getFileStore(exports).supportsFileAttributeView("posix")
                ? Files.getPosixFilePermissions(exports) : null;
        var frozen = value(preflight.confirm(session, ALL, value(preflight.preview(session, ALL)), false));
        try {
            if (permissions != null) Files.setPosixFilePermissions(exports,
                    java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));
            if (Files.isWritable(exports)) Files.createDirectory(name);
            var failure = await(exporter.inspectDefault(session, frozen, PROFILE));
            assertEquals(Status.FAILED, failure.status());
            assertEquals(Code.FORBIDDEN, failure.problem().code());
            assertEquals(0, count("resource_hold WHERE purpose IN ('READ','EXPORT')"));
        } finally {
            if (permissions != null) Files.setPosixFilePermissions(exports, permissions);
            if (Files.isDirectory(name)) Files.delete(name);
        }
        try (var files = Files.list(exports)) { assertTrue(files.findAny().isEmpty()); }
    }

    /** Observe real acquired handles. The barrier is after acquisition and outside all transactions. */
    private static final class Meter implements ResourceService {
        private final ResourceService core;
        private final AtomicInteger opens = new AtomicInteger();
        private final AtomicInteger closed = new AtomicInteger();
        private final AtomicInteger live = new AtomicInteger();
        private final AtomicInteger peak = new AtomicInteger();
        private final AtomicLong heap = new AtomicLong();
        private final CompletableFuture<Void> held = new CompletableFuture<>();
        private final CompletableFuture<Void> resume = new CompletableFuture<>();
        private volatile boolean pauseNext;
        private volatile ResourceId substitute;

        Meter(ResourceService core) { this.core = core; }

        @Override public CompletionStage<Result<ImageHandle>> acquire(Query q, ReadImage request) {
            // Inject a valid same-size image from another page without forging a handle or bypassing Core.
            if (substitute != null) request = new ReadImage(substitute, request.use(), null, null, request.exportLease());
            return core.acquire(q, request).thenCompose(result -> {
                if (result.status() != Status.OK) return CompletableFuture.completedFuture(result);
                var handle = result.value();
                opens.incrementAndGet();
                peak.accumulateAndGet(live.incrementAndGet(), Math::max);
                var vm = Runtime.getRuntime();
                heap.accumulateAndGet(vm.totalMemory() - vm.freeMemory(), Math::max);
                ImageHandle tracked = new ImageHandle() {
                    @Override public ImageInfo info() { return handle.info(); }
                    @Override public InputStream stream() throws IOException { return handle.stream(); }
                    @Override public void close() {
                        handle.close();
                        closed.incrementAndGet();
                        live.decrementAndGet();
                    }
                };
                var delivered = new Result<>(Status.OK, tracked, null);
                if (!pauseNext) return CompletableFuture.completedFuture(delivered);
                pauseNext = false;
                held.complete(null);
                return resume.thenApply(ignored -> delivered);
            });
        }
        @Override public CompletionStage<Result<Unit>> releaseExport(Session s, UUID lease) {
            return core.releaseExport(s, lease);
        }
        @Override public CompletionStage<Result<ImageInfo>> inspect(Query q, ResourceId resource) {
            return core.inspect(q, resource);
        }
        @Override public CompletionStage<Result<PreparedImage>> prepare(Session s, Path file) {
            return core.prepare(s, file);
        }
        @Override public CompletionStage<Result<Unit>> release(Session s, PreparationId id) {
            return core.release(s, id);
        }
    }
}

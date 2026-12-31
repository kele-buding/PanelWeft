package org.panelweft.generation.page;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageInputStream;

import org.junit.jupiter.api.Test;
import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.Code;
import org.panelweft.api.ExportPage;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.ImageHandle;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.Media;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.PreparedImage;
import org.panelweft.api.PreparationId;
import org.panelweft.api.Query;
import org.panelweft.api.ReadImage;
import org.panelweft.api.ReadUse;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.api.VersionId;
import org.panelweft.api.ProjectId;

import static org.junit.jupiter.api.Assertions.*;

class PngPageRendererTest {
    private static final Session SESSION = new Session(new ProjectId(UUID.randomUUID()),
            new SessionId(UUID.randomUUID()));
    private static final PageRenderProfile PROFILE =
            new PageRenderProfile(300, 400, 10, 20, 30, "#ffffff", 20, 150);

    @Test
    void rendersStackedFrozenPageThroughExportLeaseAndClosesEveryHandle() throws Exception {
        ResourceStub resources = new ResourceStub();
        ResourceId topResource = new ResourceId(UUID.randomUUID());
        ResourceId bottomResource = new ResourceId(UUID.randomUUID());
        resources.add(topResource, png(40, 20, Color.RED), 40, 20, Access.AVAILABLE);
        resources.add(bottomResource, png(20, 40, Color.BLUE), 20, 40, Access.AVAILABLE);
        PageLayout layout = PageLayoutModel.stacked(ref(), ref());
        ExportPage page = new ExportPage(2, ref(), layout,
                List.of(topResource, bottomResource), List.of());
        UUID lease = UUID.randomUUID();
        ExportSnapshot snapshot = new ExportSnapshot(lease, SESSION, 9L, List.of(page), false);
        PngPageRenderer renderer = new PngPageRenderer(resources);

        var result = await(renderer.render(SESSION, snapshot, page, PROFILE));

        assertEquals(Status.OK, result.status());
        PngPageRenderer.RenderedPng rendered = result.value();
        assertEquals(2, rendered.number());
        assertEquals(300, rendered.width());
        assertEquals(400, rendered.height());
        assertEquals(2, resources.acquires.size());
        assertTrue(resources.acquires.stream().allMatch(request ->
                request.use() == ReadUse.EXPORT && lease.equals(request.exportLease())));
        assertTrue(resources.handles.stream().allMatch(handle -> handle.closed));
        assertEquals(0, resources.releaseCalls.get());
        BufferedImage png = ImageIO.read(new ByteArrayInputStream(rendered.bytes()));
        assertNotNull(png);
        assertEquals(300, png.getWidth());
        assertEquals(400, png.getHeight());
        Color top = new Color(png.getRGB(centerX(rendered, 0), centerY(rendered, 0)), true);
        Color bottom = new Color(png.getRGB(centerX(rendered, 1), centerY(rendered, 1)), true);
        assertTrue(top.getRed() > 200 && top.getBlue() < 80);
        assertTrue(bottom.getBlue() > 200 && bottom.getRed() < 80);
    }

    @Test
    void decodedDimensionsMustMatchImageInfoOrTheHandleIsClosedAndNoPngExists()
            throws Exception {
        ResourceStub resources = new ResourceStub();
        ResourceId resource = new ResourceId(UUID.randomUUID());
        resources.add(resource, png(30, 20, Color.RED), 31, 20, Access.AVAILABLE);
        ExportPage page = new ExportPage(1, ref(), PageLayoutModel.single(ref()),
                List.of(resource), List.of());
        ExportSnapshot snapshot = new ExportSnapshot(UUID.randomUUID(), SESSION, 1L,
                List.of(page), false);

        var result = await(new PngPageRenderer(resources).render(SESSION, snapshot, page, PROFILE));

        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.RESOURCE_UNREADABLE, result.problem().code());
        assertTrue(result.problem().message().contains("尺寸"));
        assertEquals(List.of(resource), resources.reinspected);
        assertTrue(resources.handles.getFirst().closed);
    }

    @Test
    void aLaterUnreadableOriginalClosesTheEarlierHandleAndAnAbsentPageAcquiresNothing()
            throws Exception {
        ResourceStub resources = new ResourceStub();
        ResourceId topResource = new ResourceId(UUID.randomUUID());
        ResourceId bottomResource = new ResourceId(UUID.randomUUID());
        resources.add(topResource, png(10, 10, Color.RED), 10, 10, Access.AVAILABLE);
        resources.missing.add(bottomResource);
        PageLayout layout = PageLayoutModel.stacked(ref(), ref());
        ExportPage page = new ExportPage(1, ref(), layout,
                List.of(topResource, bottomResource), List.of());
        ExportSnapshot snapshot = new ExportSnapshot(UUID.randomUUID(), SESSION, 1L,
                List.of(page), false);
        PngPageRenderer renderer = new PngPageRenderer(resources);

        var result = await(renderer.render(SESSION, snapshot, page, PROFILE));

        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.RESOURCE_UNREADABLE, result.problem().code());
        assertTrue(result.problem().message().contains("下格"));
        assertTrue(resources.handles.getFirst().closed);
        assertEquals(1, resources.handles.size());

        ExportPage other = new ExportPage(2, ref(), PageLayoutModel.single(ref()),
                List.of(new ResourceId(UUID.randomUUID())), List.of());
        int before = resources.acquires.size();
        var absent = await(renderer.render(SESSION, snapshot, other, PROFILE));
        assertEquals(Status.FAILED, absent.status());
        assertEquals(Code.INVALID_ARGUMENT, absent.problem().code());
        assertEquals(before, resources.acquires.size());
    }

    @Test
    void pageNumberLookupUsesTheSnapshotPageNumberNotListIndex() throws Exception {
        ResourceStub resources = new ResourceStub();
        ResourceId resource = new ResourceId(UUID.randomUUID());
        resources.add(resource, png(8, 8, Color.RED), 8, 8, Access.AVAILABLE);
        ExportPage only = new ExportPage(9, ref(), PageLayoutModel.single(ref()),
                List.of(resource), List.of());
        ExportSnapshot snapshot = new ExportSnapshot(UUID.randomUUID(), SESSION, 1L,
                List.of(only), false);
        PngPageRenderer renderer = new PngPageRenderer(resources);

        var found = await(renderer.render(SESSION, snapshot, 9, PROFILE));
        var missing = await(renderer.render(SESSION, snapshot, 1, PROFILE));

        assertEquals(Status.OK, found.status());
        assertEquals(9, found.value().number());
        assertEquals(Status.FAILED, missing.status());
        assertEquals(Code.INVALID_ARGUMENT, missing.problem().code());
    }

    @Test
    void cancelledRenderClosesLateHandleWithoutTakingTheCallersLease() throws Exception {
        ResourceStub resources = new ResourceStub();
        ResourceId id = new ResourceId(UUID.randomUUID());
        resources.add(id, png(8, 8, Color.RED), 8, 8, Access.AVAILABLE);
        resources.delayed = new CompletableFuture<>();
        var page = new ExportPage(1, ref(), PageLayoutModel.single(ref()), List.of(id), List.of());
        var snapshot = new ExportSnapshot(UUID.randomUUID(), SESSION, 1L, List.of(page), false);
        var reply = new PngPageRenderer(resources).render(SESSION, snapshot, page, PROFILE)
                .toCompletableFuture();
        assertTrue(reply.cancel(false));
        Handle handle = resources.handles.getFirst();
        assertTrue(resources.delayed.complete(PageResults.ok(handle)));
        assertTrue(handle.closed);
        assertEquals(0, resources.releaseCalls.get());
    }

    @Test
    void pngContainsTheProfileDpiAsPhysMetadata() throws Exception {
        ResourceStub resources = new ResourceStub();
        ResourceId resource = new ResourceId(UUID.randomUUID());
        resources.add(resource, png(8, 8, Color.RED), 8, 8, Access.AVAILABLE);
        ExportPage page = new ExportPage(1, ref(), PageLayoutModel.single(ref()),
                List.of(resource), List.of());
        ExportSnapshot snapshot = new ExportSnapshot(UUID.randomUUID(), SESSION, 1L,
                List.of(page), false);
        var rendered = await(new PngPageRenderer(resources).render(SESSION, snapshot, page,
                PROFILE)).value();
        ImageInputStream input = ImageIO.createImageInputStream(
                new ByteArrayInputStream(rendered.bytes()));
        assertNotNull(input);
        ImageReader reader = ImageIO.getImageReaders(input).next();
        try {
            reader.setInput(input);
            var root = (IIOMetadataNode) reader.getImageMetadata(0)
                    .getAsTree("javax_imageio_png_1.0");
            var physical = (IIOMetadataNode) root.getElementsByTagName("pHYs").item(0);
            assertNotNull(physical);
            assertEquals(String.valueOf(Math.round(PROFILE.dpi() / 0.0254)),
                    physical.getAttribute("pixelsPerUnitXAxis"));
            assertEquals(String.valueOf(Math.round(PROFILE.dpi() / 0.0254)),
                    physical.getAttribute("pixelsPerUnitYAxis"));
            assertEquals("meter", physical.getAttribute("unitSpecifier"));
        } finally {
            reader.dispose();
            input.close();
        }
    }

    private static int centerX(PngPageRenderer.RenderedPng rendered, int slot) {
        var box = rendered.geometry().slots().get(slot).image();
        return (int) Math.round(box.x() + box.width() / 2);
    }

    private static int centerY(PngPageRenderer.RenderedPng rendered, int slot) {
        var box = rendered.geometry().slots().get(slot).image();
        return (int) Math.round(box.y() + box.height() / 2);
    }

    private static Ref ref() {
        return new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
    }

    private static byte[] png(int width, int height, Color color) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(color);
            graphics.fillRect(0, 0, width, height);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", output));
        return output.toByteArray();
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private static final class ResourceStub implements ResourceService {
        final Map<ResourceId, Entry> entries = new HashMap<>();
        final java.util.Set<ResourceId> missing = new java.util.HashSet<>();
        final List<ReadImage> acquires = new ArrayList<>();
        final List<Handle> handles = new ArrayList<>();
        final AtomicInteger releaseCalls = new AtomicInteger();
        CompletableFuture<Result<ImageHandle>> delayed;
        final List<ResourceId> reinspected = new ArrayList<>();

        void add(ResourceId id, byte[] bytes, int width, int height, Access access) {
            entries.put(id, new Entry(bytes, new ImageInfo(id, Media.PNG, width, height,
                    access)));
        }

        @Override
        public CompletionStage<Result<ImageHandle>> acquire(Query query, ReadImage request) {
            acquires.add(request);
            if (missing.contains(request.id())) {
                return CompletableFuture.completedFuture(PageResults.failed(
                        Code.RESOURCE_UNREADABLE, "missing original"));
            }
            Entry entry = entries.get(request.id());
            if (entry == null) {
                return CompletableFuture.completedFuture(PageResults.failed(
                        Code.RESOURCE_UNREADABLE, "unknown original"));
            }
            Handle handle = new Handle(entry.info, entry.bytes);
            handles.add(handle);
            if (delayed != null) return delayed;
            return CompletableFuture.completedFuture(PageResults.ok(handle));
        }

        @Override
        public CompletionStage<Result<PreparedImage>> prepare(Session session, Path file) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<ImageInfo>> inspect(Query query, ResourceId id) {
            reinspected.add(id);
            return CompletableFuture.completedFuture(PageResults.ok(entries.get(id).info));
        }

        @Override
        public CompletionStage<Result<Unit>> release(Session session, PreparationId preparation) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> releaseExport(Session session, UUID lease) {
            releaseCalls.incrementAndGet();
            return CompletableFuture.completedFuture(PageResults.ok(Unit.DONE));
        }

        private record Entry(byte[] bytes, ImageInfo info) {}
    }

    private static final class Handle implements ImageHandle {
        private final ImageInfo info;
        private final byte[] bytes;
        boolean closed;

        Handle(ImageInfo info, byte[] bytes) {
            this.info = info;
            this.bytes = bytes;
        }

        @Override
        public ImageInfo info() {
            return info;
        }

        @Override
        public InputStream stream() {
            return new ByteArrayInputStream(bytes);
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}

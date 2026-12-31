package org.panelweft.generation.page;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.panelweft.api.Ability;
import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.ImageContent;
import org.panelweft.api.ImageHandle;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.Kind;
import org.panelweft.api.Media;
import org.panelweft.api.Origin;
import org.panelweft.api.Position;
import org.panelweft.api.ProjectId;
import org.panelweft.api.ReadImage;
import org.panelweft.api.ReadUse;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.Status;
import org.panelweft.api.VersionId;
import org.panelweft.api.VersionInfo;

import static org.junit.jupiter.api.Assertions.*;

class PagePreviewLoaderTest {
    private static final Instant NOW = Instant.parse("2026-12-30T00:00:00Z");
    private static final Session SESSION = new Session(new ProjectId(UUID.randomUUID()),
            new SessionId(UUID.randomUUID()));
    private static final PageRenderProfile PROFILE =
            new PageRenderProfile(1200, 1700, 60, 20, 70, "#fafbfc", 32, 150);

    @Test
    void stackedPreviewLoadsBothFramesThroughAcquireAndClosesHandles() {
        Ref top = frameRef();
        Ref bottom = frameRef();
        ResourceId topResource = new ResourceId(UUID.randomUUID());
        ResourceId bottomResource = new ResourceId(UUID.randomUUID());
        var queries = new QueryStub();
        queries.details.put(top, PageResults.ok(frameDetail(top, topResource, Access.AVAILABLE)));
        queries.details.put(bottom,
                PageResults.ok(frameDetail(bottom, bottomResource, Access.AVAILABLE)));
        var resources = new ResourceStub();
        var topHandle = resources.add(topResource, Access.AVAILABLE, 800, 600,
                new byte[]{1, 2, 3});
        var bottomHandle = resources.add(bottomResource, Access.AVAILABLE, 300, 1200,
                new byte[]{4, 5});
        var loader = new PagePreviewLoader(queries.proxy, resources.proxy);

        var result = await(loader.load(SESSION, PageLayoutModel.stacked(top, bottom), PROFILE));

        assertEquals(Status.OK, result.status());
        var loaded = result.value();
        assertArrayEquals(new byte[]{1, 2, 3},
                loaded.images().get(Position.TOP).bytes());
        assertArrayEquals(new byte[]{4, 5},
                loaded.images().get(Position.BOTTOM).bytes());
        assertEquals(Position.TOP, loaded.geometry().slots().get(0).position());
        assertEquals(Position.BOTTOM, loaded.geometry().slots().get(1).position());
        assertEquals(2, resources.acquires.size());
        assertTrue(resources.acquires.stream().allMatch(image ->
                image.use() == ReadUse.PREVIEW && image.exportLease() == null));
        assertTrue(topHandle.closed && bottomHandle.closed);
    }

    @Test
    void blankSlotsSkipDetailAndAcquire() {
        Ref top = frameRef();
        ResourceId resource = new ResourceId(UUID.randomUUID());
        var queries = new QueryStub();
        queries.details.put(top, PageResults.ok(frameDetail(top, resource, Access.AVAILABLE)));
        var resources = new ResourceStub();
        resources.add(resource, Access.AVAILABLE, 800, 600, new byte[]{1});
        var loader = new PagePreviewLoader(queries.proxy, resources.proxy);

        var result = await(loader.load(SESSION, PageLayoutModel.stacked(top, null), PROFILE));

        assertEquals(Status.OK, result.status());
        assertEquals(1, queries.detailCalls.get());
        assertEquals(1, resources.acquires.size());
        assertNull(result.value().geometry().slots().get(1).image());
        assertFalse(result.value().images().containsKey(Position.BOTTOM));
    }

    @Test
    void unavailableResourceFailsAfterClosingThePriorHandle() {
        Ref top = frameRef();
        Ref bottom = frameRef();
        ResourceId topResource = new ResourceId(UUID.randomUUID());
        ResourceId bottomResource = new ResourceId(UUID.randomUUID());
        var queries = new QueryStub();
        queries.details.put(top, PageResults.ok(frameDetail(top, topResource, Access.AVAILABLE)));
        queries.details.put(bottom,
                PageResults.ok(frameDetail(bottom, bottomResource, Access.AVAILABLE)));
        var resources = new ResourceStub();
        var topHandle = resources.add(topResource, Access.AVAILABLE, 800, 600, new byte[]{1});
        resources.add(bottomResource, Access.MISSING, 800, 600, new byte[]{2});
        var loader = new PagePreviewLoader(queries.proxy, resources.proxy);

        var result = await(loader.load(SESSION, PageLayoutModel.stacked(top, bottom), PROFILE));

        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.RESOURCE_UNREADABLE, result.problem().code());
        assertTrue(topHandle.closed);
    }

    private static Ref frameRef() {
        return new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
    }

    private static Detail frameDetail(Ref frame, ResourceId resource, Access access) {
        VersionInfo info = new VersionInfo(frame, 1, frame, 1, true, Origin.MANUAL, NOW,
                null, null, null, access, new Ability(true, true, true));
        return new Detail(info, Kind.FRAME, "frame", new ImageContent(resource),
                List.of(), List.of(), List.of(), null, 0);
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private static final class QueryStub {
        final Map<Ref, Result<Detail>> details = new HashMap<>();
        final AtomicInteger detailCalls = new AtomicInteger();
        final AssetQueryService proxy = (AssetQueryService) Proxy.newProxyInstance(
                AssetQueryService.class.getClassLoader(),
                new Class<?>[]{AssetQueryService.class}, (self, method, args) -> {
                    if (method.getName().equals("detail")) {
                        detailCalls.incrementAndGet();
                        return CompletableFuture.completedFuture(details.getOrDefault((Ref) args[1],
                                PageResults.failed(Code.VERSION_MISSING, "missing frame")));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class ResourceStub {
        final Map<ResourceId, ImageInfo> infos = new HashMap<>();
        final Map<ResourceId, byte[]> bytes = new HashMap<>();
        final Map<ResourceId, Handle> handles = new HashMap<>();
        final List<ReadImage> acquires = new ArrayList<>();
        final ResourceService proxy = (ResourceService) Proxy.newProxyInstance(
                ResourceService.class.getClassLoader(),
                new Class<?>[]{ResourceService.class}, (self, method, args) -> {
                    if (method.getName().equals("acquire")) {
                        ReadImage request = (ReadImage) args[1];
                        acquires.add(request);
                        Handle handle = handles.get(request.id());
                        if (handle == null) {
                            return CompletableFuture.completedFuture(
                                    PageResults.failed(Code.RESOURCE_UNREADABLE,
                                            "no fake image"));
                        }
                        return CompletableFuture.completedFuture(PageResults.ok(handle));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });

        Handle add(ResourceId resource, Access access, int width, int height, byte[] data) {
            infos.put(resource, new ImageInfo(resource, Media.PNG, width, height, access));
            bytes.put(resource, data);
            Handle handle = new Handle(infos.get(resource), data);
            handles.put(resource, handle);
            return handle;
        }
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

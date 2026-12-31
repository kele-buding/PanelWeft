package org.panelweft.generation.page;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.junit.jupiter.api.Test;
import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Code;
import org.panelweft.api.ExportPage;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.ImageHandle;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.Issue;
import org.panelweft.api.IssueKind;
import org.panelweft.api.IssueState;
import org.panelweft.api.Media;
import org.panelweft.api.PageLayout;
import org.panelweft.api.PageRange;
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
import org.panelweft.api.Unit;
import org.panelweft.api.VersionId;

import static org.junit.jupiter.api.Assertions.*;

class ExportPreflightServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-30T00:00:00Z");
    private static final Session SESSION = new Session(new ProjectId(UUID.randomUUID()),
            new SessionId(UUID.randomUUID()));
    private static final PageRange ALL = new PageRange(null, null);

    @Test
    void previewAcquiresEveryOriginalWithTheLeaseClosesHandlesAndReleasesLease() {
        Scenario s = scenario();
        var queries = new FreezeStub();
        UUID lease = UUID.randomUUID();
        queries.results.add(PageResults.ok(s.snapshot(lease, 10, false,
                List.of(s.unresolved))));
        var resources = new ResourceStub();
        resources.add(s.topResource, Access.AVAILABLE);
        resources.add(s.bottomResource, Access.AVAILABLE);
        var service = new ExportPreflightService(queries.proxy, resources.proxy);

        var result = await(service.preview(SESSION, ALL));

        assertEquals(Status.OK, result.status());
        ExportFingerprint fingerprint = result.value();
        assertEquals(ALL, fingerprint.range());
        assertEquals(10L, fingerprint.orderRevision());
        assertFalse(fingerprint.sampleRequired());
        assertEquals(1, fingerprint.pages().size());
        assertEquals(s.pageRef, fingerprint.pages().getFirst().page());
        assertEquals(s.layout, fingerprint.pages().getFirst().layout());
        assertEquals(List.of(s.topResource, s.bottomResource),
                fingerprint.pages().getFirst().originals());
        assertEquals(1, fingerprint.pages().getFirst().unresolved().size());
        assertEquals(7L,
                fingerprint.pages().getFirst().unresolved().getFirst().revision());

        assertEquals(2, resources.acquires.size());
        assertTrue(resources.acquires.stream().allMatch(request ->
                request.use() == ReadUse.EXPORT && lease.equals(request.exportLease())));
        assertEquals(2, resources.handles.size());
        assertTrue(resources.handles.stream().allMatch(handle -> handle.closed));
        assertEquals(List.of(lease), resources.released);
    }

    @Test
    void previewRejectsEmptySlotAndStillReleasesItsLease() {
        Scenario s = scenario();
        var queries = new FreezeStub();
        UUID lease = UUID.randomUUID();
        PageLayout stackedWithEmpty = PageLayoutModel.stacked(s.topFrame, null);
        ExportPage page = new ExportPage(1, s.pageRef, stackedWithEmpty,
                List.of(s.topResource, s.bottomResource), List.of());
        queries.results.add(PageResults.ok(new ExportSnapshot(lease, SESSION, 1,
                List.of(page), false)));
        var resources = new ResourceStub();
        var service = new ExportPreflightService(queries.proxy, resources.proxy);

        var result = await(service.preview(SESSION, ALL));

        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.RESOURCE_UNREADABLE, result.problem().code());
        assertTrue(result.problem().message().contains("第1页"));
        assertTrue(result.problem().message().contains("下格"));
        assertEquals(0, resources.acquires.size());
        assertEquals(List.of(lease), resources.released);
    }

    @Test
    void previewLocatesAnUnavailableOriginalClosesPriorHandleAndReleasesLease() {
        Scenario s = scenario();
        var queries = new FreezeStub();
        UUID lease = UUID.randomUUID();
        queries.results.add(PageResults.ok(s.snapshot(lease, 10, false, List.of())));
        var resources = new ResourceStub();
        resources.add(s.topResource, Access.AVAILABLE);
        resources.busy.add(s.bottomResource);
        var service = new ExportPreflightService(queries.proxy, resources.proxy);

        var result = await(service.preview(SESSION, new PageRange(null, null)));

        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.RESOURCE_BUSY, result.problem().code());
        assertTrue(result.problem().message().contains("下格"));
        assertEquals(1, resources.handles.size());
        assertTrue(resources.handles.getFirst().closed);
        assertEquals(List.of(lease), resources.released);
    }

    @Test
    void confirmRequiresSampleConsentAndReleasesEveryRejectedLease() {
        Scenario s = scenario();
        var queries = new FreezeStub();
        UUID firstLease = UUID.randomUUID();
        UUID rejectedLease = UUID.randomUUID();
        queries.results.add(PageResults.ok(s.snapshot(firstLease, 10, true, List.of())));
        queries.results.add(PageResults.ok(s.snapshot(rejectedLease, 10, true, List.of())));
        var resources = new ResourceStub();
        resources.add(s.topResource, Access.AVAILABLE);
        resources.add(s.bottomResource, Access.AVAILABLE);
        var service = new ExportPreflightService(queries.proxy, resources.proxy);
        ExportFingerprint fingerprint = await(service.preview(SESSION, ALL)).value();

        var rejected = await(service.confirm(SESSION, ALL, fingerprint, false));

        assertEquals(Status.FAILED, rejected.status());
        assertEquals(Code.STATE_CONFLICT, rejected.problem().code());
        assertTrue(rejected.problem().message().contains("样稿"));
        assertEquals(List.of(firstLease, rejectedLease), resources.released);
        assertTrue(resources.handles.stream().allMatch(handle -> handle.closed));
    }

    @Test
    void confirmRejectsAChangedFingerprintWithCheckAndReleasesItsNewLease() {
        Scenario s = scenario();
        var queries = new FreezeStub();
        UUID firstLease = UUID.randomUUID();
        UUID secondLease = UUID.randomUUID();
        queries.results.add(PageResults.ok(s.snapshot(firstLease, 10, false, List.of())));
        queries.results.add(PageResults.ok(s.snapshot(secondLease, 11, false, List.of())));
        var resources = new ResourceStub();
        resources.add(s.topResource, Access.AVAILABLE);
        resources.add(s.bottomResource, Access.AVAILABLE);
        var service = new ExportPreflightService(queries.proxy, resources.proxy);
        ExportFingerprint fingerprint = await(service.preview(SESSION, ALL)).value();
        int acquiresAfterPreview = resources.acquires.size();

        var result = await(service.confirm(SESSION, ALL, fingerprint, false));

        assertEquals(Status.CHECK, result.status());
        assertEquals(Code.VERSION_CONFLICT, result.problem().code());
        assertEquals(acquiresAfterPreview, resources.acquires.size());
        assertEquals(List.of(firstLease, secondLease), resources.released);
    }

    @Test
    void confirmAfterMatchingFreezeHoldsTheLeaseUntilTheCallerReleasesIt() {
        Scenario s = scenario();
        var queries = new FreezeStub();
        UUID firstLease = UUID.randomUUID();
        UUID keptLease = UUID.randomUUID();
        queries.results.add(PageResults.ok(s.snapshot(firstLease, 10, false, List.of())));
        queries.results.add(PageResults.ok(s.snapshot(keptLease, 10, false, List.of())));
        var resources = new ResourceStub();
        resources.add(s.topResource, Access.AVAILABLE);
        resources.add(s.bottomResource, Access.AVAILABLE);
        var service = new ExportPreflightService(queries.proxy, resources.proxy);
        ExportFingerprint fingerprint = await(service.preview(SESSION, ALL)).value();

        var confirmed = await(service.confirm(SESSION, ALL, fingerprint, false));

        assertEquals(Status.OK, confirmed.status());
        assertEquals(keptLease, confirmed.value().snapshot().lease());
        assertEquals(1, resources.released.size());
        assertTrue(resources.released.contains(firstLease));
        assertFalse(resources.released.contains(keptLease));
        assertTrue(resources.handles.stream().allMatch(handle -> handle.closed));

        var kept = await(service.releaseConfirmation(SESSION, confirmed.value()));
        assertEquals(Status.OK, kept.status());
        assertEquals(List.of(firstLease, keptLease), resources.released);
    }

    @Test
    void cancelledPreviewAndConfirmationReturnLateFreezeToItsOriginalSession() {
        for (boolean confirm : List.of(false, true)) {
            var s = scenario();
            var frozen = s.snapshot(UUID.randomUUID(), 2, false, List.of());
            var queries = new FreezeStub();
            queries.deferred = new CompletableFuture<>();
            var resources = new ResourceStub();
            resources.add(s.topResource, Access.AVAILABLE);
            resources.add(s.bottomResource, Access.AVAILABLE);
            var service = new ExportPreflightService(queries.proxy, resources.proxy);
            var reply = (confirm ? service.confirm(SESSION, ALL, ExportFingerprint.of(ALL, frozen), false)
                    : service.preview(SESSION, ALL)).toCompletableFuture();
            assertTrue(reply.cancel(false));
            assertTrue(queries.deferred.complete(PageResults.ok(frozen)));
            assertEquals(List.of(frozen.lease()), resources.released);
            assertEquals(List.of(SESSION), resources.releaseSessions);
            assertTrue(resources.handles.stream().allMatch(handle -> handle.closed));
        }
    }

    @Test
    void closingWindowDuringImageCheckClosesLateHandleThenReleasesLease() {
        for (boolean confirm : List.of(true, false)) {
            var s = scenario();
            var frozen = s.snapshot(UUID.randomUUID(), 2, false, List.of());
            var queries = new FreezeStub();
            queries.results.add(PageResults.ok(frozen));
            var resources = new ResourceStub();
            resources.add(s.topResource, Access.AVAILABLE);
            resources.add(s.bottomResource, Access.AVAILABLE);
            resources.deferred = new CompletableFuture<>();
            var service = new ExportPreflightService(queries.proxy, resources.proxy);
            var reply = (confirm ? service.confirm(SESSION, ALL, ExportFingerprint.of(ALL, frozen), false)
                    : service.preview(SESSION, ALL)).toCompletableFuture();
            assertTrue(reply.cancel(false));
            assertTrue(resources.released.isEmpty());
            assertTrue(resources.deferred.complete(PageResults.ok(resources.handles.getFirst())));
            assertTrue(resources.handles.stream().allMatch(handle -> handle.closed));
            assertEquals(List.of(frozen.lease()), resources.released);
            assertEquals(List.of(SESSION), resources.releaseSessions);
        }
    }

    @Test
    void confirmationBelongsToOneSessionAndMayOnlyBeReleasedOnce() {
        var s = scenario();
        var frozen = s.snapshot(UUID.randomUUID(), 2, false, List.of());
        var resources = new ResourceStub();
        var service = new ExportPreflightService(new FreezeStub().proxy, resources.proxy);
        var confirmation = new ExportConfirmation(frozen, ExportFingerprint.of(ALL, frozen), false);
        var other = new Session(SESSION.project(), new SessionId(UUID.randomUUID()));
        assertEquals(Code.SESSION_INVALID, await(service.releaseConfirmation(other, confirmation)).problem().code());
        assertTrue(resources.released.isEmpty());
        assertEquals(Status.OK, await(service.releaseConfirmation(SESSION, confirmation)).status());
        assertEquals(Status.FAILED, await(service.releaseConfirmation(SESSION, confirmation)).status());
        assertEquals(List.of(frozen.lease()), resources.released);
    }

    @Test
    void oldSnapshotCannotBeAdoptedOrReleasedByAnotherSession() {
        var old = scenario().snapshot(UUID.randomUUID(), 2, false, List.of());
        var queries = new FreezeStub();
        queries.deferred = new CompletableFuture<>();
        var resources = new ResourceStub();
        var service = new ExportPreflightService(queries.proxy, resources.proxy);
        var newSession = new Session(new ProjectId(UUID.randomUUID()), new SessionId(UUID.randomUUID()));
        var reply = service.preview(newSession, ALL);
        queries.deferred.complete(PageResults.ok(old));
        assertEquals(Code.SESSION_INVALID, await(reply).problem().code());
        assertTrue(resources.released.isEmpty());
        assertTrue(resources.acquires.isEmpty());
    }

    @Test
    void exceptionalAcquireAndReleaseFailureKeepBothProblems() {
        var frozen = scenario().snapshot(UUID.randomUUID(), 2, false, List.of());
        var queries = new FreezeStub();
        queries.results.add(PageResults.ok(frozen));
        var resources = new ResourceStub();
        resources.failAcquire = true;
        resources.failRelease = true;
        var service = new ExportPreflightService(queries.proxy, resources.proxy);
        var result = await(service.confirm(SESSION, ALL, ExportFingerprint.of(ALL, frozen), false));
        assertEquals(Code.RESOURCE_UNREADABLE, result.problem().code());
        assertTrue(result.problem().message().contains("上格"));
        assertTrue(result.problem().message().contains("lease error"));
        assertEquals(List.of(frozen.lease()), resources.released);
    }

    private static Scenario scenario() {
        Ref pageRef = new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
        Ref topFrame = new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
        Ref bottomFrame = new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
        ResourceId topResource = new ResourceId(UUID.randomUUID());
        ResourceId bottomResource = new ResourceId(UUID.randomUUID());
        Issue unresolved = new Issue(UUID.randomUUID(), 7L, IssueKind.DISABLED, IssueState.OPEN,
                pageRef, topFrame, null, null, List.of("TOP"), List.of());
        return new Scenario(pageRef, topFrame, bottomFrame, topResource, bottomResource,
                PageLayoutModel.stacked(topFrame, bottomFrame), unresolved);
    }

    private record Scenario(Ref pageRef, Ref topFrame, Ref bottomFrame, ResourceId topResource,
                            ResourceId bottomResource, PageLayout layout, Issue unresolved) {
        ExportSnapshot snapshot(UUID lease, long orderRevision, boolean sampleRequired,
                                List<Issue> unresolvedIssues) {
            return new ExportSnapshot(lease, SESSION, orderRevision,
                    List.of(new ExportPage(1, pageRef, layout,
                            List.of(topResource, bottomResource), unresolvedIssues)),
                    sampleRequired);
        }
    }

    private static final class FreezeStub {
        final Deque<Result<ExportSnapshot>> results = new ArrayDeque<>();
        final List<PageRange> ranges = new ArrayList<>();
        int freezeCalls;
        CompletableFuture<Result<ExportSnapshot>> deferred;
        final AssetQueryService proxy = (AssetQueryService) Proxy.newProxyInstance(
                AssetQueryService.class.getClassLoader(),
                new Class<?>[]{AssetQueryService.class}, (self, method, args) -> {
                    if (method.getName().equals("freezeExport")) {
                        freezeCalls++;
                        ranges.add((PageRange) args[1]);
                        if (deferred != null) return deferred;
                        if (results.isEmpty()) {
                            throw new IllegalStateException("no scripted freeze result");
                        }
                        return CompletableFuture.completedFuture(results.removeFirst());
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class ResourceStub {
        final Map<ResourceId, ImageInfo> infos = new HashMap<>();
        final List<ReadImage> acquires = new ArrayList<>();
        final List<Handle> handles = new ArrayList<>();
        final List<UUID> released = new ArrayList<>();
        final List<Session> releaseSessions = new ArrayList<>();
        CompletableFuture<Result<ImageHandle>> deferred;
        boolean failAcquire;
        boolean failRelease;
        final java.util.Set<ResourceId> busy = new java.util.HashSet<>();
        final ResourceService proxy = (ResourceService) Proxy.newProxyInstance(
                ResourceService.class.getClassLoader(),
                new Class<?>[]{ResourceService.class}, (self, method, args) -> {
                    if (method.getName().equals("acquire")) {
                        ReadImage request = (ReadImage) args[1];
                        acquires.add(request);
                        if (failAcquire) return CompletableFuture.failedFuture(new IllegalStateException());
                        if (busy.contains(request.id())) {
                            return CompletableFuture.completedFuture(PageResults.failed(
                                    Code.RESOURCE_BUSY, "export budget busy"));
                        }
                        ImageInfo info = infos.get(request.id());
                        if (info == null) {
                            return CompletableFuture.completedFuture(PageResults.failed(
                                    Code.RESOURCE_UNREADABLE, "missing original"));
                        }
                        Handle handle = new Handle(info);
                        handles.add(handle);
                        if (deferred != null && handles.size() == 1) return deferred;
                        return CompletableFuture.completedFuture(PageResults.ok(handle));
                    }
                    if (method.getName().equals("releaseExport")) {
                        released.add((UUID) args[1]);
                        releaseSessions.add((Session) args[0]);
                        if (failRelease) return CompletableFuture.completedFuture(
                                PageResults.failed(Code.PERSISTENCE_ERROR, "lease error"));
                        return CompletableFuture.completedFuture(PageResults.ok(Unit.DONE));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });

        void add(ResourceId resource, Access access) {
            infos.put(resource, new ImageInfo(resource, Media.PNG, 8, 8, access));
        }
    }

    private static final class Handle implements ImageHandle {
        private final ImageInfo info;
        boolean closed;

        Handle(ImageInfo info) {
            this.info = info;
        }

        @Override
        public ImageInfo info() {
            return info;
        }

        @Override
        public InputStream stream() {
            return new ByteArrayInputStream(new byte[]{1, 2, 3});
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }
}

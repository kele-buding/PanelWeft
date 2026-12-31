package org.panelweft.generation.page;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.Code;
import org.panelweft.api.ExportPage;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.ImageHandle;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.Media;
import org.panelweft.api.OutputTarget;
import org.panelweft.api.PageRange;
import org.panelweft.api.PlatformInfo;
import org.panelweft.api.PlatformService;
import org.panelweft.api.PreparationId;
import org.panelweft.api.PreparedImage;
import org.panelweft.api.Query;
import org.panelweft.api.ReadImage;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.ServiceSetting;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.api.VersionId;
import org.panelweft.api.ProjectId;

import static org.junit.jupiter.api.Assertions.*;

class ExportServiceTest {
    private static final Session SESSION = new Session(new ProjectId(UUID.randomUUID()),
            new SessionId(UUID.randomUUID()));
    private static final PageRenderProfile PROFILE =
            new PageRenderProfile(300, 400, 10, 20, 30, "#ffffff", 20, 150);

    @TempDir
    Path temp;

    @Test
    void inspectDefaultThenPublishWritesEveryPageAndReportsEachFile() throws Exception {
        Fixture f = fixture(2);

        var inspected = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE));

        assertEquals(Status.OK, inspected.status());
        ExportPlan plan = inspected.value();
        assertEquals(2, plan.targets().size());
        assertEquals(f.root.resolve("PanelWeft-成品-0001.png"),
                plan.targets().getFirst().path());
        assertEquals(f.root.resolve("PanelWeft-成品-0002.png"),
                plan.targets().getLast().path());
        assertEquals(List.of(f.root.resolve("PanelWeft-成品-0001.png"),
                f.root.resolve("PanelWeft-成品-0002.png")), f.platform.inspected);
        assertTrue(Files.exists(plan.targets().getFirst().seen().temporary()));

        ExportBatch batch = await(f.service.publish(SESSION, plan, java.util.Set.of()));

        assertTrue(batch.allPublished());
        assertNull(batch.failure());
        assertTrue(batch.leaseReleased());
        assertEquals(List.of(ExportBatch.FileState.PUBLISHED, ExportBatch.FileState.PUBLISHED),
                batch.files().stream().map(ExportBatch.FileOutcome::state).toList());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
        for (ExportPlan.Target target : plan.targets()) {
            assertTrue(Files.exists(target.path()));
            BufferedImage image = ImageIO.read(target.path().toFile());
            assertEquals(300, image.getWidth());
            assertEquals(400, image.getHeight());
            assertFalse(Files.exists(target.seen().temporary()));
        }
        assertEquals(List.of(false, false), f.platform.publishOverwriteFlags);
    }

    @Test
    void existingTargetWithoutMatchingStampConfirmationRejectsAllWithoutChangingBytes()
            throws Exception {
        Fixture f = fixture(1);
        Path target = f.root.resolve("PanelWeft-成品-0001.png");
        byte[] old = new byte[]{1, 2, 3, 4};
        Files.write(target, old);
        ExportPlan plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        assertTrue(plan.targets().getFirst().seen().exists());

        ExportBatch batch = await(f.service.publish(SESSION, plan, java.util.Set.of()));

        assertFalse(batch.allPublished());
        assertEquals(Code.FORBIDDEN, batch.failure().code());
        assertTrue(batch.leaseReleased());
        assertEquals(ExportBatch.FileState.NOT_PUBLISHED, batch.files().getFirst().state());
        assertArrayEquals(old, Files.readAllBytes(target));
        assertTrue(f.platform.attempted.isEmpty());
        assertFalse(Files.exists(plan.targets().getFirst().seen().temporary()));
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void confirmedOverwriteStampReplacesTheSeenTarget() throws Exception {
        Fixture f = fixture(1);
        Path target = f.root.resolve("PanelWeft-成品-0001.png");
        byte[] old = new byte[]{9, 9, 9};
        Files.write(target, old);
        ExportPlan plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();

        ExportBatch batch = await(f.service.publish(SESSION, plan,
                java.util.Set.of(plan.targets().getFirst().seen().stamp())));

        assertTrue(batch.allPublished());
        assertFalse(java.util.Arrays.equals(old, Files.readAllBytes(target)));
        assertEquals(List.of(true), f.platform.publishOverwriteFlags);
        assertEquals(300, ImageIO.read(target.toFile()).getWidth());
    }

    @Test
    void renderFailureAbortsTheWholeBatchAndReleasesTemporariesAndLease() throws Exception {
        Fixture f = fixture(2);
        ResourceId bottom = f.snapshot.pages().get(1).originals().getFirst();
        f.resources.remove(bottom);
        ExportPlan plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();

        ExportBatch batch = await(f.service.publish(SESSION, plan, java.util.Set.of()));

        assertFalse(batch.allPublished());
        assertEquals(Code.RESOURCE_UNREADABLE, batch.failure().code());
        assertTrue(batch.leaseReleased());
        assertEquals(ExportBatch.FileState.NOT_PUBLISHED, batch.files().get(0).state());
        assertEquals(ExportBatch.FileState.FAILED, batch.files().get(1).state());
        assertTrue(f.platform.attempted.isEmpty());
        assertTrue(plan.targets().stream().noneMatch(target -> Files.exists(target.path())));
        assertTrue(plan.targets().stream().noneMatch(target ->
                Files.exists(target.seen().temporary())));
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void secondPublishFailureReportsPublishedFailedAndNotPublishedPerFile() throws Exception {
        Fixture f = fixture(3);
        ExportPlan plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        Path second = plan.targets().get(1).path();
        f.platform.publishResponses.put(second,
                PageResults.failed(Code.STATE_CONFLICT, "target stamp changed"));

        ExportBatch batch = await(f.service.publish(SESSION, plan, java.util.Set.of()));

        assertFalse(batch.allPublished());
        assertEquals(Code.STATE_CONFLICT, batch.failure().code());
        assertEquals(List.of(ExportBatch.FileState.PUBLISHED, ExportBatch.FileState.FAILED,
                        ExportBatch.FileState.NOT_PUBLISHED),
                batch.files().stream().map(ExportBatch.FileOutcome::state).toList());
        assertEquals(Code.CANCELLED, batch.files().get(2).problem().code());
        assertEquals(2, f.platform.attempted.size());
        assertTrue(Files.exists(plan.targets().get(0).path()));
        assertFalse(Files.exists(plan.targets().get(1).path()));
        assertFalse(Files.exists(plan.targets().get(2).path()));
        assertFalse(Files.exists(plan.targets().get(1).seen().temporary()));
        assertFalse(Files.exists(plan.targets().get(2).seen().temporary()));
        assertEquals(2, f.platform.abandoned.size());
        assertTrue(batch.leaseReleased());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void unknownPublishStopsTheBatchButLeavesItsSeenForReconciliation() throws Exception {
        Fixture f = fixture(2);
        ExportPlan plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        f.platform.publishResponses.put(plan.targets().get(1).path(),
                PageResults.unknown("publish response lost"));

        ExportBatch batch = await(f.service.publish(SESSION, plan, java.util.Set.of()));

        assertFalse(batch.allPublished());
        assertEquals(ExportBatch.FileState.PUBLISHED, batch.files().get(0).state());
        assertEquals(ExportBatch.FileState.UNKNOWN, batch.files().get(1).state());
        assertTrue(batch.leaseReleased());
        assertTrue(Files.exists(plan.targets().get(1).seen().temporary()));
        assertTrue(f.platform.abandoned.isEmpty());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void cancelledBeforePublishAbandonsAllTemporariesWithoutCallingPublish() throws Exception {
        Fixture f = fixture(2);
        ExportPlan plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();

        ExportBatch batch = await(f.service.publish(SESSION, plan, java.util.Set.of(), () -> true));

        assertFalse(batch.allPublished());
        assertEquals(Code.CANCELLED, batch.failure().code());
        assertEquals(List.of(ExportBatch.FileState.NOT_PUBLISHED,
                        ExportBatch.FileState.NOT_PUBLISHED),
                batch.files().stream().map(ExportBatch.FileOutcome::state).toList());
        assertTrue(f.platform.attempted.isEmpty());
        assertEquals(2, f.platform.abandoned.size());
        assertTrue(plan.targets().stream().noneMatch(target ->
                Files.exists(target.seen().temporary())));
        assertTrue(batch.leaseReleased());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void cancelAfterFirstPublishKeepsThatFileAndAbandonsOnlyRemainingTemporaries()
            throws Exception {
        Fixture f = fixture(3);
        ExportPlan plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        AtomicBoolean cancelled = new AtomicBoolean();
        f.platform.afterPublishSuccess = () -> cancelled.set(true);

        ExportBatch batch = await(f.service.publish(SESSION, plan, java.util.Set.of(),
                cancelled::get));

        assertFalse(batch.allPublished());
        assertEquals(Code.CANCELLED, batch.failure().code());
        assertEquals(List.of(ExportBatch.FileState.PUBLISHED, ExportBatch.FileState.NOT_PUBLISHED,
                        ExportBatch.FileState.NOT_PUBLISHED),
                batch.files().stream().map(ExportBatch.FileOutcome::state).toList());
        assertEquals(1, f.platform.attempted.size());
        assertTrue(Files.exists(plan.targets().get(0).path()));
        assertFalse(Files.exists(plan.targets().get(1).path()));
        assertFalse(Files.exists(plan.targets().get(2).path()));
        assertEquals(2, f.platform.abandoned.size());
        assertTrue(batch.leaseReleased());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void cancelAbandonsEveryTemporaryAndReleasesTheLease() throws Exception {
        Fixture f = fixture(2);
        ExportPlan plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();

        var cancelled = await(f.service.cancel(SESSION, plan));

        assertEquals(Status.OK, cancelled.status());
        assertTrue(plan.targets().stream().noneMatch(target ->
                Files.exists(target.seen().temporary())));
        assertEquals(2, f.platform.abandoned.size());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void failedInspectionAbandonsEarlierGrantsAndReleasesTheLease() throws Exception {
        Fixture f = fixture(2);
        f.platform.failInspectAt = 2;

        var inspected = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE));

        assertEquals(Status.FAILED, inspected.status());
        assertEquals(Code.FORBIDDEN, inspected.problem().code());
        assertEquals(1, f.platform.abandoned.size());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
        assertTrue(f.platform.grants.isEmpty());
    }

    @Test
    void directoryAndPathRejectionsConsumeTheLeaseBeforeAnyGrant() throws Exception {
        for (int index = 0; index < 7; index++) {
            Fixture f = fixture(2);
            Path first = f.root.resolve("1.png");
            f.platform.directoryFailure = index;
            var inspected = switch (index) {
                case 0, 1, 2, 6 -> await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE));
                case 3 -> await(f.service.inspect(SESSION, f.confirmation, PROFILE, List.of(first)));
                case 4 -> await(f.service.inspect(SESSION, f.confirmation, PROFILE,
                        List.of(first, f.root.resolve("ignored/../1.png"))));
                default -> await(f.service.inspect(SESSION, f.confirmation, PROFILE,
                        java.util.Arrays.asList(first, null)));
            };
            assertEquals(Status.FAILED, inspected.status());
            assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
            assertTrue(f.platform.inspected.isEmpty());
            assertTrue(f.platform.grants.isEmpty());
            try (var files = Files.list(f.root)) { assertEquals(0, files.count()); }
        }
    }

    @Test
    void foreignSessionCannotTakeOwnershipAndTheOwnerCannotConsumeTwice() throws Exception {
        Fixture f = fixture(1);
        Session other = new Session(SESSION.project(), new SessionId(UUID.randomUUID()));
        assertEquals(Code.SESSION_INVALID,
                await(f.service.inspectDefault(other, f.confirmation, PROFILE)).problem().code());
        var plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        assertEquals(Code.STATE_CONFLICT,
                await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).problem().code());
        assertEquals(Code.SESSION_INVALID, await(f.service.cancel(other, plan)).problem().code());
        assertEquals(Code.SESSION_INVALID, await(f.service.publish(other, plan, null)).failure().code());
        assertTrue(f.resources.releasedLeases.isEmpty());
        assertEquals(1, f.platform.grants.size());
        assertEquals(Status.OK, await(f.service.cancel(SESSION, plan)).status());
        assertEquals(Code.STATE_CONFLICT, await(f.service.publish(SESSION, plan, null)).failure().code());
        assertTrue(f.platform.attempted.isEmpty());
        assertTrue(f.platform.grants.isEmpty());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void cancelledInspectionReturnsEveryLateGrantAndReleasesLease() throws Exception {
        Fixture f = fixture(2);
        f.platform.delayedGrant = new CompletableFuture<>();
        var reply = f.service.inspectDefault(SESSION, f.confirmation, PROFILE).toCompletableFuture();
        assertTrue(reply.cancel(false));
        assertEquals(2, f.platform.grants.size());
        f.platform.delayedGrant.complete(PageResults.ok(List.copyOf(f.platform.grants.values()).getLast()));
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
        assertEquals(f.platform.inspected, f.platform.abandoned);
        assertTrue(f.platform.grants.isEmpty());
        try (var files = Files.list(f.root)) { assertEquals(0, files.count()); }
    }

    @Test
    void cancellationAttemptsEveryAbandonAndSurfacesErrors() throws Exception {
        Fixture f = fixture(3);
        f.platform.abandonFailures = true;
        var plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        var result = await(f.service.cancel(SESSION, plan));
        assertEquals(Status.FAILED, result.status());
        assertTrue(result.problem().message().contains("abandon denied"));
        assertTrue(result.problem().message().contains("释放失败"));
        assertEquals(3, f.platform.abandoned.size());
        assertEquals(2, f.platform.grants.size());
        assertTrue(Files.exists(plan.targets().getFirst().seen().temporary()));
        assertTrue(Files.exists(plan.targets().get(1).seen().temporary()));
        assertFalse(Files.exists(plan.targets().getLast().seen().temporary()));
        assertTrue(plan.targets().stream().noneMatch(target -> Files.exists(target.path())));
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void inspectionFailurePreservesPrimaryAndAllCleanupProblems() throws Exception {
        Fixture f = fixture(4);
        f.platform.abandonFailures = true;
        f.platform.failInspectAt = 4;
        f.resources.failRelease = true;
        var result = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE));
        assertEquals(Code.FORBIDDEN, result.problem().code());
        assertTrue(result.problem().message().contains("inspection refused"));
        assertTrue(result.problem().message().contains("abandon denied"));
        assertTrue(result.problem().message().contains("释放失败"));
        assertTrue(result.problem().message().contains("lease error"));
        assertEquals(3, f.platform.abandoned.size());
        assertEquals(2, f.platform.grants.size());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void corruptPageAbortsBatchAndDisclosesUnreleasedTargetsAndLease() throws Exception {
        Fixture f = fixture(3);
        f.platform.abandonFailures = true;
        f.resources.failRelease = true;
        f.resources.add(f.snapshot.pages().get(1).originals().getFirst(), new byte[]{1, 2}, 1, 1);
        var plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        var batch = await(f.service.publish(SESSION, plan, null));
        assertFalse(batch.leaseReleased());
        assertFalse(batch.allPublished());
        assertEquals(Code.RESOURCE_UNREADABLE, batch.failure().code());
        assertTrue(batch.failure().message().contains("abandon denied"));
        assertTrue(batch.failure().message().contains("lease error"));
        assertEquals(3, batch.cleanupFailures().size());
        assertEquals(plan.targets().getFirst().seen().stamp(), batch.cleanupFailures().getFirst().stamp());
        assertEquals(plan.targets().get(1).seen().stamp(), batch.cleanupFailures().get(1).stamp());
        assertNull(batch.cleanupFailures().getLast().stamp());
        assertEquals(ExportBatch.FileState.FAILED, batch.files().get(1).state());
        assertEquals(3, f.platform.abandoned.size());
        assertEquals(2, f.platform.grants.size());
        assertTrue(plan.targets().stream().noneMatch(target -> Files.exists(target.path())));
        assertFalse(Files.exists(plan.targets().getLast().seen().temporary()));
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void releaseFailureDoesNotTurnPublishedFilesIntoAnOverallSuccess() throws Exception {
        Fixture f = fixture(1);
        f.resources.failRelease = true;
        var plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        var batch = await(f.service.publish(SESSION, plan, null));
        assertFalse(batch.leaseReleased());
        assertFalse(batch.allPublished());
        assertEquals(Code.PERSISTENCE_ERROR, batch.failure().code());
        assertEquals(ExportBatch.FileState.PUBLISHED, batch.files().getFirst().state());
        assertTrue(Files.exists(plan.targets().getFirst().path()));
        assertTrue(f.platform.grants.isEmpty());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void truncatedReadbackStopsAllPublicationAndReleasesEveryGrant() throws Exception {
        Fixture f = fixture(2);
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        var service = new ExportService(f.platform, f.resources, (temporary, length) -> {
            assertEquals(length, Files.size(temporary));
            if (reads.incrementAndGet() == 2) Files.write(temporary, new byte[]{0});
            return Files.readAllBytes(temporary);
        });
        var plan = await(service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        var batch = await(service.publish(SESSION, plan, null));
        assertEquals(2, reads.get());
        assertEquals(Code.PERSISTENCE_ERROR, batch.failure().code());
        assertEquals(ExportBatch.FileState.FAILED, batch.files().getLast().state());
        assertEquals(ExportBatch.FileState.NOT_PUBLISHED, batch.files().getFirst().state());
        assertTrue(f.platform.attempted.isEmpty());
        assertTrue(plan.targets().stream().noneMatch(target -> Files.exists(target.path())
                || Files.exists(target.seen().temporary())));
        assertTrue(f.platform.grants.isEmpty());
        assertTrue(batch.leaseReleased());
        assertTrue(batch.cleanupFailures().isEmpty());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void replacedTemporaryCannotOverwriteAnExistingUserFileByAlias() throws Exception {
        Fixture f = fixture(1);
        var saved = f.root.resolve("PanelWeft-成品-0001.png");
        byte[] original = { 1, 2, 3 };
        Files.write(saved, original);
        var plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        var seen = plan.targets().getFirst().seen();
        Files.delete(seen.temporary());
        Files.createLink(seen.temporary(), saved);
        var batch = await(f.service.publish(SESSION, plan, java.util.Set.of(seen.stamp())));
        assertFalse(batch.allPublished());
        assertEquals(ExportBatch.FileState.FAILED, batch.files().getFirst().state());
        assertArrayEquals(original, Files.readAllBytes(saved));
        assertTrue(f.platform.attempted.isEmpty());
        assertTrue(batch.leaseReleased());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void missingTemporaryBeforeWriteStopsTheEntireBatch() throws Exception {
        Fixture f = fixture(2);
        var plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        Files.delete(plan.targets().getLast().seen().temporary());
        var batch = await(f.service.publish(SESSION, plan, null));
        assertEquals(ExportBatch.FileState.FAILED, batch.files().getLast().state());
        assertEquals(ExportBatch.FileState.NOT_PUBLISHED, batch.files().getFirst().state());
        assertTrue(f.platform.attempted.isEmpty());
        assertTrue(plan.targets().stream().noneMatch(target -> Files.exists(target.path())
                || Files.exists(target.seen().temporary())));
        assertTrue(f.platform.grants.isEmpty());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void lostPublishResponseCannotBeAbandonedOrPublishedAgain() throws Exception {
        Fixture f = fixture(3);
        f.platform.losePublishAt = 2;
        var plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        var batch = await(f.service.publish(SESSION, plan, null));
        assertEquals(List.of(ExportBatch.FileState.PUBLISHED, ExportBatch.FileState.UNKNOWN,
                        ExportBatch.FileState.NOT_PUBLISHED),
                batch.files().stream().map(ExportBatch.FileOutcome::state).toList());
        assertEquals(Code.STATE_CONFLICT, await(f.service.cancel(SESSION, plan)).problem().code());
        assertEquals(Code.STATE_CONFLICT, await(f.service.publish(SESSION, plan, null)).failure().code());
        assertEquals(2, f.platform.attempted.size());
        assertEquals(List.of(plan.targets().getLast().path()), f.platform.abandoned);
        assertTrue(Files.exists(plan.targets().get(1).seen().temporary()));
        assertTrue(Files.exists(plan.targets().getFirst().path()));
        assertFalse(Files.exists(plan.targets().getLast().path()));
        assertEquals(1, f.platform.grants.size());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    @Test
    void closingWindowWhilePublishingWaitsForActualWriteAndCancelsTheRemainder() throws Exception {
        Fixture f = fixture(2);
        var plan = await(f.service.inspectDefault(SESSION, f.confirmation, PROFILE)).value();
        f.platform.delayedPublication = new CompletableFuture<>();
        var reply = f.service.publish(SESSION, plan, null).toCompletableFuture();
        assertTrue(reply.cancel(false));
        assertTrue(f.platform.abandoned.isEmpty());
        assertTrue(f.resources.releasedLeases.isEmpty());
        assertTrue(f.platform.delayedPublication.complete(PageResults.ok(Unit.DONE)));
        assertEquals(List.of(plan.targets().getFirst().path()), f.platform.attempted);
        assertEquals(List.of(plan.targets().getLast().path()), f.platform.abandoned);
        assertTrue(Files.exists(plan.targets().getFirst().path()));
        assertFalse(Files.exists(plan.targets().getLast().path()));
        assertTrue(f.platform.grants.isEmpty());
        assertEquals(List.of(f.snapshot.lease()), f.resources.releasedLeases);
    }

    private Fixture fixture(int pageCount) throws IOException {
        Path root = temp.resolve("export-" + UUID.randomUUID());
        Files.createDirectories(root);
        PlatformStub platform = new PlatformStub(root);
        ResourceStub resources = new ResourceStub();
        List<ExportPage> pages = new ArrayList<>();
        for (int number = 1; number <= pageCount; number++) {
            ResourceId resource = new ResourceId(UUID.randomUUID());
            byte[] image = png(12 + number, 10, new Color(40 * number % 256, 80, 120));
            resources.add(resource, image, 12 + number, 10);
            pages.add(new ExportPage(number, ref(), PageLayoutModel.single(ref()),
                    List.of(resource), List.of()));
        }
        ExportSnapshot snapshot = new ExportSnapshot(UUID.randomUUID(), SESSION, 4L, pages,
                false);
        ExportConfirmation confirmation = new ExportConfirmation(snapshot,
                ExportFingerprint.of(new PageRange(null, null), snapshot), false);
        return new Fixture(snapshot, confirmation, resources, platform,
                new ExportService(platform, resources), root);
    }

    private record Fixture(ExportSnapshot snapshot, ExportConfirmation confirmation,
                           ResourceStub resources, PlatformStub platform, ExportService service,
                           Path root) {}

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
        private final Map<ResourceId, ImageData> images = new HashMap<>();
        final List<UUID> releasedLeases = new ArrayList<>();
        boolean failRelease;

        void add(ResourceId id, byte[] bytes, int width, int height) {
            images.put(id, new ImageData(bytes, new ImageInfo(id, Media.PNG, width, height,
                    Access.AVAILABLE)));
        }

        void remove(ResourceId id) {
            images.remove(id);
        }

        @Override
        public CompletionStage<Result<ImageHandle>> acquire(Query query, ReadImage request) {
            ImageData data = images.get(request.id());
            if (data == null) {
                return CompletableFuture.completedFuture(PageResults.failed(
                        Code.RESOURCE_UNREADABLE, "missing original"));
            }
            return CompletableFuture.completedFuture(PageResults.ok(new Handle(data)));
        }

        @Override
        public CompletionStage<Result<Unit>> releaseExport(Session session, UUID lease) {
            releasedLeases.add(lease);
            if (failRelease) return CompletableFuture.completedFuture(
                    PageResults.failed(Code.PERSISTENCE_ERROR, "lease error"));
            return CompletableFuture.completedFuture(PageResults.ok(Unit.DONE));
        }

        @Override
        public CompletionStage<Result<PreparedImage>> prepare(Session session, Path file) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<ImageInfo>> inspect(Query query, ResourceId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> release(Session session, PreparationId preparation) {
            throw new UnsupportedOperationException();
        }
    }

    private record ImageData(byte[] bytes, ImageInfo info) {}

    private static final class Handle implements ImageHandle {
        private final ImageData data;

        Handle(ImageData data) {
            this.data = data;
        }

        @Override
        public ImageInfo info() {
            return data.info;
        }

        @Override
        public InputStream stream() {
            return new ByteArrayInputStream(data.bytes);
        }

        @Override
        public void close() {}
    }

    private static final class PlatformStub implements PlatformService {
        final Path directory;
        final Map<UUID, OutputTarget> grants = new LinkedHashMap<>();
        final Map<Path, Result<Unit>> publishResponses = new HashMap<>();
        final List<Path> inspected = new ArrayList<>();
        final List<Path> attempted = new ArrayList<>();
        final List<Path> abandoned = new ArrayList<>();
        final List<Boolean> publishOverwriteFlags = new ArrayList<>();
        Runnable afterPublishSuccess = () -> {};
        int inspectCalls;
        int failInspectAt = -1;
        int directoryFailure = -1;
        int losePublishAt = -1;
        boolean abandonFailures;
        CompletableFuture<Result<OutputTarget>> delayedGrant;
        CompletableFuture<Result<Unit>> delayedPublication;

        PlatformStub(Path directory) {
            this.directory = directory;
        }

        @Override
        public CompletionStage<Result<Path>> exportDirectory(Session session) {
            return switch (directoryFailure) {
                case 0 -> CompletableFuture.completedFuture(PageResults.failed(Code.FORBIDDEN, "directory error"));
                case 1 -> throw new IllegalStateException();
                case 2 -> CompletableFuture.completedFuture(null);
                case 6 -> CompletableFuture.completedFuture(PageResults.ok(Path.of("")));
                default -> CompletableFuture.completedFuture(PageResults.ok(directory));
            };
        }

        @Override
        public CompletionStage<Result<OutputTarget>> inspectOutput(Session session,
                                                                   Path target) {
            inspectCalls++;
            if (inspectCalls == failInspectAt) {
                return CompletableFuture.completedFuture(PageResults.failed(
                        Code.FORBIDDEN, "inspection refused"));
            }
            try {
                Path temporary = Files.createTempFile(directory, ".panelweft-", ".part");
                OutputTarget seen = new OutputTarget(target, Files.exists(target),
                        UUID.randomUUID(), temporary);
                grants.put(seen.stamp(), seen);
                inspected.add(target);
                if (inspectCalls == 2 && delayedGrant != null) return delayedGrant;
                return CompletableFuture.completedFuture(PageResults.ok(seen));
            } catch (IOException failure) {
                return CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "cannot create fake temporary"));
            }
        }

        @Override
        public CompletionStage<Result<Unit>> publish(Session session, Path temporary,
                                                      OutputTarget seen, boolean overwrite) {
            attempted.add(seen.path());
            if (attempted.size() == losePublishAt) return CompletableFuture.failedFuture(new IOException());
            publishOverwriteFlags.add(overwrite);
            Result<Unit> scripted = publishResponses.get(seen.path());
            if (scripted != null) {
                return CompletableFuture.completedFuture(scripted);
            }
            if (!seen.equals(grants.get(seen.stamp()))) {
                return CompletableFuture.completedFuture(PageResults.failed(
                        Code.STATE_CONFLICT, "unknown fake grant"));
            }
            try {
                if (seen.exists()) {
                    Files.move(temporary, seen.path(), StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Files.move(temporary, seen.path());
                }
                grants.remove(seen.stamp());
                afterPublishSuccess.run();
                if (delayedPublication != null) return delayedPublication;
                return CompletableFuture.completedFuture(PageResults.ok(Unit.DONE));
            } catch (IOException failure) {
                return CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "fake publish failed"));
            }
        }

        @Override
        public CompletionStage<Result<Unit>> abandon(Session session, OutputTarget seen) {
            abandoned.add(seen.path());
            if (abandonFailures && abandoned.size() == 1) return CompletableFuture.completedFuture(
                    PageResults.failed(Code.FORBIDDEN, "abandon denied"));
            if (abandonFailures && abandoned.size() == 2) throw new IllegalStateException();
            grants.remove(seen.stamp());
            try {
                Files.deleteIfExists(seen.temporary());
                return CompletableFuture.completedFuture(PageResults.ok(Unit.DONE));
            } catch (IOException failure) {
                return CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "fake abandon failed"));
            }
        }

        @Override
        public CompletionStage<Result<PlatformInfo>> capabilities() {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<List<ServiceSetting>>> settings() {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<ServiceSetting>> configure(ServiceSetting setting) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> reveal(Session session, Path authorized) {
            throw new UnsupportedOperationException();
        }
    }
}

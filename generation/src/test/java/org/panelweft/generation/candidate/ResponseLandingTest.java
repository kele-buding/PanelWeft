package org.panelweft.generation.candidate;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicInteger;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.CandidateId;
import org.panelweft.api.Code;
import org.panelweft.api.Endpoint;
import org.panelweft.api.ImageHandle;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.Media;
import org.panelweft.api.Mode;
import org.panelweft.api.OperationId;
import org.panelweft.api.Parameters;
import org.panelweft.api.PreparationId;
import org.panelweft.api.PreparedImage;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Query;
import org.panelweft.api.ReadImage;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.Status;
import org.panelweft.api.Support;
import org.panelweft.api.TaskId;
import org.panelweft.api.Unit;
import org.panelweft.api.Use;
import org.panelweft.api.VersionId;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.provider.RawImage;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CallRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.GenerationSchema;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.store.RemoteImageRecord;
import org.panelweft.generation.store.SendIntentRecord;
import org.panelweft.generation.store.TaskInputRecord;
import org.panelweft.generation.store.TaskRecord;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.ProjectTransactions;
import org.panelweft.persistence.SqliteProjectStorage;

import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

@Timeout(30)
class ResponseLandingTest {
    private static final Instant NOW = Instant.parse("2026-12-28T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Migration CORE = new Migration("core", 1, List.of(
            "CREATE TABLE project(singleton INTEGER PRIMARY KEY, id TEXT UNIQUE)",
            "CREATE TABLE core_probe(id INTEGER PRIMARY KEY)"));

    @TempDir
    Path temp;

    @Test
    void savesAndPreparesOneImageWithoutFormalSuccessOrRetention() throws IOException {
        try (var rig = new Rig("success", 1024 * 1024)) {
            byte[] bytes = png();

            var landed = await(rig.service.land(rig.session, rig.taskId, 1,
                    List.of(new RawImage(Media.PNG, bytes))));

            assertEquals(Status.OK, landed.status());
            CandidateRecord candidate = rig.candidate();
            assertEquals(CandidateRecord.State.RETAIN_PENDING, candidate.state());
            assertEquals(Media.PNG, candidate.media());
            assertEquals(8, candidate.width());
            assertEquals(8, candidate.height());
            assertEquals(Access.AVAILABLE, candidate.access());
            assertNotNull(candidate.preparationId());
            assertNotNull(candidate.resourceId());
            assertFalse(candidate.tempRef().endsWith(".part"));
            assertEquals(ResponseStore.sha256(bytes), candidate.downloadedSha256());
            assertEquals(bytes.length, candidate.byteSize());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(0, rig.resources.releaseCalls.get());
            assertNotNull(rig.resources.lastFile);
            assertTrue(Files.isRegularFile(rig.resources.lastFile));
            assertArrayEquals(bytes, Files.readAllBytes(rig.resources.lastFile));
            assertFalse(Files.exists(rig.store.path(candidate.tempRef() + ".part")));
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(0, rig.task().availableCount());
            AttemptRecord attempt = rig.attempt();
            assertEquals(AttemptRecord.Phase.DELIVERING, attempt.phase());
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, attempt.remoteOutcome());
            assertEquals(AttemptRecord.DeliveryState.READY, attempt.deliveryState());
            assertNull(attempt.finishedAt());
            assertEquals(1, rig.count("gen_call"));

            var duplicate = await(rig.service.land(rig.session, rig.taskId, 1,
                    List.of(new RawImage(Media.PNG, bytes))));
            assertEquals(Status.OK, duplicate.status());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
        }
    }

    @Test
    void multipleImagesAreRejectedAsOneResponse() throws IOException {
        try (var rig = new Rig("bad", 1024 * 1024)) {
            var two = await(rig.service.land(rig.session, rig.taskId, 1,
                    List.of(new RawImage(Media.PNG, png()), new RawImage(Media.PNG, png()))));

            assertEquals(Status.FAILED, two.status());
            assertEquals(Code.INVALID_ARGUMENT, two.problem().code());
            assertEquals(CandidateRecord.State.UNREADABLE, rig.candidate().state());
            assertEquals(TaskState.FAILED, rig.task().state());
            assertEquals(0, rig.resources.prepareCalls.get());
            assertEquals(AttemptRecord.DeliveryState.UNRECOVERABLE,
                    rig.attempt().deliveryState());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void coreRejectedBytesDoNotBecomeAvailableAndReleaseNothing() throws IOException {
        try (var rig = new Rig("rejected", 1024 * 1024)) {
            rig.resources.enqueue(CandidateResults.failed(Code.INVALID_ARGUMENT,
                    "not a decodable image"));
            byte[] invalid = {1, 2, 3, 4, 5};
            var bad = await(rig.service.land(rig.session, rig.taskId, 1,
                    List.of(new RawImage(Media.PNG, invalid))));

            assertEquals(Status.FAILED, bad.status());
            assertEquals(Code.INVALID_ARGUMENT, bad.problem().code());
            assertEquals(CandidateRecord.State.UNREADABLE, rig.candidate().state());
            assertEquals(TaskState.FAILED, rig.task().state());
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED,
                    rig.attempt().remoteOutcome());
            assertEquals(AttemptRecord.DeliveryState.UNRECOVERABLE,
                    rig.attempt().deliveryState());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(0, rig.resources.releaseCalls.get());
            assertArrayEquals(invalid, Files.readAllBytes(rig.resources.lastFile));
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED,
                    rig.attempt().remoteOutcome());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void budgetShortageKeepsBytesForSameCandidateLocalRetry() throws IOException {
        try (var rig = new Rig("budget", 1024 * 1024)) {
            rig.resources.enqueue(CandidateResults.failed(Code.RESOURCE_BUSY,
                    "decode budget busy"));

            var first = await(rig.service.land(rig.session, rig.taskId, 1,
                    List.of(new RawImage(Media.PNG, png()))));

            assertEquals(Status.FAILED, first.status());
            assertEquals(Code.RESOURCE_BUSY, first.problem().code());
            CandidateRecord ready = rig.candidate();
            assertEquals(CandidateRecord.State.TEMP_READY, ready.state());
            assertEquals("RESOURCE_BUSY", ready.lastFetchError());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(0, rig.resources.releaseCalls.get());
            assertEquals(AttemptRecord.DeliveryState.FAILED_RETRYABLE,
                    rig.attempt().deliveryState());
            assertEquals(TaskState.RUNNING, rig.task().state());
            byte[] saved = Files.readAllBytes(rig.store.path(ready.tempRef()));

            var recovered = await(rig.service.recover(rig.session, rig.taskId, 1));

            assertEquals(Status.OK, recovered.status());
            CandidateRecord candidate = rig.candidate();
            assertEquals(CandidateRecord.State.RETAIN_PENDING, candidate.state());
            assertEquals(ready.candidateId(), candidate.candidateId());
            assertEquals(ready.tempRef(), candidate.tempRef());
            assertArrayEquals(saved, Files.readAllBytes(rig.store.path(candidate.tempRef())));
            assertEquals(2, rig.resources.prepareCalls.get());
            assertEquals(AttemptRecord.DeliveryState.READY, rig.attempt().deliveryState());
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void oversizedBytesAreRejectedBeforeCorePrepare() throws IOException {
        try (var rig = new Rig("oversized", 8)) {
            var result = await(rig.service.land(rig.session, rig.taskId, 1,
                    List.of(new RawImage(Media.PNG, new byte[9]))));

            assertEquals(Status.FAILED, result.status());
            assertEquals(Code.INVALID_ARGUMENT, result.problem().code());
            assertEquals(CandidateRecord.State.UNREADABLE, rig.candidate().state());
            assertEquals(TaskState.FAILED, rig.task().state());
            assertEquals(0, rig.resources.prepareCalls.get());
        }
    }

    @Test
    void renamedCompleteBytesRecoverAfterInterruptedIndexUpdate() throws IOException {
        try (var rig = new Rig("renamed", 1024 * 1024)) {
            byte[] bytes = png();
            String sha = ResponseStore.sha256(bytes);
            String finalRef = "response-" + rig.candidateId.value() + ".png";
            Files.write(rig.store.path(finalRef), bytes);
            await(rig.support.write(rig.session, () -> {
                assertTrue(rig.repository.beginCandidateDownload(rig.session, rig.candidateId));
                assertTrue(rig.repository.recordCandidateBytes(rig.session, rig.candidateId,
                        finalRef, sha, bytes.length));
                return CandidateResults.<Unit>ok(Unit.DONE);
            }, result -> result.status() == Status.OK));

            var result = await(rig.service.recover(rig.session, rig.taskId, 1));

            assertEquals(Status.OK, result.status());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertEquals(finalRef, rig.candidate().tempRef());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(AttemptRecord.DeliveryState.READY, rig.attempt().deliveryState());
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void partialPartIsPreservedButNeverBecomesCandidate() throws IOException {
        try (var rig = new Rig("partial", 1024 * 1024)) {
            CandidateRecord initial = rig.candidate();
            Path part = rig.store.path(initial.tempRef());
            Files.write(part, new byte[]{1, 2, 3});
            await(rig.support.write(rig.session, () -> {
                assertTrue(rig.repository.beginCandidateDownload(rig.session, rig.candidateId));
                return CandidateResults.<Unit>ok(Unit.DONE);
            }, result -> result.status() == Status.OK));

            var result = await(rig.service.recover(rig.session, rig.taskId, 1));

            assertEquals(Status.FAILED, result.status());
            assertEquals(CandidateRecord.State.UNREADABLE, rig.candidate().state());
            assertEquals(TaskState.FAILED, rig.task().state());
            assertEquals(0, rig.resources.prepareCalls.get());
            assertTrue(Files.isRegularFile(part));
        }
    }

    @Test
    void duplicateLandWhileWritingIsBusyAndDoesNotAutoRecover() throws IOException {
        try (var rig = new Rig("duplicate-download", 1024 * 1024)) {
            await(rig.support.write(rig.session, () -> {
                assertTrue(rig.repository.beginCandidateDownload(rig.session, rig.candidateId));
                return CandidateResults.<Unit>ok(Unit.DONE);
            }, result -> result.status() == Status.OK));

            var result = await(rig.service.land(rig.session, rig.taskId, 1,
                    List.of(new RawImage(Media.PNG, png()))));

            assertEquals(Status.FAILED, result.status());
            assertEquals(Code.RESOURCE_BUSY, result.problem().code());
            assertEquals(CandidateRecord.State.DOWNLOADING, rig.candidate().state());
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(0, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void landingRequiresCurrentAttemptAndSuccessfulResponseEvidence() throws IOException {
        byte[] image = png();
        for (AttemptRecord.Phase phase : List.of(AttemptRecord.Phase.PREPARED,
                AttemptRecord.Phase.SENDING)) {
            try (var rig = new Rig("bad-phase-" + phase.name(), 1024 * 1024)) {
                await(rig.support.write(rig.session, () -> {
                    sql().update("UPDATE gen_attempt SET phase=?, remote_outcome='SUCCEEDED' "
                                    + "WHERE task_id=? AND attempt_no=1",
                            phase.name(), rig.taskId.value().toString());
                    return Unit.DONE;
                }, ignored -> true));
                var result = await(rig.service.land(rig.session, rig.taskId, 1,
                        List.of(new RawImage(Media.PNG, image))));
                assertEquals(Status.FAILED, result.status(), phase.name());
                assertEquals(Code.STATE_CONFLICT, result.problem().code(), phase.name());
                assertEquals(CandidateRecord.State.EXPECTED, rig.candidate().state());
                assertEquals(0, rig.resources.prepareCalls.get());
            }
        }
        for (AttemptRecord.RemoteOutcome outcome : List.of(
                AttemptRecord.RemoteOutcome.NOT_SENT, AttemptRecord.RemoteOutcome.ACCEPTED,
                AttemptRecord.RemoteOutcome.UNKNOWN, AttemptRecord.RemoteOutcome.FAILED,
                AttemptRecord.RemoteOutcome.CANCELLED)) {
            try (var rig = new Rig("bad-outcome-" + outcome.name(), 1024 * 1024)) {
                await(rig.support.write(rig.session, () -> {
                    sql().update("UPDATE gen_attempt SET remote_outcome=? "
                                    + "WHERE task_id=? AND attempt_no=1",
                            outcome.name(), rig.taskId.value().toString());
                    return Unit.DONE;
                }, ignored -> true));
                var result = await(rig.service.land(rig.session, rig.taskId, 1,
                        List.of(new RawImage(Media.PNG, image))));
                assertEquals(Status.FAILED, result.status(), outcome.name());
                assertEquals(Code.STATE_CONFLICT, result.problem().code(), outcome.name());
                assertEquals(CandidateRecord.State.EXPECTED, rig.candidate().state());
            }
        }
        try (var noCall = new Rig("missing-call", 1024 * 1024)) {
            await(noCall.support.write(noCall.session, () -> {
                assertEquals(1, sql().update("DELETE FROM gen_call WHERE task_id=?",
                        noCall.taskId.value().toString()));
                return Unit.DONE;
            }, ignored -> true));
            var result = await(noCall.service.land(noCall.session, noCall.taskId, 1,
                    List.of(new RawImage(Media.PNG, image))));
            assertEquals(Status.FAILED, result.status());
            assertEquals(Code.STATE_CONFLICT, result.problem().code());
            assertEquals(CandidateRecord.State.EXPECTED, noCall.candidate().state());
        }
        try (var oldAttempt = new Rig("old-attempt", 1024 * 1024)) {
            await(oldAttempt.support.write(oldAttempt.session, () -> {
                assertEquals(1, sql().update("UPDATE gen_task SET current_attempt_no=2 "
                                + "WHERE task_id=?",
                        oldAttempt.taskId.value().toString()));
                return Unit.DONE;
            }, ignored -> true));
            var result = await(oldAttempt.service.land(oldAttempt.session, oldAttempt.taskId,
                    1, List.of(new RawImage(Media.PNG, image))));
            assertEquals(Status.FAILED, result.status());
            assertEquals(Code.STATE_CONFLICT, result.problem().code());
            assertEquals(CandidateRecord.State.EXPECTED, oldAttempt.candidate().state());
        }
    }

    @Test
    void extensionMismatchIsRecordedForLaterUserConfirmation() throws IOException {
        try (var rig = new Rig("mismatch", 1024 * 1024)) {
            rig.resources.extensionMismatch = true;

            var result = await(rig.service.land(rig.session, rig.taskId, 1,
                    List.of(new RawImage(Media.PNG, png()))));

            assertEquals(Status.OK, result.status());
            CandidateRecord candidate = rig.candidate();
            assertEquals(CandidateRecord.State.RETAIN_PENDING, candidate.state());
            assertNotNull(candidate.message());
            assertTrue(candidate.message().contains("不一致"));
            assertEquals(0, rig.resources.releaseCalls.get());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void downloadFailureDoesNotRegenerateAndTheSameCandidateCanDownloadAgain() throws IOException {
        try (var rig = new Rig("remote-retry", 1024 * 1024)) {
            String url = "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.png?Expires=1";
            rig.addRemoteReference(url);
            var fetcher = new FakeFetcher();
            var original = CandidateResults.<RawImage>failed(Code.PROVIDER_UNAVAILABLE, "expired URL");
            fetcher.enqueue(original);
            var download = new RemoteImageDownloadService(rig.repository, rig.support, fetcher,
                    rig.service, CLOCK);

            var first = await(download.download(rig.session, rig.taskId, 1));

            assertEquals(Status.FAILED, first.status());
            assertEquals(original.problem(), first.problem());
            assertEquals(1, fetcher.calls.get());
            assertEquals(CandidateRecord.State.EXPECTED, rig.candidate().state());
            assertEquals(0, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));
            RemoteImageRecord failed = rig.remote();
            assertNull(failed.fetchClaim());
            assertEquals(1, failed.fetchAttemptCount());
            assertEquals("PROVIDER_UNAVAILABLE", failed.lastFetchError());
            assertNull(failed.fetchedAt());
            assertEquals(AttemptRecord.DeliveryState.FAILED_RETRYABLE,
                    rig.attempt().deliveryState());
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED,
                    rig.attempt().remoteOutcome());
            assertEquals(TaskState.RUNNING, rig.task().state());

            fetcher.enqueue(CandidateResults.ok(new RawImage(Media.PNG, png())));
            var second = await(download.download(rig.session, rig.taskId, 1));

            assertEquals(Status.OK, second.status());
            assertEquals(2, fetcher.calls.get());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            RemoteImageRecord fetched = rig.remote();
            assertEquals(2, fetched.fetchAttemptCount());
            assertNull(fetched.lastFetchError());
            assertNotNull(fetched.fetchedAt());
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void budgetShortageAfterDownloadReusesBytesWithoutAnotherGet() throws IOException {
        try (var rig = new Rig("remote-budget", 1024 * 1024)) {
            rig.addRemoteReference(
                    "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.png?Expires=1");
            rig.resources.enqueue(CandidateResults.failed(Code.RESOURCE_BUSY, "decode budget busy"));
            var fetcher = new FakeFetcher();
            fetcher.enqueue(CandidateResults.ok(new RawImage(Media.PNG, png())));
            var download = new RemoteImageDownloadService(rig.repository, rig.support, fetcher,
                    rig.service, CLOCK);

            var first = await(download.download(rig.session, rig.taskId, 1));

            assertEquals(Status.FAILED, first.status());
            assertEquals(Code.RESOURCE_BUSY, first.problem().code());
            assertEquals(1, fetcher.calls.get());
            assertEquals(CandidateRecord.State.TEMP_READY, rig.candidate().state());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertNotNull(rig.remote().fetchedAt());

            var second = await(download.download(rig.session, rig.taskId, 1));

            assertEquals(Status.OK, second.status());
            assertEquals(1, fetcher.calls.get());
            assertEquals(2, rig.resources.prepareCalls.get());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void concurrentRemoteDownloadClaimsTheReferenceBeforeASecondGet() throws Exception {
        try (var rig = new Rig("remote-concurrent", 1024 * 1024)) {
            rig.addRemoteReference(
                    "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.png?Expires=1");
            var fetcher = new GateFetcher();
            var download = new RemoteImageDownloadService(rig.repository, rig.support, fetcher,
                    rig.service, CLOCK);

            var first = download.download(rig.session, rig.taskId, 1).toCompletableFuture();
            fetcher.entered.get(5, java.util.concurrent.TimeUnit.SECONDS);
            var second = await(download.download(rig.session, rig.taskId, 1));

            assertEquals(Status.FAILED, second.status());
            assertEquals(Code.RESOURCE_BUSY, second.problem().code());
            assertEquals(1, fetcher.calls.get());
            fetcher.pending.complete(CandidateResults.ok(new RawImage(Media.PNG, png())));
            var completed = first.get(5, java.util.concurrent.TimeUnit.SECONDS);

            assertEquals(Status.OK, completed.status());
            assertEquals(1, fetcher.calls.get());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertNotNull(rig.remote().fetchedAt());
            assertNull(rig.remote().fetchClaim());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void oldDownloadFailureCannotRollBackSuccessfulOrClosedDelivery() throws Exception {
        try (var rig = new Rig("remote-stale-failure", 1024 * 1024)) {
            rig.addRemoteReference(
                    "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.png?Expires=1");
            var fetcher = new GateFetcher();
            var download = new RemoteImageDownloadService(rig.repository, rig.support, fetcher,
                    rig.service, CLOCK);
            var pending = download.download(rig.session, rig.taskId, 1).toCompletableFuture();
            fetcher.entered.get(5, java.util.concurrent.TimeUnit.SECONDS);
            await(rig.support.write(rig.session, () -> {
                assertEquals(1, sql().update("UPDATE gen_candidate SET state='RETAIN_PENDING' "
                        + "WHERE candidate_id=?", rig.candidateId.value().toString()));
                assertEquals(1, sql().update("UPDATE gen_remote_image SET fetch_claim=NULL, "
                                + "fetched_at=? WHERE candidate_id=?",
                        NOW.toString(), rig.candidateId.value().toString()));
                assertEquals(1, sql().update("UPDATE gen_attempt SET phase='CLOSED' "
                                + "WHERE task_id=? AND attempt_no=1",
                        rig.taskId.value().toString()));
                assertEquals(1, sql().update("UPDATE gen_task SET state='SUCCEEDED', "
                                + "available_count=1 WHERE task_id=?",
                        rig.taskId.value().toString()));
                return Unit.DONE;
            }, ignored -> true));
            fetcher.pending.complete(CandidateResults.failed(Code.PROVIDER_UNAVAILABLE,
                    "late old failure"));

            var late = pending.get(5, java.util.concurrent.TimeUnit.SECONDS);

            assertEquals(Status.FAILED, late.status());
            assertEquals(Code.STATE_CONFLICT, late.problem().code());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertEquals(TaskState.SUCCEEDED, rig.task().state());
            assertEquals(AttemptRecord.Phase.CLOSED, rig.attempt().phase());
            assertNotNull(rig.remote().fetchedAt());
        }
    }

    @Test
    void restartTakesOverStaleClaimAndOnlyOneConcurrentRecoveryGetsTheReference()
            throws Exception {
        try (var rig = new Rig("remote-restart-concurrent", 1024 * 1024)) {
            rig.addRemoteReference(
                    "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.png?Expires=1");
            var oldFetcher = new GateFetcher();
            var oldService = new RemoteImageDownloadService(rig.repository, rig.support,
                    oldFetcher, rig.service, CLOCK);
            var oldPending = oldService.download(rig.session, rig.taskId, 1)
                    .toCompletableFuture();
            oldFetcher.entered.get(5, TimeUnit.SECONDS);
            String oldClaim = rig.remote().fetchClaim();
            assertNotNull(oldClaim);

            var recoveryFetcher = new GateFetcher();
            var reopenedSession = rig.newSession();
            var reopenedSupport = rig.reopenedSupport();
            var reopened = new RemoteImageDownloadService(rig.repository, reopenedSupport,
                    recoveryFetcher, rig.landingFor(reopenedSupport), CLOCK);
            var first = reopened.download(reopenedSession, rig.taskId, 1).toCompletableFuture();
            var second = reopened.download(reopenedSession, rig.taskId, 1).toCompletableFuture();
            recoveryFetcher.entered.get(5, TimeUnit.SECONDS);
            CompletableFuture.anyOf(first, second).get(5, TimeUnit.SECONDS);
            var busy = first.isDone() ? first : second;
            var winner = first.isDone() ? second : first;
            var refused = busy.get(1, TimeUnit.SECONDS);
            assertEquals(Status.FAILED, refused.status());
            assertEquals(Code.RESOURCE_BUSY, refused.problem().code());
            assertEquals(1, recoveryFetcher.calls.get());
            assertNotNull(rig.remote().fetchClaim());
            assertNotEquals(oldClaim, rig.remote().fetchClaim());
            assertEquals(2, rig.remote().fetchAttemptCount());
            assertEquals(AttemptRecord.DeliveryState.RETRIEVING,
                    rig.attempt().deliveryState());

            recoveryFetcher.pending.complete(CandidateResults.ok(
                    new RawImage(Media.PNG, png())));
            assertEquals(Status.OK, winner.get(5, TimeUnit.SECONDS).status());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertNotNull(rig.remote().fetchedAt());
            assertNull(rig.remote().fetchClaim());
            assertEquals(1, rig.count("gen_call"));
            oldFetcher.pending.complete(CandidateResults.failed(Code.PROVIDER_UNAVAILABLE,
                    "late old failure"));
            await(oldPending);
        }
    }

    @Test
    void oldSuccessAfterTakeoverCannotWriteCandidateBeforeTheNewClaimLands() throws Exception {
        try (var rig = new Rig("remote-restart-old-success", 1024 * 1024)) {
            rig.addRemoteReference(
                    "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.png?Expires=1");
            var oldFetcher = new GateFetcher();
            var oldService = new RemoteImageDownloadService(rig.repository, rig.support,
                    oldFetcher, rig.service, CLOCK);
            var oldPending = oldService.download(rig.session, rig.taskId, 1)
                    .toCompletableFuture();
            oldFetcher.entered.get(5, TimeUnit.SECONDS);

            var recoveryFetcher = new GateFetcher();
            var reopenedSession = rig.newSession();
            var reopenedSupport = rig.reopenedSupport();
            var reopened = new RemoteImageDownloadService(rig.repository, reopenedSupport,
                    recoveryFetcher, rig.landingFor(reopenedSupport), CLOCK);
            var recovered = reopened.download(reopenedSession, rig.taskId, 1)
                    .toCompletableFuture();
            recoveryFetcher.entered.get(5, TimeUnit.SECONDS);
            String newClaim = rig.remote().fetchClaim();
            assertNotNull(newClaim);

            oldFetcher.pending.complete(CandidateResults.ok(new RawImage(Media.PNG, png())));
            var oldResult = oldPending.get(5, TimeUnit.SECONDS);

            assertEquals(Status.FAILED, oldResult.status());
            assertEquals(CandidateRecord.State.EXPECTED, rig.candidate().state());
            assertNull(rig.candidate().downloadedSha256());
            assertEquals(newClaim, rig.remote().fetchClaim());
            assertEquals(2, rig.remote().fetchAttemptCount());
            assertEquals(AttemptRecord.DeliveryState.RETRIEVING,
                    rig.attempt().deliveryState());
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(0, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));

            recoveryFetcher.pending.complete(CandidateResults.ok(
                    new RawImage(Media.PNG, png())));
            assertEquals(Status.OK, recovered.get(5, TimeUnit.SECONDS).status());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void oldFailureAfterTakeoverCannotClearNewClaimOrDelivery() throws Exception {
        try (var rig = new Rig("remote-restart-old-failure", 1024 * 1024)) {
            rig.addRemoteReference(
                    "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.png?Expires=1");
            var oldFetcher = new GateFetcher();
            var oldService = new RemoteImageDownloadService(rig.repository, rig.support,
                    oldFetcher, rig.service, CLOCK);
            var oldPending = oldService.download(rig.session, rig.taskId, 1)
                    .toCompletableFuture();
            oldFetcher.entered.get(5, TimeUnit.SECONDS);

            var recoveryFetcher = new GateFetcher();
            var reopenedSession = rig.newSession();
            var reopenedSupport = rig.reopenedSupport();
            var reopened = new RemoteImageDownloadService(rig.repository, reopenedSupport,
                    recoveryFetcher, rig.landingFor(reopenedSupport), CLOCK);
            var recovered = reopened.download(reopenedSession, rig.taskId, 1)
                    .toCompletableFuture();
            recoveryFetcher.entered.get(5, TimeUnit.SECONDS);
            String newClaim = rig.remote().fetchClaim();
            assertNotNull(newClaim);

            oldFetcher.pending.complete(CandidateResults.failed(Code.PROVIDER_UNAVAILABLE,
                    "old claim expired"));
            var oldResult = oldPending.get(5, TimeUnit.SECONDS);

            assertEquals(Status.FAILED, oldResult.status());
            assertEquals(Code.STATE_CONFLICT, oldResult.problem().code());
            assertNull(rig.remote().fetchedAt());
            assertEquals(CandidateRecord.State.EXPECTED, rig.candidate().state());
            assertEquals(newClaim, rig.remote().fetchClaim());
            assertEquals(2, rig.remote().fetchAttemptCount());
            assertNull(rig.remote().lastFetchError());
            assertEquals(AttemptRecord.DeliveryState.RETRIEVING,
                    rig.attempt().deliveryState());
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(0, rig.resources.prepareCalls.get());
            assertEquals(1, recoveryFetcher.calls.get());
            assertEquals(1, rig.count("gen_call"));

            recoveryFetcher.pending.complete(CandidateResults.ok(
                    new RawImage(Media.PNG, png())));
            assertEquals(Status.OK, recovered.get(5, TimeUnit.SECONDS).status());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    private Rig remoteRig(String name) {
        var rig = new Rig(name, 1024 * 1024);
        rig.addRemoteReference("https://example.invalid/result.png?signature=redaction-probe");
        return rig;
    }

    @Test
    void simultaneousServicesShareOneGetAndPreparation() throws Exception {
        try (var rig = remoteRig("competing-services");
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var fetcher = new GateFetcher();
            var start = new CyclicBarrier(5);
            var replies = new ExecutorCompletionService<Result<CandidateRecord>>(workers);
            for (int i = 0; i < 4; i++) {
                replies.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return rig.download(fetcher).toCompletableFuture().get(10, TimeUnit.SECONDS);
                });
            }
            start.await(5, TimeUnit.SECONDS);
            fetcher.entered.get(5, TimeUnit.SECONDS);
            for (int i = 0; i < 3; i++) {
                var refused = replies.poll(5, TimeUnit.SECONDS);
                assertNotNull(refused);
                assertEquals(Code.RESOURCE_BUSY, refused.get().problem().code());
            }
            assertEquals(1, fetcher.calls.get());
            assertEquals(1, rig.remote().fetchAttemptCount());
            fetcher.pending.complete(CandidateResults.ok(new RawImage(Media.PNG, png())));
            assertEquals(Status.OK, replies.take().get().status());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void cancelledWaitDoesNotDetachDownloadOrItsCleanup() throws Exception {
        try (var rig = remoteRig("cancel-wait")) {
            var fetcher = new GateFetcher();
            var operation = rig.download(fetcher);
            fetcher.entered.get(5, TimeUnit.SECONDS);
            var claim = rig.remote().fetchClaim();
            assertTrue(operation.toCompletableFuture().cancel(false));
            var other = new FakeFetcher();
            assertEquals(Code.RESOURCE_BUSY, await(rig.download(other)).problem().code());
            assertEquals(claim, rig.remote().fetchClaim());
            assertEquals(0, other.calls.get());

            fetcher.pending.complete(CandidateResults.ok(new RawImage(Media.PNG, png())));
            assertEquals(Status.OK, operation.toCompletableFuture().get(5, TimeUnit.SECONDS).status());
            assertNull(rig.remote().fetchClaim());
            assertEquals(Status.OK, await(rig.download(other)).status());
            assertEquals(0, other.calls.get());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void exceptionalGetRecordsFailureAndReleasesOnlyItsOwnClaim(boolean synchronous) throws Exception {
        try (var rig = remoteRig("exceptional-get")) {
            var failed = await(rig.download((url, media) -> {
                var error = new IllegalStateException(url);
                if (synchronous) throw error;
                return CompletableFuture.failedFuture(error);
            }));
            assertEquals(Code.PROVIDER_UNAVAILABLE, failed.problem().code());
            assertFalse(failed.problem().message().contains("redaction-probe"));
            assertEquals("PROVIDER_UNAVAILABLE", rig.remote().lastFetchError());
            assertEquals(AttemptRecord.DeliveryState.FAILED_RETRYABLE, rig.attempt().deliveryState());
            assertNull(rig.remote().fetchClaim());
            rig.retryGet();
        }
    }

    @Test
    void failedLandingWriteReleasesClaimForTheSameCandidate() throws Exception {
        try (var rig = remoteRig("landing-write")) {
            var faulty = new FaultyTransactions(rig.storage);
            faulty.fault = WriteFault.RESULT;
            var fetcher = new FakeFetcher();
            fetcher.enqueue(CandidateResults.ok(new RawImage(Media.PNG, png())));
            var service = new RemoteImageDownloadService(rig.repository, rig.support, fetcher,
                    rig.landingFor(new ProjectTxSupport(faulty)), CLOCK);
            var failed = await(service.download(rig.session, rig.taskId, 1));
            assertEquals(Code.PERSISTENCE_ERROR, failed.problem().code());
            assertEquals(CandidateRecord.State.EXPECTED, rig.candidate().state());
            assertNull(rig.remote().fetchClaim());
            assertEquals(0, rig.resources.prepareCalls.get());
            rig.retryGet();
        }
    }

    @ParameterizedTest
    @EnumSource(WriteFault.class)
    void failedGetReportsTheWriteOutcomeAndPreservesUncommittedClaim(WriteFault fault)
            throws Exception {
        try (var rig = remoteRig("failure-write")) {
            var faulty = new FaultyTransactions(rig.storage);
            var fetcher = new GateFetcher();
            var service = new RemoteImageDownloadService(rig.repository, new ProjectTxSupport(faulty),
                    fetcher, rig.service, CLOCK);
            var operation = service.download(rig.session, rig.taskId, 1);
            fetcher.entered.get(5, TimeUnit.SECONDS);
            var claimed = rig.remote();
            assertNotNull(claimed.fetchClaim());
            var attempt = rig.attempt();
            var task = rig.task();

            faulty.fault = fault;
            fetcher.pending.complete(CandidateResults.failed(Code.PROVIDER_UNAVAILABLE, "GET failed"));
            var reply = operation.toCompletableFuture().get(5, TimeUnit.SECONDS);
            var code = switch (fault) {
                case UNKNOWN_RESULT, LOST_COMMIT -> Code.PENDING;
                case INVALID_SESSION -> Code.SESSION_INVALID;
                default -> Code.PERSISTENCE_ERROR;
            };
            assertEquals(code == Code.PENDING ? Status.UNKNOWN : Status.FAILED, reply.status());
            assertEquals(code, reply.problem().code());
            if (faulty.rejected != null) assertEquals(faulty.rejected.problem(), reply.problem());
            assertFalse(reply.problem().message().contains("redaction-probe"));
            if (fault == WriteFault.LOST_COMMIT) {
                assertEquals(Code.SESSION_INVALID, await(rig.download(fetcher)).problem().code());
                await(rig.storage.refresh(rig.session.project().value(), rig.session.id().value()));
            }
            assertEquals(claimed, rig.remote());
            assertEquals(attempt, rig.attempt());
            assertEquals(task, rig.task());
            assertEquals(CandidateRecord.State.EXPECTED, rig.candidate().state());
            assertEquals(1, fetcher.calls.get());
            rig.retryGet();
        }
    }

    @Test
    void unknownLandingCommitDoesNotRunCleanupOnTheStoppedWriter() throws Exception {
        try (var rig = remoteRig("lost-landing")) {
            var faulty = new FaultyTransactions(rig.storage);
            faulty.fault = WriteFault.LOST_COMMIT;
            var fetcher = new FakeFetcher();
            fetcher.enqueue(CandidateResults.ok(new RawImage(Media.PNG, png())));
            var download = new RemoteImageDownloadService(rig.repository, rig.support, fetcher,
                    rig.landingFor(new ProjectTxSupport(faulty)), CLOCK);
            var result = await(download.download(rig.session, rig.taskId, 1));
            assertEquals(Status.UNKNOWN, result.status());
            assertEquals(Code.PENDING, result.problem().code());
            await(rig.storage.refresh(rig.session.project().value(), rig.session.id().value()));
            assertNotNull(rig.remote().fetchClaim());
            assertEquals(CandidateRecord.State.EXPECTED, rig.candidate().state());
            rig.retryGet();
        }
    }

    @Test
    void lateCleanupCannotEvictTheNextDownload() throws Exception {
        try (var rig = remoteRig("late-cleanup")) {
            var first = new GateFetcher();
            var old = rig.download(first);
            first.entered.get(5, TimeUnit.SECONDS);
            var token = UUID.fromString(rig.remote().fetchClaim());
            var key = new RemoteImageDownloadService.ActiveKey(rig.session, rig.candidateId);
            var resume = new CompletableFuture<Void>();
            // Pause the old owner after removal. Replay its cleanup once B is in flight.
            var cleanup = old.thenCompose(result -> resume.thenRun(() -> key.deactivate(token)));
            first.pending.complete(CandidateResults.failed(Code.PROVIDER_UNAVAILABLE, "GET failed"));
            assertEquals(Code.PROVIDER_UNAVAILABLE, await(old).problem().code());

            var second = new GateFetcher();
            var active = rig.download(second);
            second.entered.get(5, TimeUnit.SECONDS);
            var current = rig.remote();
            assertNotEquals(token.toString(), current.fetchClaim());
            resume.complete(null);
            cleanup.toCompletableFuture().get(5, TimeUnit.SECONDS);
            var third = new FakeFetcher();
            assertEquals(Code.RESOURCE_BUSY, await(rig.download(third)).problem().code());
            assertEquals(0, third.calls.get());
            assertEquals(current, rig.remote());
            assertEquals(2, current.fetchAttemptCount());
            assertEquals(1, first.calls.get());
            assertEquals(1, second.calls.get());
            second.pending.complete(CandidateResults.ok(new RawImage(Media.PNG, png())));
            assertEquals(Status.OK, await(active).status());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void claimCleanupRacesWithAnotherCandidateWithoutDetachingItsRegistration() throws Exception {
        var session = new Session(new ProjectId(UUID.randomUUID()), new SessionId(UUID.randomUUID()));
        var id = new CandidateId(UUID.randomUUID());
        var first = new RemoteImageDownloadService.ActiveKey(session, new CandidateId(UUID.randomUUID()));
        var second = new RemoteImageDownloadService.ActiveKey(session, id);
        var other = new RemoteImageDownloadService.ActiveKey(
                new Session(new ProjectId(UUID.randomUUID()), session.id()), id);
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var start = new CyclicBarrier(2);
        // Exercise only the registry here. No second generation slot is opened in the project.
        assertTrue(first.activate(a));
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var cleanup = workers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                first.deactivate(a);
                return null;
            });
            start.await(5, TimeUnit.SECONDS);
            assertTrue(second.activate(b));
            cleanup.get(5, TimeUnit.SECONDS);
            assertTrue(other.activate(a));
            other.deactivate(a);
            assertFalse(second.activate(a));
            assertTrue(first.activate(a));
            first.deactivate(a);
            assertFalse(second.activate(a));
        } finally {
            first.deactivate(a);
            second.deactivate(b);
            other.deactivate(a);
        }
    }

    @Test
    void cancelledRecoveryOwnsAFreshTokenUntilTheFinishWriteReturns() throws Exception {
        try (var rig = new Rig("cancel-recovery", 1024 * 1024)) {
            var original = seedPreparedRecoveryClaim(rig);
            var gate = new WriteGate(rig.storage, true);
            var fetcher = new FakeFetcher();
            var service = new RemoteImageDownloadService(rig.repository, new ProjectTxSupport(gate),
                    fetcher, rig.service, CLOCK);
            var recovery = service.download(rig.session, rig.taskId, 1);
            gate.paused.get(5, TimeUnit.SECONDS);
            try {
                assertTrue(recovery.toCompletableFuture().cancel(false));
                new RemoteImageDownloadService.ActiveKey(rig.session, rig.candidateId)
                        .deactivate(UUID.fromString(original));
                assertEquals(Code.RESOURCE_BUSY, await(rig.download(fetcher)).problem().code());
                assertEquals(original, rig.remote().fetchClaim());
            } finally {
                gate.resume.complete(null);
            }
            assertEquals(Status.OK, await(recovery).status());
            assertNull(rig.remote().fetchClaim());
            assertEquals(Status.OK, await(rig.download(fetcher)).status());
            assertEquals(0, fetcher.calls.get());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void anotherServiceInTheSameSessionCannotTakeOverAnActiveFetch() throws Exception {
        try (var rig = new Rig("remote-same-session-active-fetch", 1024 * 1024)) {
            rig.addRemoteReference(
                    "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.png?Expires=1");
            var firstFetcher = new GateFetcher();
            var firstService = new RemoteImageDownloadService(rig.repository, rig.support,
                    firstFetcher, rig.service, CLOCK);
            var firstPending = firstService.download(rig.session, rig.taskId, 1)
                    .toCompletableFuture();
            firstFetcher.entered.get(5, TimeUnit.SECONDS);
            String claim = rig.remote().fetchClaim();
            assertNotNull(claim);
            int fetchAttempts = rig.remote().fetchAttemptCount();

            var secondFetcher = new GateFetcher();
            var secondService = new RemoteImageDownloadService(rig.repository, rig.support,
                    secondFetcher, rig.service, CLOCK);
            var refused = await(secondService.download(rig.session, rig.taskId, 1));

            assertEquals(Status.FAILED, refused.status());
            assertEquals(Code.RESOURCE_BUSY, refused.problem().code());
            assertEquals(0, secondFetcher.calls.get());
            assertEquals(claim, rig.remote().fetchClaim());
            assertEquals(fetchAttempts, rig.remote().fetchAttemptCount());
            assertNull(rig.remote().fetchedAt());
            assertNull(rig.candidate().downloadedSha256());

            firstFetcher.pending.complete(CandidateResults.ok(new RawImage(Media.PNG, png())));
            assertEquals(Status.OK, firstPending.get(5, TimeUnit.SECONDS).status());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertNotNull(rig.remote().fetchedAt());
            assertNull(rig.remote().fetchClaim());
            assertEquals(1, firstFetcher.calls.get());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void duplicateDownloadWhileLandingIsPausedIsBusyAndLeavesClaimUntouched()
            throws Exception {
        try (var rig = new Rig("remote-duplicate-during-landing", 1024 * 1024)) {
            rig.addRemoteReference(
                    "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.png?Expires=1");
            var fetcher = new GateFetcher();
            var gate = new WriteGate(rig.storage, false);
            var download = new RemoteImageDownloadService(rig.repository, rig.support, fetcher,
                    rig.withGate(gate), CLOCK);
            var first = download.download(rig.session, rig.taskId, 1).toCompletableFuture();
            fetcher.entered.get(5, TimeUnit.SECONDS);
            fetcher.pending.complete(CandidateResults.ok(new RawImage(Media.PNG, png())));
            gate.paused.get(5, TimeUnit.SECONDS);

            String claim = rig.remote().fetchClaim();
            assertNotNull(claim);
            assertNull(rig.remote().fetchedAt());
            assertEquals(CandidateRecord.State.DOWNLOADING, rig.candidate().state());

            var duplicate = await(download.download(rig.session, rig.taskId, 1));

            assertEquals(Status.FAILED, duplicate.status());
            assertEquals(Code.RESOURCE_BUSY, duplicate.problem().code());
            assertEquals(claim, rig.remote().fetchClaim());
            assertNull(rig.remote().fetchedAt());
            assertEquals(CandidateRecord.State.DOWNLOADING, rig.candidate().state());

            gate.resume.complete(null);
            assertEquals(Status.OK, first.get(5, TimeUnit.SECONDS).status());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertNotNull(rig.remote().fetchedAt());
            assertNull(rig.remote().fetchClaim());
            assertEquals(1, fetcher.calls.get());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void finishResultFailureIsPropagatedAndRetryOnlyFinishesThePreparedCandidate()
            throws Exception {
        try (var rig = new Rig("remote-finish-result-failure", 1024 * 1024)) {
            String claim = seedPreparedRecoveryClaim(rig);
            var faulty = new FaultyTransactions(rig.storage);
            var faultySupport = new ProjectTxSupport(faulty);
            var fetcher = new GateFetcher();
            var flaky = new RemoteImageDownloadService(rig.repository, faultySupport, fetcher,
                    rig.service, CLOCK);
            faulty.fault = WriteFault.RESULT;

            var failed = await(flaky.download(rig.session, rig.taskId, 1));

            assertEquals(Status.FAILED, failed.status());
            assertEquals(Code.PERSISTENCE_ERROR, failed.problem().code());
            assertEquals(claim, rig.remote().fetchClaim());
            assertNull(rig.remote().fetchedAt());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertEquals(0, fetcher.calls.get());

            var retry = new RemoteImageDownloadService(rig.repository, rig.support, fetcher,
                    rig.service, CLOCK);
            var recovered = await(retry.download(rig.session, rig.taskId, 1));

            assertEquals(Status.OK, recovered.status());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertNotNull(rig.remote().fetchedAt());
            assertNull(rig.remote().fetchClaim());
            assertEquals(0, fetcher.calls.get());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void finishExceptionIsPropagatedAndRetryOnlyFinishesThePreparedCandidate()
            throws Exception {
        try (var rig = new Rig("remote-finish-exception", 1024 * 1024)) {
            String claim = seedPreparedRecoveryClaim(rig);
            var faulty = new FaultyTransactions(rig.storage);
            var flaky = new RemoteImageDownloadService(rig.repository,
                    new ProjectTxSupport(faulty), new GateFetcher(), rig.service, CLOCK);
            faulty.fault = WriteFault.ASYNC_WRITER;

            var failed = await(flaky.download(rig.session, rig.taskId, 1));

            assertEquals(Status.FAILED, failed.status());
            assertEquals(claim, rig.remote().fetchClaim());
            assertNull(rig.remote().fetchedAt());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());

            var retry = new RemoteImageDownloadService(rig.repository, rig.support,
                    new GateFetcher(), rig.service, CLOCK);
            var recovered = await(retry.download(rig.session, rig.taskId, 1));

            assertEquals(Status.OK, recovered.status());
            assertNotNull(rig.remote().fetchedAt());
            assertNull(rig.remote().fetchClaim());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void cancelledTaskCannotBeRevivedByLateSuccessOrFailedByInvalidImages() throws IOException {
        try (var rig = new Rig("cancelled-task", 1024 * 1024)) {
            await(rig.support.write(rig.session, () -> rig.repository.updateTaskStatus(
                    rig.session, rig.taskId, TaskState.RUNNING, TaskState.CANCELLED, NOW,
                    "已取消"), changed -> changed));
            var valid = await(rig.service.land(rig.session, rig.taskId, 1,
                    List.of(new RawImage(Media.PNG, png()))));
            var malformed = await(rig.service.land(rig.session, rig.taskId, 1, List.of()));
            assertEquals(TaskState.CANCELLED, rig.task().state());
            assertEquals(Code.STATE_CONFLICT, valid.problem().code());
            assertEquals(Code.STATE_CONFLICT, malformed.problem().code());
            assertEquals(CandidateRecord.State.EXPECTED, rig.candidate().state());
            assertEquals(0, rig.resources.prepareCalls.get());
        }
    }

    @Test
    void closedAttemptRejectsEvenMalformedResponses() {
        try (var rig = new Rig("closed", 1024 * 1024)) {
            await(rig.support.write(rig.session, () -> sql().update(
                    "UPDATE gen_attempt SET phase='CLOSED' WHERE task_id=?",
                    rig.taskId.value().toString()), changed -> changed == 1));
            var failed = await(rig.service.land(rig.session, rig.taskId, 1, List.of()));
            assertEquals(Code.STATE_CONFLICT, failed.problem().code());
            assertEquals(CandidateRecord.State.EXPECTED, rig.candidate().state());
            assertEquals(TaskState.RUNNING, rig.task().state());
        }
    }

    @Test
    void mismatchedCallModelIsNotSuccessfulEvidence() throws IOException {
        try (var rig = new Rig("wrong-model", 1024 * 1024)) {
            await(rig.support.write(rig.session, () -> sql().update(
                    "UPDATE gen_call SET model='other-model' WHERE task_id=?",
                    rig.taskId.value().toString()), changed -> changed == 1));
            var result = await(rig.service.land(rig.session, rig.taskId, 1,
                    List.of(new RawImage(Media.PNG, png()))));
            assertEquals(Status.FAILED, result.status());
            assertEquals(Code.STATE_CONFLICT, result.problem().code());
            assertEquals(CandidateRecord.State.EXPECTED, rig.candidate().state());
            assertEquals(0, rig.resources.prepareCalls.get());
        }
    }

    @Test
    void staleImageCountFailureCannotOverwriteAnotherClaim() throws Exception {
        try (var rig = new Rig("late-invalid", 1024 * 1024)) {
            var gate = new WriteGate(rig.storage, true);
            var pending = rig.withGate(gate).land(rig.session, rig.taskId, 1, List.of());
            gate.paused.get(5, TimeUnit.SECONDS);
            try {
                assertTrue(await(rig.support.write(rig.session, () ->
                        rig.repository.beginCandidateDownload(rig.session, rig.candidateId),
                        claimed -> claimed)));
            } finally {
                gate.resume.complete(null);
            }
            var stale = await(pending);
            assertEquals(CandidateRecord.State.DOWNLOADING, rig.candidate().state());
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(Code.STATE_CONFLICT, stale.problem().code());
        }
    }

    @Test
    void recoveryFromAnotherServiceCannotInterruptAnActiveWriter() throws Exception {
        try (var rig = new Rig("active-writer", 1024 * 1024)) {
            var gate = new WriteGate(rig.storage, false);
            var image = new RawImage(Media.PNG, png());
            var pending = rig.withGate(gate).land(rig.session, rig.taskId, 1, List.of(image));
            gate.paused.get(5, TimeUnit.SECONDS);
            try {
                assertEquals(CandidateRecord.State.DOWNLOADING, rig.candidate().state());
                var duplicate = await(rig.service.land(rig.session, rig.taskId, 1, List.of(image)));
                var recovery = await(rig.service.recover(rig.session, rig.taskId, 1));
                assertEquals(Code.RESOURCE_BUSY, duplicate.problem().code());
                assertEquals(Code.RESOURCE_BUSY, recovery.problem().code());
            } finally {
                gate.resume.complete(null);
            }
            assertEquals(Status.OK, await(pending).status());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));
        }
    }

    @Test
    void int15LostPrepareOutcomeDoesNotAllowAnImmediateSecondPrepare() throws Exception {
        try (var rig = new Rig("lost", 1024 * 1024)) {
            rig.resources.enqueue(CandidateResults.unknown("响应丢失"));
            var response = new RawImage(Media.PNG, png());
            assertEquals(Status.UNKNOWN, await(rig.service.land(rig.session, rig.taskId, 1,
                    List.of(response))).status());
            var claim = rig.candidate();
            assertEquals(CandidateRecord.State.PREPARING, claim.state());
            assertEquals(Status.UNKNOWN, await(rig.service.recover(rig.session, rig.taskId, 1)).status());
            assertEquals(claim, rig.candidate());
            assertEquals(1, rig.resources.prepareCalls.get());
            assertEquals(1, rig.count("gen_call"));
            assertEquals(AttemptRecord.Phase.DELIVERING, rig.attempt().phase());
            assertArrayEquals(response.bytes(), Files.readAllBytes(rig.store.path(claim.tempRef())));
        }
    }

    enum LateDelivery { NEW_REVISION_OK, NEW_REVISION_FAILED, REOPENED_OK, REOPENED_FAILED }

    @ParameterizedTest @EnumSource(LateDelivery.class)
    void int15LatePreparationCannotOverwriteAnotherClaim(LateDelivery scenario) throws Exception {
        try (var rig = new Rig("late", 1024 * 1024)) {
            var reply = new CompletableFuture<Result<PreparedImage>>();
            rig.resources.delayed = reply;
            var image = new RawImage(Media.PNG, png());
            var pending = rig.service.land(rig.session, rig.taskId, 1, List.of(image));
            rig.resources.entered.get(5, TimeUnit.SECONDS);
            var old = rig.candidate();
            assertEquals(CandidateRecord.State.PREPARING, old.state());
            assertEquals(Code.RESOURCE_BUSY, await(rig.service.recover(rig.session, rig.taskId, 1)).problem().code());
            assertEquals(1, rig.resources.prepareCalls.get());
            boolean reopen = scenario == LateDelivery.REOPENED_OK || scenario == LateDelivery.REOPENED_FAILED;
            var project = rig.session.project();
            var active = reopen ? new Session(project, new SessionId(UUID.randomUUID())) : rig.session;
            if (reopen) {
                // Simulate the process boundary while keeping the original future solely for late delivery.
                await(rig.storage.close(project.value()));
                await(rig.storage.openExclusive(project.value(), rig.directory));
                await(rig.storage.migrate(project.value()));
                rig.storage.bind(project.value(), active.id().value());
            }
            var newer = await(rig.support.write(active, () -> {
                if (reopen) {
                    assertTrue(rig.repository.retirePreparationClaim(active, old));
                    var ready = rig.repository.findCandidate(active, rig.candidateId);
                    assertTrue(rig.repository.markCandidatePreparing(active, ready));
                } else {
                    // A later revision in the very same state must invalidate both callback types.
                    assertEquals(1, sql().update("UPDATE gen_candidate SET revision=revision+1"));
                }
                return rig.repository.findCandidate(active, rig.candidateId);
            }, value -> true));
            assertTrue(newer.revision() > old.revision());
            var prepared = new PreparedImage(new PreparationId(UUID.randomUUID()),
                    new ImageInfo(new ResourceId(UUID.randomUUID()), Media.PNG, 2, 2, Access.AVAILABLE), false);
            reply.complete(scenario == LateDelivery.NEW_REVISION_OK || scenario == LateDelivery.REOPENED_OK
                    ? CandidateResults.ok(prepared) : CandidateResults.failed(Code.RESOURCE_UNREADABLE, "迟到失败"));
            assertNotEquals(Status.OK, await(pending).status());
            await(rig.support.read(active, () -> {
                assertEquals(newer, rig.repository.findCandidate(active, rig.candidateId));
                assertEquals(active.id().value(), rig.repository.preparationOwner(active, newer));
                assertEquals(TaskState.RUNNING, rig.repository.findTask(active, rig.taskId).state());
                assertEquals(AttemptRecord.Phase.DELIVERING, rig.repository.findAttempt(active, rig.taskId, 1).phase());
                assertTrue(rig.repository.hasSuccessfulResponseEvidence(active, rig.taskId, 1));
                return Unit.DONE;
            }));
            assertArrayEquals(image.bytes(), Files.readAllBytes(rig.store.path(old.tempRef())));
        }
    }

    /** Pause before a write or after commit, never while holding the SQLite transaction. */
    private static final class WriteGate implements ProjectTransactions {
        final CompletableFuture<Void> paused = new CompletableFuture<>();
        final CompletableFuture<Void> resume = new CompletableFuture<>();
        private final ProjectTransactions delegate;
        private final boolean before;

        WriteGate(ProjectTransactions delegate, boolean before) {
            this.delegate = delegate;
            this.before = before;
        }

        @Override
        public <T> CompletionStage<T> read(UUID project, UUID session, Supplier<T> work) {
            return delegate.read(project, session, work);
        }

        @Override
        public <T> CompletionStage<T> write(UUID project, UUID session, Supplier<T> work,
                                            Predicate<T> commitIf) {
            if (before) {
                paused.complete(null);
                return resume.thenCompose(v -> delegate.write(project, session, work, commitIf));
            }
            return delegate.write(project, session, work, commitIf).thenCompose(result -> {
                paused.complete(null);
                return resume.thenApply(v -> result);
            });
        }
    }

    private enum WriteFault {
        RESULT, UNKNOWN_RESULT, WRITER, ASYNC_WRITER, ROLLBACK, LOST_COMMIT, INVALID_SESSION
    }

    /** Inject one fault at a known write boundary. */
    private static final class FaultyTransactions implements ProjectTransactions {
        private final ProjectTransactions delegate;
        volatile WriteFault fault;
        Result<?> rejected;

        FaultyTransactions(ProjectTransactions delegate) {
            this.delegate = delegate;
        }

        @Override
        public <T> CompletionStage<T> read(UUID project, UUID session, Supplier<T> work) {
            return delegate.read(project, session, work);
        }

        @Override
        public <T> CompletionStage<T> write(UUID project, UUID session, Supplier<T> work,
                                            Predicate<T> commitIf) {
            if (fault == null) return delegate.write(project, session, work, commitIf);
            var next = fault;
            fault = null;
            return switch (next) {
                case RESULT, UNKNOWN_RESULT -> {
                    rejected = next == WriteFault.RESULT
                            ? CandidateResults.failed(Code.PERSISTENCE_ERROR, "write rejected")
                            : CandidateResults.unknown("pending write");
                    @SuppressWarnings("unchecked") T result = (T) rejected;
                    yield CompletableFuture.completedFuture(result);
                }
                case WRITER -> throw new IllegalStateException("redaction-probe");
                case ASYNC_WRITER -> CompletableFuture.failedFuture(
                        new IllegalStateException("redaction-probe"));
                case INVALID_SESSION -> delegate.write(project, UUID.randomUUID(), work, commitIf);
                case ROLLBACK, LOST_COMMIT -> delegate.write(project, session, () -> {
                    T result = work.get();
                    if (next == WriteFault.ROLLBACK) {
                        throw new IllegalStateException("redaction-probe");
                    }
                    // Lose the SQLite writer after the updates, before it can confirm commit.
                    sql().query("SELECT 1", row -> {
                        row.getStatement().getConnection().close();
                        return true;
                    });
                    return result;
                }, commitIf);
            };
        }
    }

    private static byte[] png() throws IOException {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", output));
        return output.toByteArray();
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private String seedPreparedRecoveryClaim(Rig rig) throws IOException {
        rig.addRemoteReference(
                "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/result.png?Expires=1");
        var landed = await(rig.service.land(rig.session, rig.taskId, 1,
                List.of(new RawImage(Media.PNG, png()))));
        assertEquals(Status.OK, landed.status());
        assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
        String claim = UUID.randomUUID().toString();
        rig.putFetchClaim(claim);
        return claim;
    }

    private final class Rig implements AutoCloseable {
        final Session session;
        final Path directory;
        final SqliteProjectStorage storage;
        final ProjectTxSupport support;
        final GenerationRepository repository = new GenerationRepository();
        final ResponseStore store;
        final FakeResources resources = new FakeResources();
        final ResponseLandingService service;
        final TaskId taskId = new TaskId(UUID.randomUUID());
        final CandidateId candidateId = new CandidateId(UUID.randomUUID());

        Rig(String name, long maxBytes) {
            session = new Session(new ProjectId(UUID.randomUUID()),
                    new SessionId(UUID.randomUUID()));
            directory = temp.resolve(name);
            var migrations = new ArrayList<Migration>();
            migrations.add(CORE);
            migrations.addAll(GenerationSchema.migrations());
            storage = new SqliteProjectStorage(migrations);
            await(storage.create(session.project().value(), directory, () -> {},
                    () -> sql().update("INSERT INTO project(singleton,id) VALUES(1,?)",
                            session.project().value().toString())));
            await(storage.openExclusive(session.project().value(), directory));
            await(storage.migrate(session.project().value()));
            storage.bind(session.project().value(), session.id().value());
            support = new ProjectTxSupport(storage);
            store = new ResponseStore(directory.resolve("tmp").resolve("generation"), maxBytes);
            service = new ResponseLandingService(repository, support, resources, store, CLOCK);
            seedPendingResponse();
        }

        ResponseLandingService withGate(WriteGate gate) {
            return new ResponseLandingService(repository, new ProjectTxSupport(gate),
                    resources, store, CLOCK);
        }

        /** A reopened project binds a new Session; route test calls through the same open file. */
        Session newSession() {
            return new Session(session.project(), new SessionId(UUID.randomUUID()));
        }

        ProjectTxSupport reopenedSupport() {
            ProjectTransactions alias = new ProjectTransactions() {
                @Override
                public <T> CompletionStage<T> read(UUID project, UUID newSessionId,
                                                    Supplier<T> work) {
                    return storage.read(project, session.id().value(), work);
                }

                @Override
                public <T> CompletionStage<T> write(UUID project, UUID newSessionId,
                                                     Supplier<T> work, Predicate<T> commitIf) {
                    return storage.write(project, session.id().value(), work, commitIf);
                }
            };
            return new ProjectTxSupport(alias);
        }

        ResponseLandingService landingFor(ProjectTxSupport reopenedSupport) {
            return new ResponseLandingService(repository, reopenedSupport, resources, store,
                    CLOCK);
        }

        private void seedPendingResponse() {
            Endpoint endpoint = new Endpoint(UUID.randomUUID(), Mode.MOCK, null, "mock-image");
            Ref shot = new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
            OperationId operation = new OperationId(UUID.randomUUID());
            UUID intentId = UUID.randomUUID();
            TaskRecord task = new TaskRecord(taskId, session.project(), operation, TaskState.QUEUED,
                    null, null, shot, null, endpoint, 1, "雨夜电影感",
                    new Parameters(1, 1024, 1024, "1:1"), 1, 0, 0, Support.UNKNOWN,
                    Support.UNKNOWN, 1, NOW, NOW, NOW, "已受理");
            AttemptRecord attempt = new AttemptRecord(taskId, 1, AttemptRecord.Phase.PREPARED,
                    AttemptRecord.RemoteOutcome.NOT_SENT,
                    AttemptRecord.DeliveryState.NOT_STARTED, operation, NOW, null, null,
                    null, null, null, "等待发送", 0, null, null, null, null, null, "NONE");
            TaskInputRecord input = new TaskInputRecord(taskId, 1, shot, Use.SOURCE, "shot",
                    null);
            SendIntentRecord intent = new SendIntentRecord(intentId, false, taskId, 1, 1,
                    Mode.MOCK, endpoint.id(), "mock-image", 1, "digest",
                    SendIntentRecord.State.CONFIRMED_SENT,
                    SendIntentRecord.SendEvidence.PROVIDER_RESPONSE, NOW, NOW, NOW, null, null);
            CallRecord call = new CallRecord(UUID.randomUUID(), intentId, taskId, 1, 1,
                    Mode.MOCK, endpoint.id(), "mock-image",
                    SendIntentRecord.SendEvidence.PROVIDER_RESPONSE,
                    AttemptRecord.RemoteOutcome.SUCCEEDED, "response-request", 200, null,
                    NOW, NOW, NOW, null, null, null, 1, null, null, "MOCK");
            CandidateRecord candidate = new CandidateRecord(candidateId, taskId, 1, 1,
                    CandidateRecord.State.EXPECTED, null,
                    "response-" + candidateId.value() + ".part", null, null, 0, null, null,
                    null, null, null, null, null, 0, null, null, null, null, null, NOW,
                    null, null, null, null);
            await(support.write(session, () -> {
                assertTrue(repository.insertConfirmation(session, task, List.of(input), attempt));
                assertTrue(repository.insertCandidate(session, candidate));
                assertTrue(repository.insertIntent(session, intent));
                assertTrue(repository.insertCall(session, call));
                assertTrue(repository.updateAttemptAfterSend(session, taskId, 1,
                        AttemptRecord.Phase.PREPARED, AttemptRecord.Phase.RESPONSE_RECEIVED,
                        AttemptRecord.RemoteOutcome.SUCCEEDED,
                        AttemptRecord.DeliveryState.RETRIEVING, null, null, null,
                        "已收到响应，等待本地保存", 0));
                assertTrue(repository.updateTaskStatus(session, taskId, TaskState.QUEUED,
                        TaskState.RUNNING, NOW, "已收到响应，等待本地保存"));
                return CandidateResults.<Unit>ok(Unit.DONE);
            }, result -> result.status() == Status.OK));
        }

        CompletionStage<Result<CandidateRecord>> download(RemoteImageFetcher fetcher) {
            return new RemoteImageDownloadService(repository, support, fetcher, service, CLOCK)
                    .download(session, taskId, 1);
        }

        void retryGet() throws IOException {
            var retry = new FakeFetcher();
            retry.enqueue(CandidateResults.ok(new RawImage(Media.PNG, png())));
            var result = await(download(retry));
            assertEquals(Status.OK, result.status());
            assertEquals(candidateId, result.value().candidateId());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, result.value().state());
            assertNull(remote().fetchClaim());
            assertNotNull(remote().fetchedAt());
            assertEquals(1, retry.calls.get());
            assertEquals(1, resources.prepareCalls.get());
            assertEquals(1, count("gen_call"));
        }

        TaskRecord task() {
            return await(support.read(session, () -> repository.findTask(session, taskId)));
        }

        AttemptRecord attempt() {
            return await(support.read(session, () -> repository.findAttempt(session, taskId, 1)));
        }

        CandidateRecord candidate() {
            return await(support.read(session,
                    () -> repository.findCandidate(session, candidateId)));
        }

        void addRemoteReference(String url) {
            await(support.write(session, () -> {
                assertTrue(repository.insertRemoteImage(session, new RemoteImageRecord(
                        candidateId, url, Media.PNG, 0, null, NOW, null, null)));
                return CandidateResults.<Unit>ok(Unit.DONE);
            }, result -> result.status() == Status.OK));
        }

        void putFetchClaim(String claim) {
            await(support.write(session, () -> {
                assertEquals(1, sql().update(
                        "UPDATE gen_remote_image SET fetch_claim=? WHERE candidate_id=?",
                        claim, candidateId.value().toString()));
                return CandidateResults.<Unit>ok(Unit.DONE);
            }, result -> result.status() == Status.OK));
        }

        RemoteImageRecord remote() {
            return await(support.read(session,
                    () -> repository.findRemoteImage(session, candidateId)));
        }

        int count(String table) {
            return await(support.read(session, () -> sql().query(
                    "SELECT count(*) FROM " + table, row -> row.getInt(1)).getFirst()));
        }

        @Override
        public void close() {
            storage.close();
        }
    }

    private static final class FakeResources implements ResourceService {
        final AtomicInteger prepareCalls = new AtomicInteger();
        final AtomicInteger releaseCalls = new AtomicInteger();
        final Deque<Result<PreparedImage>> responses = new ArrayDeque<>();
        final CompletableFuture<Void> entered = new CompletableFuture<>();
        volatile CompletableFuture<Result<PreparedImage>> delayed;
        volatile Path lastFile;
        volatile boolean extensionMismatch;

        void enqueue(Result<PreparedImage> result) {
            responses.addLast(result);
        }

        @Override
        public CompletionStage<Result<PreparedImage>> prepare(Session session, Path file) {
            prepareCalls.incrementAndGet();
            lastFile = file;
            if (!Files.isRegularFile(file)) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        CandidateResults.failed(Code.RESOURCE_UNREADABLE, "missing image"));
            }
            if (delayed != null) {
                entered.complete(null);
                return delayed;
            }
            Result<PreparedImage> next = responses.pollFirst();
            if (next == null) {
                next = CandidateResults.ok(new PreparedImage(
                        new PreparationId(UUID.randomUUID()),
                        new ImageInfo(new ResourceId(UUID.randomUUID()), Media.PNG, 8, 8,
                                Access.AVAILABLE), extensionMismatch));
            }
            return java.util.concurrent.CompletableFuture.completedFuture(next);
        }

        @Override
        public CompletionStage<Result<ImageInfo>> inspect(Query query, ResourceId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<ImageHandle>> acquire(Query query, ReadImage request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> release(Session session, PreparationId preparation) {
            releaseCalls.incrementAndGet();
            return java.util.concurrent.CompletableFuture.completedFuture(
                    CandidateResults.ok(Unit.DONE));
        }

        @Override
        public CompletionStage<Result<Unit>> releaseExport(Session session, UUID lease) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakeFetcher implements RemoteImageFetcher {
        final AtomicInteger calls = new AtomicInteger();
        private final Deque<Result<RawImage>> results = new ArrayDeque<>();

        void enqueue(Result<RawImage> result) {
            results.addLast(result);
        }

        @Override
        public CompletionStage<Result<RawImage>> fetch(String sourceUrl, Media media) {
            calls.incrementAndGet();
            Result<RawImage> next = results.pollFirst();
            return CompletableFuture.completedFuture(next != null ? next
                    : CandidateResults.failed(Code.PROVIDER_UNAVAILABLE,
                    "no fake download response"));
        }
    }

    private static final class GateFetcher implements RemoteImageFetcher {
        final AtomicInteger calls = new AtomicInteger();
        final CompletableFuture<Result<RawImage>> pending = new CompletableFuture<>();
        final CompletableFuture<Void> entered = new CompletableFuture<>();

        @Override
        public CompletionStage<Result<RawImage>> fetch(String sourceUrl, Media media) {
            calls.incrementAndGet();
            entered.complete(null);
            return pending;
        }
    }
}

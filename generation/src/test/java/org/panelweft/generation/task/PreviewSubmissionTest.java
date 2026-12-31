package org.panelweft.generation.task;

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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.CandidateId;
import org.panelweft.api.Code;
import org.panelweft.api.CredentialState;
import org.panelweft.api.CredentialStore;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.Endpoint;
import org.panelweft.api.Filter;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Media;
import org.panelweft.api.Mode;
import org.panelweft.api.OperationId;
import org.panelweft.api.OutputTarget;
import org.panelweft.api.Parameters;
import org.panelweft.api.PlatformInfo;
import org.panelweft.api.PlatformService;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.ServiceSetting;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TaskId;
import org.panelweft.api.TextContent;
import org.panelweft.api.Unit;
import org.panelweft.api.Use;
import org.panelweft.api.Write;
import org.panelweft.api.Window;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.provider.ConnectionService;
import org.panelweft.generation.provider.CredentialGuard;
import org.panelweft.generation.provider.EndpointCapabilityCache;
import org.panelweft.generation.provider.ProviderCapabilities;
import org.panelweft.generation.provider.ImageProviderAdapter;
import org.panelweft.generation.provider.MockImageProvider;
import org.panelweft.generation.provider.ProviderCallException;
import org.panelweft.generation.provider.ProviderProbe;
import org.panelweft.generation.provider.ProviderRequest;
import org.panelweft.generation.provider.ProviderResult;
import org.panelweft.generation.provider.RemoteImage;
import org.panelweft.generation.provider.RawImage;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CallRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.GenerationSchema;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.store.RemoteImageRecord;
import org.panelweft.generation.store.SendIntentRecord;
import org.panelweft.generation.store.TaskRecord;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

@Timeout(30)
class PreviewSubmissionTest {
    private static final Instant NOW = Instant.parse("2026-12-27T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Migration CORE = new Migration("core", 1, List.of(
            "CREATE TABLE project(singleton INTEGER PRIMARY KEY, id TEXT UNIQUE)",
            "CREATE TABLE core_probe(id INTEGER PRIMARY KEY)"));

    @TempDir Path temp;

    @Test
    void previewFreezesExactInputsAndDoesNotWriteFormalState() {
        Rig rig = new Rig(null);
        var before = rig.fixture.inspect(rig.session.project());
        var draft = new GenerationDraft(new TaskId(UUID.randomUUID()),
                List.of(rig.sceneLink(), rig.characterLink()), null, "雨夜电影感",
                new Parameters(1, 1024, 1024, "1:1"), rig.endpoint.id());

        var result = await(rig.contexts.preview(rig.location(rig.shot), draft));

        assertEquals(Status.OK, result.status());
        GenerationPreview preview = result.value();
        assertEquals(draft.taskId(), preview.taskId());
        assertEquals(rig.session, preview.session());
        assertEquals(rig.shot, preview.shot());
        assertEquals(List.of(rig.characterLink(), rig.sceneLink()), preview.selectedLinks());
        assertEquals("车门前的林遥\n\n佩戴袖章\n\n雨夜站台\n\n雨夜电影感", preview.prompt());
        assertEquals(List.of(Use.SOURCE, Use.CHARACTER, Use.SCENE),
                preview.promptSegments().stream().map(PromptSegment::use).toList());
        assertEquals(rig.shot, preview.promptSegments().getFirst().source());
        assertEquals(rig.endpoint, preview.endpoint());
        assertEquals(1, preview.settingRevision());
        assertEquals(1, preview.testedCapabilityRevision());
        assertTrue(preview.costNotice().contains("未知"));
        assertEquals(before, rig.fixture.inspect(rig.session.project()));
        assertEquals(0, rig.probe.calls.get());
        assertTrue(rig.previews.isCurrent(preview));
    }

    @Test
    void previewRejectsMissingExactPlanEntryWrongKindAndInvalidParameters() {
        Rig rig = new Rig(null);
        TaskId task = new TaskId(UUID.randomUUID());
        Parameters single = new Parameters(1, null, null, null);

        var noExact = await(rig.contexts.preview(rig.location(null),
                new GenerationDraft(task, List.of(), null, "补充", single, rig.endpoint.id())));
        assertEquals(Status.FAILED, noExact.status());
        assertEquals(Code.INVALID_ARGUMENT, noExact.problem().code());

        var planned = new Location(View.GENERATE, rig.session, null, rig.shot, null, null,
                null, null, null, null, UUID.randomUUID(), UUID.randomUUID());
        var planContext = await(rig.contexts.preview(planned,
                new GenerationDraft(task, List.of(), null, "补充", single, rig.endpoint.id())));
        assertEquals(Status.FAILED, planContext.status());
        assertEquals(Code.INVALID_ARGUMENT, planContext.problem().code());

        Link wrongKind = new Link(rig.shot, Use.CHARACTER, "character:1", null, null, null);
        var wrong = await(rig.contexts.preview(rig.location(rig.shot),
                new GenerationDraft(task, List.of(wrongKind), null, "补充", single,
                        rig.endpoint.id())));
        assertEquals(Status.FAILED, wrong.status());
        assertEquals(Code.INVALID_ARGUMENT, wrong.problem().code());

        var twoImages = await(rig.contexts.preview(rig.location(rig.shot),
                new GenerationDraft(task, List.of(), null, "补充",
                        new Parameters(2, null, null, null), rig.endpoint.id())));
        assertEquals(Status.FAILED, twoImages.status());
        assertEquals(Code.INVALID_ARGUMENT, twoImages.problem().code());

        var unknownEndpoint = await(rig.contexts.preview(rig.location(rig.shot),
                new GenerationDraft(task, List.of(), null, "补充", single, UUID.randomUUID())));
        assertEquals(Status.FAILED, unknownEndpoint.status());
        assertEquals(Code.PROVIDER_UNAVAILABLE, unknownEndpoint.problem().code());
        assertTrue(rig.previews.find(rig.session, rig.shot).isEmpty());
    }

    @Test
    void knownPromptLimitRejectsWithoutTruncating() {
        Rig rig = new Rig(5);
        var draft = new GenerationDraft(new TaskId(UUID.randomUUID()), List.of(), null,
                "补充一下", new Parameters(1, null, null, null), rig.endpoint.id());

        var result = await(rig.contexts.preview(rig.location(rig.shot), draft));

        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.INVALID_ARGUMENT, result.problem().code());
        assertEquals("prompt", result.problem().location());
        assertTrue(result.problem().message().contains("不会自动截断"));
        assertTrue(rig.previews.find(rig.session, rig.shot).isEmpty());
    }

    @Test
    void confirmPersistsQueuedTaskAndRejectsDuplicateMismatchOrBusyWithoutProviderCalls() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "confirm")) {
            SubmissionService service = new SubmissionService(new GenerationRepository(), db.support,
                    rig.contexts, rig.previews, CLOCK);
            TaskId taskId = new TaskId(UUID.randomUUID());
            OperationId operation = new OperationId(UUID.randomUUID());
            var preview = preview(rig, taskId, rig.location(rig.shot), "雨夜电影感",
                    new Parameters(1, 1024, 1024, "1:1"));

            var first = await(service.confirm(preview, operation));

            assertEquals(Status.OK, first.status());
            assertEquals(TaskState.QUEUED, first.value().state());
            assertEquals(1, first.value().attempt());
            assertEquals(1, first.value().requested());
            assertEquals(Mode.MOCK, first.value().mode());
            assertEquals(1, db.count("gen_task"));
            assertEquals(3, db.count("gen_task_input"));
            assertEquals(1, db.count("gen_attempt"));
            assertEquals(0, db.count("gen_send_intent"));
            assertEquals(0, db.count("gen_call"));
            assertEquals(0, db.count("gen_candidate"));
            assertTrue(rig.previews.find(rig.session, rig.shot).isEmpty());
            assertEquals(0, rig.probe.calls.get());

            var replay = await(service.confirm(preview, operation));
            assertEquals(Status.OK, replay.status());
            assertEquals(first.value(), replay.value());
            assertEquals(1, db.count("gen_task"));

            var changed = preview(rig, taskId, rig.location(rig.shot), "改过的补充",
                    preview.parameters());
            var mismatch = await(service.confirm(changed, operation));
            assertEquals(Status.FAILED, mismatch.status());
            assertEquals(Code.OPERATION_MISMATCH, mismatch.problem().code());

            var secondOperation = new OperationId(UUID.randomUUID());
            var busy = await(service.confirm(changed, secondOperation));
            assertEquals(Status.FAILED, busy.status());
            assertEquals(Code.RESOURCE_BUSY, busy.problem().code());
            assertEquals(1, db.count("gen_task"));
            assertEquals(1, db.count("gen_attempt"));
            assertEquals(0, db.count("gen_call"));
            assertEquals(0, rig.probe.calls.get());
        }
    }

    @Test
    void newPreviewInvalidatesOldConfirmationButNotByIdempotentOperation() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "invalidate-draft")) {
            SubmissionService service = new SubmissionService(new GenerationRepository(), db.support,
                    rig.contexts, rig.previews, CLOCK);
            var preview = preview(rig, new TaskId(UUID.randomUUID()), rig.location(rig.shot),
                    "第一版", new Parameters(1, null, null, null));
            var replacement = preview(rig, preview.taskId(), rig.location(rig.shot),
                    "第二版", preview.parameters());

            var stale = await(service.confirm(preview, new OperationId(UUID.randomUUID())));

            assertEquals(Status.FAILED, stale.status());
            assertEquals(Code.STALE_QUERY, stale.problem().code());
            assertEquals(0, db.count("gen_task"));
            assertTrue(rig.previews.isCurrent(replacement));

            var accepted = await(service.confirm(replacement, new OperationId(UUID.randomUUID())));
            assertEquals(Status.OK, accepted.status());
            assertEquals(1, db.count("gen_task"));
        }
    }

    @Test
    void outOfOrderPreviewRequestsOnlyLetTheNewestCompletionRegister() {
        Rig rig = new Rig(null);
        var pinned = rig.platform.pinSettings(2);
        TaskId firstTask = new TaskId(UUID.randomUUID());
        TaskId secondTask = new TaskId(UUID.randomUUID());
        Parameters parameters = new Parameters(1, null, null, null);
        var first = rig.contexts.preview(rig.location(rig.shot),
                new GenerationDraft(firstTask, List.of(), null, "旧提示词", parameters,
                        rig.endpoint.id()));
        var second = rig.contexts.preview(rig.location(rig.shot),
                new GenerationDraft(secondTask, List.of(), null, "新提示词", parameters,
                        rig.endpoint.id()));
        rig.platform.awaitPinnedTaken().join();
        var settings = new Result<List<ServiceSetting>>(Status.OK,
                List.of(new ServiceSetting(rig.endpoint, true, 1)), null);

        pinned.get(1).complete(settings);
        var newer = await(second);
        pinned.get(0).complete(settings);
        var older = await(first);

        assertEquals(Status.OK, newer.status());
        assertEquals(Status.FAILED, older.status());
        assertEquals(Code.STALE_QUERY, older.problem().code());
        assertTrue(rig.previews.isCurrent(newer.value()));
        assertEquals(newer.value(), rig.previews.find(rig.session, rig.shot).orElseThrow());
    }

    @Test
    void clearingPreviewsRejectsAnEarlierInFlightRegistration() {
        Rig rig = new Rig(null);
        var pinned = rig.platform.pinSettings(1);
        var pending = rig.contexts.preview(rig.location(rig.shot),
                new GenerationDraft(new TaskId(UUID.randomUUID()), List.of(), null, "旧提示词",
                        new Parameters(1, null, null, null), rig.endpoint.id()));
        rig.platform.awaitPinnedTaken().join();
        rig.previews.clear();
        pinned.getFirst().complete(new Result<>(Status.OK,
                List.of(new ServiceSetting(rig.endpoint, true, 1)), null));

        var result = await(pending);

        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.STALE_QUERY, result.problem().code());
        assertTrue(rig.previews.find(rig.session, rig.shot).isEmpty());
    }

    @Test
    void concurrentSameConfirmationReplaysTheAcceptedTask() {
        verifyConcurrentReplay(1);
    }

    @Test
    void concurrentSameConfirmationReplaysEvenIfRevalidationBecameStale() {
        verifyConcurrentReplay(2);
    }

    private void verifyConcurrentReplay(int returnedRevision) {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "same-op-replay")) {
            var service = new SubmissionService(new GenerationRepository(), db.support,
                    rig.contexts, rig.previews, CLOCK);
            var preview = preview(rig, new TaskId(UUID.randomUUID()), rig.location(rig.shot),
                    "同一预览", new Parameters(1, null, null, null));
            var operation = new OperationId(UUID.randomUUID());
            var pinned = rig.platform.pinSettings(1);
            var pending = service.confirm(preview, operation);
            rig.platform.awaitPinnedTaken().join();
            var accepted = await(service.confirm(preview, operation));
            assertEquals(Status.OK, accepted.status());
            pinned.getFirst().complete(new Result<>(Status.OK,
                    List.of(new ServiceSetting(rig.endpoint, true, returnedRevision)), null));
            var replay = await(pending);
            assertEquals(1, db.count("gen_task"));
            assertEquals(1, db.count("gen_attempt"));
            assertEquals(0, db.count("gen_send_intent"));
            assertEquals(0, db.count("gen_call"));
            assertEquals(Status.OK, replay.status(), () -> String.valueOf(replay.problem()));
            assertEquals(accepted.value(), replay.value());
        }
    }

    @Test
    void concurrentConfirmationRejectsDifferentContentUnderTheAcceptedOperation() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "same-op-mismatch")) {
            var service = new SubmissionService(new GenerationRepository(), db.support,
                    rig.contexts, rig.previews, CLOCK);
            var original = preview(rig, new TaskId(UUID.randomUUID()), rig.location(rig.shot),
                    "旧提示词", new Parameters(1, null, null, null));
            var operation = new OperationId(UUID.randomUUID());
            var pinned = rig.platform.pinSettings(1);
            var pending = service.confirm(original, operation);
            rig.platform.awaitPinnedTaken().join();

            var replacement = preview(rig, original.taskId(), rig.location(rig.shot),
                    "新提示词", original.parameters());
            var accepted = await(service.confirm(replacement, operation));
            assertEquals(Status.OK, accepted.status());
            pinned.getFirst().complete(new Result<>(Status.OK,
                    List.of(new ServiceSetting(rig.endpoint, true, 2)), null));

            var result = await(pending);
            assertEquals(Status.FAILED, result.status());
            assertEquals(Code.OPERATION_MISMATCH, result.problem().code());
            assertEquals(replacement.prompt(), db.task(original.taskId()).prompt());
            assertEquals(1, db.count("gen_task"));
            assertEquals(1, db.count("gen_attempt"));
            assertEquals(0, db.count("gen_call"));
        }
    }

    @Test
    void replacementDuringRevalidationPreventsTaskAcceptance() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "revalidate-replace")) {
            SubmissionService service = new SubmissionService(new GenerationRepository(), db.support,
                    rig.contexts, rig.previews, CLOCK);
            var preview = preview(rig, new TaskId(UUID.randomUUID()), rig.location(rig.shot),
                    "第一版", new Parameters(1, null, null, null));
            var pinned = rig.platform.pinSettings(1);
            var pending = service.confirm(preview, new OperationId(UUID.randomUUID()));
            rig.platform.awaitPinnedTaken().join();
            TaskId replacementTask = new TaskId(UUID.randomUUID());
            var replacement = preview(rig, replacementTask, rig.location(rig.shot),
                    "第二版", preview.parameters());
            pinned.getFirst().complete(new Result<>(Status.OK,
                    List.of(new ServiceSetting(rig.endpoint, true, 1)), null));

            var result = await(pending);

            assertEquals(Status.FAILED, result.status());
            assertEquals(Code.STALE_QUERY, result.problem().code());
            assertEquals(0, db.count("gen_task"));
            assertEquals(0, db.count("gen_attempt"));
            assertTrue(rig.previews.isCurrent(replacement));
        }
    }

    @Test
    void changedSettingRevisionInvalidatesUnconfirmedPreview() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "invalidate-setting")) {
            SubmissionService service = new SubmissionService(new GenerationRepository(), db.support,
                    rig.contexts, rig.previews, CLOCK);
            var preview = preview(rig, new TaskId(UUID.randomUUID()), rig.location(rig.shot),
                    "电影感", new Parameters(1, null, null, null));
            rig.platform.settings = List.of(new ServiceSetting(rig.endpoint, true, 2));

            var stale = await(service.confirm(preview, new OperationId(UUID.randomUUID())));

            assertEquals(Status.FAILED, stale.status());
            assertEquals(Code.STALE_QUERY, stale.problem().code());
            assertEquals(0, db.count("gen_task"));
            assertEquals(0, db.count("gen_attempt"));
        }
    }

    @Test
    void mockDispatchRecordsOneMockCallButDoesNotReportTaskSuccessBeforeCandidateRetention() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "dispatch-success")) {
            var mock = new MockImageProvider();
            var coordinator = coordinator(rig, db, mock);
            TaskId taskId = new TaskId(UUID.randomUUID());
            var preview = preview(rig, taskId, rig.location(rig.shot), "雨夜电影感",
                    new Parameters(1, 1024, 1024, "1:1"));
            var submitted = await(coordinator.submit(preview, new OperationId(UUID.randomUUID())));
            assertEquals(Status.OK, submitted.status());

            var dispatched = await(coordinator.dispatch(rig.session, taskId));

            assertEquals(Status.OK, dispatched.status());
            assertEquals(1, dispatched.value().images().size());
            byte[] png = dispatched.value().images().getFirst().bytes();
            assertTrue(png.length > 8);
            assertEquals((byte) 0x89, png[0]);
            assertEquals((byte) 'P', png[1]);
            assertEquals(TaskState.RUNNING, dispatched.value().view().state());
            assertEquals(0, dispatched.value().view().available());
            assertEquals(TaskState.RUNNING, db.task(taskId).state());
            assertEquals(0, db.task(taskId).availableCount());
            AttemptRecord attempt = db.attempt(taskId);
            assertEquals(AttemptRecord.Phase.RESPONSE_RECEIVED, attempt.phase());
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, attempt.remoteOutcome());
            assertEquals(AttemptRecord.DeliveryState.RETRIEVING, attempt.deliveryState());
            assertNull(attempt.finishedAt());
            List<SendIntentRecord> intents = db.intents(taskId);
            assertEquals(1, intents.size());
            assertEquals(SendIntentRecord.State.CONFIRMED_SENT, intents.getFirst().state());
            assertEquals(SendIntentRecord.SendEvidence.PROVIDER_RESPONSE,
                    intents.getFirst().sendEvidence());
            CallRecord call = db.call(intents.getFirst().intentId());
            assertNotNull(call);
            assertEquals(Mode.MOCK, call.mode());
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, call.remoteOutcome());
            assertEquals(1, call.reportedImageCount());
            assertEquals("MOCK", call.usageSource());
            assertEquals(1, mock.calls());
            assertEquals(1, db.count("gen_call"));
            assertEquals(1, db.count("gen_candidate"));
            CandidateRecord candidate = db.candidate(taskId);
            assertEquals(CandidateRecord.State.EXPECTED, candidate.state());
            assertTrue(candidate.tempRef().startsWith("response-"));

            var replay = await(coordinator.dispatch(rig.session, taskId));
            assertEquals(Status.FAILED, replay.status());
            assertEquals(Code.STATE_CONFLICT, replay.problem().code());
            assertEquals(1, mock.calls());
            assertEquals(1, db.count("gen_call"));
            var status = await(coordinator.status(rig.session, taskId));
            assertEquals(Status.OK, status.status());
            assertEquals(TaskState.RUNNING, status.value().state());
        }
    }

    @Test
    void changedServiceRevisionBlocksProviderAndRecordsConfirmedNotSent() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "dispatch-stale")) {
            var mock = new MockImageProvider();
            var coordinator = coordinator(rig, db, mock);
            TaskId taskId = new TaskId(UUID.randomUUID());
            var preview = preview(rig, taskId, rig.location(rig.shot), "电影感",
                    new Parameters(1, null, null, null));
            assertEquals(Status.OK, await(coordinator.submit(preview, new OperationId(UUID.randomUUID()))).status());
            rig.platform.settings = List.of(new ServiceSetting(rig.endpoint, true, 2));

            var result = await(coordinator.dispatch(rig.session, taskId));

            assertEquals(Status.FAILED, result.status());
            assertEquals(Code.STALE_QUERY, result.problem().code());
            assertEquals(0, mock.calls());
            assertEquals(0, db.count("gen_call"));
            TaskRecord task = db.task(taskId);
            assertEquals(TaskState.FAILED, task.state());
            AttemptRecord attempt = db.attempt(taskId);
            assertEquals(AttemptRecord.Phase.CLOSED, attempt.phase());
            assertEquals(AttemptRecord.RemoteOutcome.NOT_SENT, attempt.remoteOutcome());
            var intents = db.intents(taskId);
            assertEquals(1, intents.size());
            assertEquals(SendIntentRecord.State.CONFIRMED_NOT_SENT, intents.getFirst().state());
            assertEquals(SendIntentRecord.SendEvidence.TRANSPORT_NOT_CALLED,
                    intents.getFirst().sendEvidence());
            assertEquals(TaskState.FAILED,
                    await(coordinator.status(rig.session, taskId)).value().state());
        }
    }

    @Test
    void providerBoundaryFailureIsUnknownAndNeverResent() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "dispatch-unknown")) {
            var provider = new FailingProvider(true);
            var coordinator = coordinator(rig, db, provider);
            TaskId taskId = new TaskId(UUID.randomUUID());
            var preview = preview(rig, taskId, rig.location(rig.shot), "电影感",
                    new Parameters(1, null, null, null));
            assertEquals(Status.OK, await(coordinator.submit(preview, new OperationId(UUID.randomUUID()))).status());

            var result = await(coordinator.dispatch(rig.session, taskId));

            assertEquals(Status.UNKNOWN, result.status());
            assertEquals(Code.PENDING, result.problem().code());
            assertEquals(1, provider.calls.get());
            assertEquals(0, db.count("gen_call"));
            assertEquals(TaskState.UNCERTAIN, db.task(taskId).state());
            AttemptRecord attempt = db.attempt(taskId);
            assertEquals(AttemptRecord.Phase.CLOSED, attempt.phase());
            assertEquals(AttemptRecord.RemoteOutcome.UNKNOWN, attempt.remoteOutcome());
            assertEquals(SendIntentRecord.State.UNKNOWN, db.intents(taskId).getFirst().state());
            assertEquals(SendIntentRecord.SendEvidence.UNKNOWN,
                    db.intents(taskId).getFirst().sendEvidence());

            var again = await(coordinator.dispatch(rig.session, taskId));
            assertEquals(Status.FAILED, again.status());
            assertEquals(Code.STATE_CONFLICT, again.problem().code());
            assertEquals(1, provider.calls.get());
            assertEquals(0, db.count("gen_call"));
            assertEquals(TaskState.UNCERTAIN,
                    await(coordinator.status(rig.session, taskId)).value().state());
        }
    }

    @Test
    void definiteProviderFailureBeforeTransportIsConfirmedNotSentWithoutCall() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "dispatch-not-sent")) {
            var provider = new FailingProvider(false);
            var coordinator = coordinator(rig, db, provider);
            TaskId taskId = new TaskId(UUID.randomUUID());
            var preview = preview(rig, taskId, rig.location(rig.shot), "电影感",
                    new Parameters(1, null, null, null));
            assertEquals(Status.OK, await(coordinator.submit(preview, new OperationId(UUID.randomUUID()))).status());

            var result = await(coordinator.dispatch(rig.session, taskId));

            assertEquals(Status.FAILED, result.status());
            assertEquals(Code.PROVIDER_UNAVAILABLE, result.problem().code());
            assertEquals(0, db.count("gen_call"));
            assertEquals(1, provider.calls.get());
            assertEquals(TaskState.FAILED, db.task(taskId).state());
            AttemptRecord attempt = db.attempt(taskId);
            assertEquals(AttemptRecord.Phase.CLOSED, attempt.phase());
            assertEquals(AttemptRecord.RemoteOutcome.NOT_SENT, attempt.remoteOutcome());
            SendIntentRecord intent = db.intents(taskId).getFirst();
            assertEquals(SendIntentRecord.State.CONFIRMED_NOT_SENT, intent.state());
            assertEquals(SendIntentRecord.SendEvidence.TRANSPORT_NOT_CALLED,
                    intent.sendEvidence());

            var again = await(coordinator.dispatch(rig.session, taskId));
            assertEquals(Status.FAILED, again.status());
            assertEquals(1, provider.calls.get());
            assertEquals(0, db.count("gen_call"));
        }
    }

    @Test
    void delayedProviderKeepsSingleFlightAndStillRecordsOnlyOneCall() throws Exception {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "dispatch-delay")) {
            var provider = new GateProvider();
            var coordinator = coordinator(rig, db, provider);
            var secondCoordinator = coordinator(rig, db, provider);
            TaskId taskId = new TaskId(UUID.randomUUID());
            var preview = preview(rig, taskId, rig.location(rig.shot), "电影感",
                    new Parameters(1, null, null, null));
            assertEquals(Status.OK, await(coordinator.submit(preview, new OperationId(UUID.randomUUID()))).status());

            CompletableFuture<Result<DispatchOutcome>> pending =
                    coordinator.dispatch(rig.session, taskId).toCompletableFuture();
            provider.entered.get(5, TimeUnit.SECONDS);
            assertEquals(1, provider.calls.get());
            assertEquals(TaskState.RUNNING, db.task(taskId).state());
            assertEquals(SendIntentRecord.State.SENDING, db.intents(taskId).getFirst().state());

            var busy = await(secondCoordinator.dispatch(rig.session, taskId));
            assertEquals(Status.FAILED, busy.status());
            assertEquals(Code.RESOURCE_BUSY, busy.problem().code());
            assertEquals(1, provider.calls.get());

            provider.pending.complete(successfulProviderResult());
            var completed = pending.get(5, TimeUnit.SECONDS);
            assertEquals(Status.OK, completed.status());
            assertEquals(1, completed.value().images().size());
            assertEquals(1, provider.calls.get());
            assertEquals(1, db.count("gen_call"));
            assertEquals(SendIntentRecord.State.CONFIRMED_SENT,
                    db.intents(taskId).getFirst().state());
        }
    }

    @Test
    void preparedIntentCannotBeAdoptedByNormalDispatchButCanBeRecovered() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "dispatch-prepared-busy")) {
            var provider = new MockImageProvider();
            var coordinator = coordinator(rig, db, provider);
            TaskId taskId = new TaskId(UUID.randomUUID());
            var preview = preview(rig, taskId, rig.location(rig.shot), "电影感",
                    new Parameters(1, null, null, null));
            assertEquals(Status.OK, await(coordinator.submit(preview,
                    new OperationId(UUID.randomUUID()))).status());
            TaskRecord task = db.task(taskId);
            UUID intentId = UUID.randomUUID();
            var prepared = new SendIntentRecord(intentId, false, taskId, 1, 1, Mode.MOCK,
                    rig.endpoint.id(), "mock-image", task.configRevision(), "manual-digest",
                    SendIntentRecord.State.PREPARED, SendIntentRecord.SendEvidence.NOT_STARTED,
                    NOW, null, null, null, null);
            await(db.support.write(rig.session, () -> {
                assertTrue(db.repository.insertIntent(rig.session, prepared));
                return new Result<>(Status.OK, Unit.DONE, null);
            }, result -> result.status() == Status.OK));

            var busy = await(coordinator.dispatch(rig.session, taskId));

            assertEquals(Status.FAILED, busy.status());
            assertEquals(Code.RESOURCE_BUSY, busy.problem().code());
            assertEquals(0, provider.calls());
            var recovered = await(coordinator.recover(rig.session, taskId));
            assertEquals(Status.FAILED, recovered.status());
            assertEquals(Code.STATE_CONFLICT, recovered.problem().code());
            assertEquals(0, provider.calls());
            assertEquals(SendIntentRecord.State.CONFIRMED_NOT_SENT,
                    db.intents(taskId).getFirst().state());
            assertEquals(TaskState.FAILED, db.task(taskId).state());
        }
    }

    @Test
    void sendingWithoutEvidenceIsRecoveredOnRestartWithoutResending() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "dispatch-recover")) {
            var first = coordinator(rig, db, new MockImageProvider());
            TaskId taskId = new TaskId(UUID.randomUUID());
            var preview = preview(rig, taskId, rig.location(rig.shot), "电影感",
                    new Parameters(1, null, null, null));
            assertEquals(Status.OK, await(first.submit(preview, new OperationId(UUID.randomUUID()))).status());
            TaskRecord task = db.task(taskId);
            UUID intentId = UUID.randomUUID();
            var prepared = new SendIntentRecord(intentId, false, taskId, 1, 1, Mode.MOCK,
                    rig.endpoint.id(), "mock-image", task.configRevision(), "manual-digest",
                    SendIntentRecord.State.PREPARED, SendIntentRecord.SendEvidence.NOT_STARTED,
                    NOW, null, null, null, null);
            await(db.support.write(rig.session, () -> {
                assertTrue(db.repository.insertIntent(rig.session, prepared));
                assertTrue(db.repository.claimSending(rig.session, intentId, taskId, 1, NOW));
                return new Result<>(Status.OK, Unit.DONE, null);
            }, result -> result.status() == Status.OK));

            var restartedProvider = new MockImageProvider();
            var restarted = coordinator(rig, db, restartedProvider);
            var busy = await(restarted.dispatch(rig.session, taskId));
            assertEquals(Status.FAILED, busy.status());
            assertEquals(Code.RESOURCE_BUSY, busy.problem().code());
            assertEquals(0, restartedProvider.calls());
            var result = await(restarted.recover(rig.session, taskId));

            assertEquals(Status.UNKNOWN, result.status());
            assertEquals(Code.PENDING, result.problem().code());
            assertEquals(0, restartedProvider.calls());
            assertEquals(0, db.count("gen_call"));
            assertEquals(TaskState.UNCERTAIN, db.task(taskId).state());
            AttemptRecord attempt = db.attempt(taskId);
            assertEquals(AttemptRecord.Phase.CLOSED, attempt.phase());
            assertEquals(AttemptRecord.RemoteOutcome.UNKNOWN, attempt.remoteOutcome());
            assertEquals(SendIntentRecord.State.UNKNOWN, db.intents(taskId).getFirst().state());
            var again = await(restarted.dispatch(rig.session, taskId));
            assertEquals(Status.FAILED, again.status());
            assertEquals(0, restartedProvider.calls());
        }
    }

    @Test
    void remoteProviderSuccessPersistsReferenceWithoutMarkingCandidateAvailable() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "dispatch-remote")) {
            var provider = new RemoteSuccessProvider();
            var coordinator = coordinator(rig, db, provider);
            TaskId taskId = new TaskId(UUID.randomUUID());
            var preview = preview(rig, taskId, rig.location(rig.shot), "电影感",
                    new Parameters(1, null, null, null));
            assertEquals(Status.OK, await(coordinator.submit(preview,
                    new OperationId(UUID.randomUUID()))).status());

            var dispatched = await(coordinator.dispatch(rig.session, taskId));

            assertEquals(Status.OK, dispatched.status());
            assertTrue(dispatched.value().images().isEmpty());
            assertEquals(1, dispatched.value().remoteImages().size());
            CandidateRecord candidate = db.candidate(taskId);
            assertEquals(CandidateRecord.State.EXPECTED, candidate.state());
            RemoteImageRecord remote = db.remote(candidate.candidateId());
            assertNotNull(remote);
            assertEquals("https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/remote.png?Expires=1",
                    remote.sourceUrl());
            assertEquals(Media.PNG, remote.media());
            assertEquals(0, remote.fetchAttemptCount());
            assertNull(remote.fetchedAt());
            assertEquals(TaskState.RUNNING, db.task(taskId).state());
            assertEquals(0, db.task(taskId).availableCount());
            AttemptRecord attempt = db.attempt(taskId);
            assertEquals(AttemptRecord.Phase.RESPONSE_RECEIVED, attempt.phase());
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, attempt.remoteOutcome());
            assertEquals(AttemptRecord.DeliveryState.RETRIEVING, attempt.deliveryState());
            assertEquals(1, db.count("gen_call"));
            assertEquals(1, provider.calls.get());

            var again = await(coordinator.dispatch(rig.session, taskId));
            assertEquals(Status.FAILED, again.status());
            assertEquals(1, provider.calls.get());
            assertEquals(1, db.count("gen_remote_image"));
            assertEquals(1, db.count("gen_call"));
        }
    }

    private TaskCoordinator coordinator(Rig rig, Db db, ImageProviderAdapter provider) {
        GenerationRepository repository = new GenerationRepository();
        var sends = new SendIntentCoordinator(repository, db.support, rig.platform,
                rig.fixture.queries(), rig.connections, rig.guard, provider, CLOCK);
        var submissions = new SubmissionService(repository, db.support, rig.contexts,
                rig.previews, CLOCK);
        return new TaskCoordinator(submissions, sends, repository, db.support);
    }

    private static ProviderResult successfulProviderResult() {
        byte[] png = {(byte) 0x89, (byte) 0x50, (byte) 0x4e, (byte) 0x47, 13, 10, 26, 10};
        return new ProviderResult(SendIntentRecord.SendEvidence.PROVIDER_RESPONSE,
                AttemptRecord.RemoteOutcome.SUCCEEDED, List.of(new RawImage(Media.PNG, png)),
                "gate-request", null, 200, null, null, null, null, null, 1, null, null, "MOCK");
    }

    private GenerationPreview preview(Rig rig, TaskId taskId, Location location, String userPrompt,
                                      Parameters parameters) {
        var draft = new GenerationDraft(taskId,
                List.of(rig.characterLink(), rig.sceneLink()), null, userPrompt, parameters,
                rig.endpoint.id());
        var result = await(rig.contexts.preview(location, draft));
        assertEquals(Status.OK, result.status(), () -> "preview failed: " + result);
        return result.value();
    }

    private Db openDb(Session session, String name) {
        return new Db(session, temp.resolve(name));
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private final class Rig {
        final InMemoryContractFixture fixture = new InMemoryContractFixture();
        final Session session;
        final Ref shot;
        final Ref character;
        final Ref scene;
        final Endpoint endpoint;
        final FakePlatform platform;
        final FakeCredentials credentials = new FakeCredentials();
        final CountingProbe probe = new CountingProbe();
        final EndpointCapabilityCache cache = new EndpointCapabilityCache();
        final CredentialGuard guard;
        final PreviewRegistry previews = new PreviewRegistry();
        final ConnectionService connections;
        final ContextDraftService contexts;

        Rig(Integer promptLimit) {
            session = fixture.reset();
            shot = find(Kind.SHOT);
            character = find(Kind.CHARACTER);
            scene = createScene();
            endpoint = new Endpoint(UUID.randomUUID(), Mode.MOCK, null, "mock-image");
            platform = new FakePlatform(new ServiceSetting(endpoint, true, 1));
            guard = new CredentialGuard(credentials, cache);
            connections = new ConnectionService(cache, guard, probe, CLOCK);
            contexts = new ContextDraftService(fixture.queries(), platform, connections,
                    new PromptComposer(promptLimit), previews);
        }

        Location location(Ref exact) {
            return new Location(View.GENERATE, session, null, exact, null, null, null, null,
                    null, null, null, null);
        }

        Link characterLink() {
            return new Link(character, Use.CHARACTER, "character:1", "主角", null, null);
        }

        Link sceneLink() {
            return new Link(scene, Use.SCENE, "scene:1", "站台", null, null);
        }

        private Ref find(Kind kind) {
            var found = await(fixture.queries().search(
                    new Window(new Query(session, UUID.randomUUID()), 0, 20, null),
                    new Filter(kind, null, Purpose.GENERATE, false)));
            assertEquals(Status.OK, found.status());
            return found.value().items().getFirst().current();
        }

        private Ref createScene() {
            var write = new Write(session, new OperationId(UUID.randomUUID()), null,
                    new DraftMark(new DraftId(UUID.randomUUID()), 1), null);
            var edit = new AssetEdit(Kind.SCENE, null, null, "站台",
                    new TextContent("雨夜站台", "", ""), List.of(), null, null, null);
            var saved = await(fixture.commands().save(write, edit));
            assertEquals(Status.OK, saved.status());
            return saved.value().versions().getFirst().saved();
        }
    }

    private final class Db implements AutoCloseable {
        final Session session;
        final SqliteProjectStorage storage;
        final ProjectTxSupport support;
        final GenerationRepository repository = new GenerationRepository();

        Db(Session session, Path directory) {
            this.session = session;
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
        }

        int count(String table) {
            return await(support.read(session, () -> sql().query(
                    "SELECT count(*) FROM " + table, row -> row.getInt(1)).getFirst()));
        }

        TaskRecord task(TaskId taskId) {
            return await(support.read(session, () -> repository.findTask(session, taskId)));
        }

        AttemptRecord attempt(TaskId taskId) {
            return await(support.read(session, () -> repository.findAttempt(session, taskId, 1)));
        }

        List<SendIntentRecord> intents(TaskId taskId) {
            return await(support.read(session, () -> repository.listIntents(session, taskId, 1)));
        }

        CallRecord call(UUID intentId) {
            return await(support.read(session, () -> repository.findCallByIntent(session, intentId)));
        }

        CandidateRecord candidate(TaskId taskId) {
            return await(support.read(session,
                    () -> repository.findCandidate(session, taskId, 1, 1)));
        }

        RemoteImageRecord remote(CandidateId candidateId) {
            return await(support.read(session,
                    () -> repository.findRemoteImage(session, candidateId)));
        }

        @Override
        public void close() {
            storage.close();
        }
    }

    private static final class FakePlatform implements PlatformService {
        private List<ServiceSetting> settings;
        private final Deque<CompletableFuture<Result<List<ServiceSetting>>>> pinned =
                new ArrayDeque<>();
        private CompletableFuture<Void> pinnedTaken = CompletableFuture.completedFuture(null);
        private int pinnedUntilTaken;

        FakePlatform(ServiceSetting... settings) {
            this.settings = List.of(settings);
        }

        @Override
        public CompletionStage<Result<PlatformInfo>> capabilities() {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<List<ServiceSetting>>> settings() {
            if (!pinned.isEmpty()) {
                CompletableFuture<Result<List<ServiceSetting>>> result = pinned.removeFirst();
                if (--pinnedUntilTaken == 0) {
                    pinnedTaken.complete(null);
                }
                return result;
            }
            return java.util.concurrent.CompletableFuture.completedFuture(
                    new Result<>(Status.OK, List.copyOf(settings), null));
        }

        List<CompletableFuture<Result<List<ServiceSetting>>>> pinSettings(int count) {
            pinned.clear();
            pinnedTaken = new CompletableFuture<>();
            pinnedUntilTaken = count;
            List<CompletableFuture<Result<List<ServiceSetting>>>> futures = new ArrayList<>();
            for (int index = 0; index < count; index++) {
                var future = new CompletableFuture<Result<List<ServiceSetting>>>();
                pinned.addLast(future);
                futures.add(future);
            }
            return futures;
        }

        CompletableFuture<Void> awaitPinnedTaken() {
            return pinnedTaken;
        }

        @Override
        public CompletionStage<Result<ServiceSetting>> configure(ServiceSetting setting) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Path>> exportDirectory(Session session) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<OutputTarget>> inspectOutput(Session session, Path target) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> publish(Session session, Path temporary,
                                                      OutputTarget seen, boolean overwrite) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> abandon(Session session, OutputTarget seen) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> reveal(Session session, Path authorized) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakeCredentials implements CredentialStore {
        @Override
        public CompletionStage<Result<CredentialState>> status(Endpoint service) {
            return java.util.concurrent.CompletableFuture.completedFuture(
                    new Result<>(Status.OK, CredentialState.PRESENT, null));
        }

        @Override
        public CompletionStage<Result<Unit>> set(Endpoint service, char[] secret) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> use(Endpoint service, Consumer<char[]> authorized) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> remove(Endpoint service) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class CountingProbe implements ProviderProbe {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public CompletionStage<Result<ProviderCapabilities>> probe(ServiceSetting setting) {
            calls.incrementAndGet();
            return java.util.concurrent.CompletableFuture.completedFuture(
                    new Result<>(Status.OK, ProviderCapabilities.mock(), null));
        }
    }

    private static final class FailingProvider implements ImageProviderAdapter {
        final AtomicInteger calls = new AtomicInteger();
        private final boolean maybeAccepted;

        FailingProvider(boolean maybeAccepted) {
            this.maybeAccepted = maybeAccepted;
        }

        @Override
        public Mode mode() {
            return Mode.MOCK;
        }

        @Override
        public CompletionStage<ProviderResult> submit(ProviderRequest request,
                                                      CredentialGuard credentials) {
            calls.incrementAndGet();
            return CompletableFuture.failedFuture(new ProviderCallException(maybeAccepted,
                    Code.PROVIDER_UNAVAILABLE, 503, "TIMEOUT", "controlled provider failure"));
        }
    }

    private static final class RemoteSuccessProvider implements ImageProviderAdapter {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public Mode mode() {
            return Mode.MOCK;
        }

        @Override
        public CompletionStage<ProviderResult> submit(ProviderRequest request,
                                                      CredentialGuard credentials) {
            calls.incrementAndGet();
            return CompletableFuture.completedFuture(new ProviderResult(
                    SendIntentRecord.SendEvidence.PROVIDER_RESPONSE,
                    AttemptRecord.RemoteOutcome.SUCCEEDED, List.of(), "req-remote", null, 200,
                    null, null, null, null, null, 1, null, null, "MOCK",
                    List.of(new RemoteImage(
                            "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/remote.png?Expires=1",
                            Media.PNG))));
        }
    }

    private static final class GateProvider implements ImageProviderAdapter {
        final AtomicInteger calls = new AtomicInteger();
        final CompletableFuture<ProviderResult> pending = new CompletableFuture<>();
        final CompletableFuture<Void> entered = new CompletableFuture<>();

        @Override
        public Mode mode() {
            return Mode.MOCK;
        }

        @Override
        public CompletionStage<ProviderResult> submit(ProviderRequest request,
                                                      CredentialGuard credentials) {
            calls.incrementAndGet();
            entered.complete(null);
            return pending;
        }
    }
}

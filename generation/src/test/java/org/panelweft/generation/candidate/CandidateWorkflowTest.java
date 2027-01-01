package org.panelweft.generation.candidate;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.Access;
import org.panelweft.api.Action;
import org.panelweft.api.Adoption;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.CandidateCommand;
import org.panelweft.api.CandidateId;
import org.panelweft.api.CandidateService;
import org.panelweft.api.CandidateView;
import org.panelweft.api.Code;
import org.panelweft.api.Endpoint;
import org.panelweft.api.Incoming;
import org.panelweft.api.Link;
import org.panelweft.api.Lookup;
import org.panelweft.api.Media;
import org.panelweft.api.Mode;
import org.panelweft.api.OperationId;
import org.panelweft.api.OpKey;
import org.panelweft.api.Parameters;
import org.panelweft.api.Problem;
import org.panelweft.api.PreparationId;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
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
import org.panelweft.api.Write;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CallRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.GenerationSchema;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.store.SendIntentRecord;
import org.panelweft.generation.store.TaskInputRecord;
import org.panelweft.generation.store.TaskRecord;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.SqliteProjectStorage;

import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

@Timeout(30)
class CandidateWorkflowTest {
    private static final Instant NOW = Instant.parse("2026-12-28T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Migration CORE = new Migration("core", 1, List.of(
            "CREATE TABLE project(singleton INTEGER PRIMARY KEY, id TEXT UNIQUE)",
            "CREATE TABLE core_probe(id INTEGER PRIMARY KEY)"));

    @TempDir
    Path temp;

    @Test
    void retainPersistsItsOperationAndPublishesSuccessOnlyAfterCoreReturnsOk() {
        try (var rig = new Rig("retain")) {
            var service = new RecordingCandidates();
            var participant = new CandidateParticipantImpl(rig.repository, CLOCK);
            service.participant = participant;
            service.transactions = rig.support;
            var workflow = new CandidateWorkflow(rig.repository, rig.support, service, CLOCK);

            var result = await(workflow.retain(rig.session, rig.candidateId));

            assertEquals(Status.OK, result.status(), () -> "retain failed: "
                    + result.problem().code() + " " + result.problem().message());
            CandidateView view = result.value();
            CandidateRecord candidate = rig.candidate();
            assertEquals(CandidateRecord.State.AVAILABLE, candidate.state());
            assertEquals(NOW, candidate.retainedAt());
            assertNotNull(candidate.retainOperationId());
            assertEquals(1, service.retainCalls.get());
            assertEquals(1, service.attachCalls.get());
            Write write = service.writes.getFirst();
            Incoming incoming = service.incomings.getFirst();
            assertEquals(candidate.retainOperationId(), write.id());
            assertNull(write.confirmed());
            assertNull(write.submitted());
            assertNull(write.step());
            assertEquals(rig.taskId, incoming.task());
            assertEquals(1, incoming.attempt());
            assertEquals(1, incoming.ordinal());
            assertEquals(rig.candidateId, incoming.candidate());
            assertEquals(rig.resourceId, incoming.image());
            assertEquals(rig.preparation, incoming.preparation());
            assertEquals(rig.resourceId, view.image());
            assertEquals(rig.candidateId, view.source().candidate());
            assertEquals(TaskState.SUCCEEDED, rig.task().state());
            assertEquals(1, rig.task().availableCount());
            assertEquals(100, rig.task().percent());
            AttemptRecord attempt = rig.attempt();
            assertEquals(AttemptRecord.Phase.CLOSED, attempt.phase());
            assertEquals(AttemptRecord.DeliveryState.READY, attempt.deliveryState());
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, attempt.remoteOutcome());
            assertFalse(await(rig.support.read(rig.session,
                    () -> rig.repository.hasOpenAttempt(rig.session))));

            var replay = await(workflow.retain(rig.session, rig.candidateId));

            assertEquals(Status.OK, replay.status());
            assertEquals(1, service.retainCalls.get());
            assertEquals(CandidateRecord.State.AVAILABLE, rig.candidate().state());
        }
    }

    @Test
    void unknownCoreResultLeavesTheCandidatePendingAndRetryReusesTheSameOperation() {
        try (var rig = new Rig("unknown")) {
            var service = new RecordingCandidates();
            service.participant = new CandidateParticipantImpl(rig.repository, CLOCK);
            service.transactions = rig.support;
            service.enqueue(CandidateResults.unknown("could not confirm"));
            var workflow = new CandidateWorkflow(rig.repository, rig.support, service, CLOCK);

            var first = await(workflow.retain(rig.session, rig.candidateId));

            assertEquals(Status.UNKNOWN, first.status(), () -> "retain failed: "
                    + first.problem().code() + " " + first.problem().message());
            CandidateRecord pending = rig.candidate();
            assertEquals(CandidateRecord.State.RETAIN_PENDING, pending.state());
            assertNotNull(pending.retainOperationId());
            OperationId operation = pending.retainOperationId();
            assertEquals(1, service.retainCalls.get());
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(0, rig.task().availableCount());
            assertEquals(AttemptRecord.Phase.DELIVERING, rig.attempt().phase());

            var second = await(workflow.retain(rig.session, rig.candidateId));

            assertEquals(Status.OK, second.status());
            assertEquals(operation, service.writes.get(1).id());
            assertEquals(CandidateRecord.State.AVAILABLE, rig.candidate().state());
            assertEquals(2, service.retainCalls.get());
        }
    }

    @Test
    void definiteCoreFailureFinalizesTheCandidateAndReleasesExecution() {
        try (var rig = new Rig("failed-core")) {
            var service = new RecordingCandidates();
            service.participant = new CandidateParticipantImpl(rig.repository, CLOCK);
            service.transactions = rig.support;
            service.enqueue(CandidateResults.failed(Code.PERSISTENCE_ERROR, "core failed"));
            var releaseCalls = new AtomicInteger();
            var workflow = new CandidateWorkflow(rig.repository, rig.support, service, null,
                    releaseRecorder(releaseCalls), CLOCK);

            var result = await(workflow.retain(rig.session, rig.candidateId));

            assertEquals(Status.FAILED, result.status(), () -> "result=" + result.status()
                    + " candidate=" + rig.candidate().state() + " task=" + rig.task().state()
                    + " attempt=" + rig.attempt().phase() + " problem=" + result.problem());
            assertEquals(CandidateRecord.State.RETAIN_FAILED, rig.candidate().state());
            assertEquals(TaskState.FAILED, rig.task().state());
            assertEquals(0, rig.task().availableCount());
            assertEquals(AttemptRecord.Phase.CLOSED, rig.attempt().phase());
            assertEquals(AttemptRecord.DeliveryState.UNRECOVERABLE,
                    rig.attempt().deliveryState());
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED,
                    rig.attempt().remoteOutcome());
            assertEquals(1, service.retainCalls.get());
            assertEquals(1, releaseCalls.get());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void inconsistentReceiptCannotManufactureV2Success(boolean wrongCandidate) {
        try (var rig = new Rig("split-success")) {
            var operation = new OperationId(UUID.randomUUID());
            rig.setRetainOperation(operation);
            var key = new OpKey(rig.session.project(), Action.RETAIN, operation);
            var receipt = new Receipt(key, NOW, List.of(), null,
                    List.of(wrongCandidate ? UUID.randomUUID() : rig.candidateId.value()), 0, true, UUID.randomUUID());
            var lookup = new Lookup(key, CandidateResults.ok(receipt));
            var workflow = new CandidateWorkflow(rig.repository, rig.support, new RecordingCandidates(),
                    receiptQuery(new AtomicInteger(), CandidateResults.ok(lookup)), null, CLOCK);
            var before = rig.candidate();
            assertEquals(Status.UNKNOWN, await(workflow.reconcileRetained(rig.session, rig.candidateId)).status());
            assertEquals(before, rig.candidate());
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(AttemptRecord.Phase.DELIVERING, rig.attempt().phase());
        }
    }

    @Test
    void reconcileAppliesTheOriginalSuccessfulReceiptIdempotently() {
        try (var rig = new Rig("reconcile-success")) {
            // V1 could persist the Core receipt before the B callback. V2 cannot.
            assertEquals(1, (int) await(rig.support.write(rig.session, () ->
                    sql().update("UPDATE gen_candidate SET preparation_session=NULL"), rows -> rows == 1)));
            OperationId operation = new OperationId(UUID.randomUUID());
            rig.setRetainOperation(operation);
            var service = new RecordingCandidates();
            var queryCalls = new AtomicInteger();
            OpKey key = new OpKey(rig.session.project(), Action.RETAIN, operation);
            Receipt receipt = new Receipt(key, NOW, List.of(), null,
                    List.of(rig.candidateId.value()), 0, true, UUID.randomUUID());
            Lookup lookup = new Lookup(key, new Result<>(Status.OK, receipt, null));
            var workflow = new CandidateWorkflow(rig.repository, rig.support, service,
                    receiptQuery(queryCalls, new Result<>(Status.OK, lookup, null)), null, CLOCK);

            var result = await(workflow.reconcileRetained(rig.session, rig.candidateId));

            assertEquals(Status.OK, result.status());
            assertEquals(CandidateRecord.State.AVAILABLE, rig.candidate().state());
            assertEquals(TaskState.SUCCEEDED, rig.task().state());
            assertEquals(1, queryCalls.get());
            assertEquals(0, service.retainCalls.get());
            assertEquals(Status.OK, await(workflow.reconcileRetained(rig.session,
                    rig.candidateId)).status());
            assertEquals(1, queryCalls.get());
        }
    }

    @Test
    void reconcilePreservesPendingOnUnresolvedOrFailedLookup() {
        try (var rig = new Rig("reconcile-pending")) {
            OperationId operation = new OperationId(UUID.randomUUID());
            rig.setRetainOperation(operation);
            var service = new RecordingCandidates();
            var queryCalls = new AtomicInteger();
            OpKey key = new OpKey(rig.session.project(), Action.RETAIN, operation);
            Lookup lookup = new Lookup(key,
                    CandidateResults.<Receipt>unknown("not found"));
            var workflow = new CandidateWorkflow(rig.repository, rig.support, service,
                    receiptQuery(queryCalls, new Result<>(Status.OK, lookup, null)), null, CLOCK);

            var unresolved = await(workflow.reconcileRetained(rig.session, rig.candidateId));

            assertEquals(Status.UNKNOWN, unresolved.status());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(1, queryCalls.get());
            assertEquals(0, service.retainCalls.get());
        }
        try (var rig = new Rig("reconcile-query-failure")) {
            OperationId operation = new OperationId(UUID.randomUUID());
            rig.setRetainOperation(operation);
            var queryCalls = new AtomicInteger();
            var workflow = new CandidateWorkflow(rig.repository, rig.support,
                    new RecordingCandidates(),
                    receiptQuery(queryCalls, CandidateResults.<Lookup>failed(
                            Code.PERSISTENCE_ERROR, "query failed")), null, CLOCK);

            var failed = await(workflow.reconcileRetained(rig.session, rig.candidateId));

            assertEquals(Status.UNKNOWN, failed.status());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
            assertEquals(TaskState.RUNNING, rig.task().state());
            assertEquals(1, queryCalls.get());
        }
    }

    @Test
    void previewReflectsTheStoredSourceAndRejectKeepsTheCandidateAndItsHistory() {
        try (var rig = new Rig("preview")) {
            var service = new RecordingCandidates();
            service.participant = new CandidateParticipantImpl(rig.repository, CLOCK);
            service.transactions = rig.support;
            var workflow = new CandidateWorkflow(rig.repository, rig.support, service, CLOCK);
            assertEquals(Status.OK, await(workflow.retain(rig.session, rig.candidateId)).status());

            var viewResult = await(workflow.view(rig.session, rig.candidateId));

            assertEquals(Status.OK, viewResult.status());
            CandidateView view = viewResult.value();
            assertEquals(rig.taskId, view.source().task());
            assertEquals(1, view.source().attempt());
            assertEquals(rig.candidateId, view.source().candidate());
            assertEquals(rig.endpoint, view.source().endpoint());
            assertEquals(rig.shot, view.source().shot());
            assertEquals(List.of(
                    new Link(rig.shot, Use.SOURCE, "shot", null, null, null),
                    new Link(rig.character, Use.CHARACTER, "character:1", "主角", null, null)),
                    view.source().inputs());
            assertEquals(rig.originalFrame, view.source().originalFrame());
            assertEquals("雨夜电影感", view.source().prompt());
            assertEquals(rig.parameters, view.source().sent());
            assertEquals(NOW, view.source().confirmedAt());
            assertEquals(rig.resourceId, view.image());
            assertEquals(view, await(workflow.view(rig.session, rig.taskId, 1, 1)).value());

            var stale = await(workflow.reject(rig.session, rig.candidateId,
                    view.revision() - 1));
            assertEquals(Status.FAILED, stale.status());
            assertEquals(Code.STATE_CONFLICT, stale.problem().code());

            var rejected = await(workflow.reject(rig.session, rig.candidateId,
                    view.revision()));

            assertEquals(Status.OK, rejected.status());
            assertEquals(CandidateRecord.State.REJECTED, rig.candidate().state());
            assertEquals(TaskState.SUCCEEDED, rig.task().state());
            assertEquals(1, rig.count("gen_candidate"));
            assertEquals(1, service.retainCalls.get());
            assertEquals(1, service.attachCalls.get());
            assertEquals(view.source(), await(workflow.view(rig.session, rig.candidateId))
                    .value().source());
            assertEquals(Status.OK, await(workflow.reject(rig.session, rig.candidateId,
                    view.revision())).status());
        }
    }

    @Test
    void participantAttachValidatesIdentityOperationAndPreparationUniqueness() {
        try (var rig = new Rig("attach-reject")) {
            var participant = new CandidateParticipantImpl(rig.repository, CLOCK);
            OperationId operation = new OperationId(UUID.randomUUID());
            rig.setRetainOperation(operation);
            Write write = new Write(rig.session, operation, null, null, null);
            Incoming incoming = new Incoming(rig.taskId, 1, 1, rig.candidateId, rig.resourceId,
                    rig.preparation);

            assertEquals(Code.STATE_CONFLICT, rig.attach(participant, new Write(rig.session,
                    new OperationId(UUID.randomUUID()), null, null, null), incoming)
                    .problem().code());
            assertEquals(Code.STATE_CONFLICT, rig.attach(participant, write,
                    new Incoming(rig.taskId, 1, 1, rig.candidateId,
                            new ResourceId(UUID.randomUUID()), rig.preparation)).problem().code());
            assertEquals(Code.STATE_CONFLICT, rig.attach(participant, write,
                    new Incoming(rig.taskId, 1, 1, rig.candidateId, rig.resourceId,
                            new PreparationId(UUID.randomUUID()))).problem().code());
            assertEquals(Code.STATE_CONFLICT, rig.attach(participant, write,
                    new Incoming(rig.taskId, 1, 2, rig.candidateId, rig.resourceId,
                            rig.preparation)).problem().code());

            rig.addSecondCandidateWithSamePreparation();
            var duplicate = rig.attach(participant, write, incoming);
            assertEquals(Status.FAILED, duplicate.status());
            assertEquals(Code.STATE_CONFLICT, duplicate.problem().code());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
        }
        try (var rig = new Rig("attach-success")) {
            var participant = new CandidateParticipantImpl(rig.repository, CLOCK);
            OperationId operation = new OperationId(UUID.randomUUID());
            rig.setRetainOperation(operation);
            var attached = rig.attach(participant,
                    new Write(rig.session, operation, null, null, null),
                    new Incoming(rig.taskId, 1, 1, rig.candidateId, rig.resourceId,
                            rig.preparation));

            assertEquals(Status.OK, attached.status(), () -> "attach failed: "
                    + attached.problem().code() + " " + attached.problem().message());
            assertEquals(CandidateRecord.State.AVAILABLE, rig.candidate().state());
            assertEquals(TaskState.SUCCEEDED, rig.task().state());
            assertEquals(AttemptRecord.Phase.CLOSED, rig.attempt().phase());
            assertEquals(AttemptRecord.DeliveryState.READY, rig.attempt().deliveryState());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE gen_attempt SET phase='RESPONSE_RECEIVED'",
            "UPDATE gen_attempt SET delivery_state='RETRIEVING'",
            "UPDATE gen_attempt SET remote_outcome='UNKNOWN'",
            "UPDATE gen_send_intent SET config_revision=config_revision+1",
            "UPDATE gen_call SET call_no=2",
            "UPDATE gen_call SET remote_outcome='FAILED'"
    })
    void attachRechecksDeliveryAndCallEvidenceAfterPreparation(String change) {
        try (var rig = new Rig("stale-evidence")) {
            var operation = new OperationId(UUID.randomUUID());
            rig.setRetainOperation(operation);
            var before = rig.candidate();
            var task = rig.task();
            int changed = await(rig.support.write(rig.session, () -> sql().update(change),
                    rows -> rows == 1));
            assertEquals(1, changed);
            var attempt = rig.attempt();
            var result = rig.attach(new CandidateParticipantImpl(rig.repository, CLOCK),
                    new Write(rig.session, operation, null, null, null),
                    new Incoming(rig.taskId, 1, 1, rig.candidateId, rig.resourceId,
                            rig.preparation));

            assertEquals(Status.FAILED, result.status());
            assertEquals(Code.STATE_CONFLICT, result.problem().code());
            assertEquals(before, rig.candidate());
            assertEquals(task, rig.task());
            assertEquals(attempt, rig.attempt());
        }
    }

    @Test
    void missingSourceBlocksPreviewAttachAndRetainWithoutCallingCore() {
        try (var rig = new Rig("missing-source")) {
            var service = new RecordingCandidates();
            service.participant = new CandidateParticipantImpl(rig.repository, CLOCK);
            service.transactions = rig.support;
            var workflow = new CandidateWorkflow(rig.repository, rig.support, service, CLOCK);
            OperationId operation = new OperationId(UUID.randomUUID());
            rig.setRetainOperation(operation);
            rig.deleteInputs();

            var view = await(workflow.view(rig.session, rig.candidateId));
            assertEquals(Status.FAILED, view.status());
            assertEquals(Code.PERSISTENCE_ERROR, view.problem().code());
            var attach = rig.attach(new CandidateParticipantImpl(rig.repository, CLOCK),
                    new Write(rig.session, operation, null, null, null),
                    new Incoming(rig.taskId, 1, 1, rig.candidateId, rig.resourceId,
                            rig.preparation));
            assertEquals(Status.FAILED, attach.status());
            assertEquals(Code.PERSISTENCE_ERROR, attach.problem().code());
            var retained = await(workflow.retain(rig.session, rig.candidateId));
            assertEquals(Status.FAILED, retained.status());
            assertEquals(0, service.retainCalls.get());
            assertEquals(CandidateRecord.State.RETAIN_PENDING, rig.candidate().state());
        }
    }

    @Test
    void adoptionLockMarksAndLinkCommitsTheAdoptedCandidate() {
        try (var rig = new Rig("adopt-lock-link")) {
            CandidateView view = availableView(rig);
            var participant = new CandidateParticipantImpl(rig.repository, CLOCK);
            var adoption = adoption(view);
            OperationId operation = new OperationId(UUID.randomUUID());
            var write = new Write(rig.session, operation, null, null, null);
            var frame = new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
            long before = rig.candidate().revision();

            Result<Unit> locked = await(rig.support.write(rig.session,
                    () -> participant.lock(write, adoption), r -> r.status() == Status.OK));

            assertEquals(Status.OK, locked.status());
            CandidateRecord afterLock = rig.candidate();
            assertEquals(CandidateRecord.State.AVAILABLE, afterLock.state());
            assertEquals(operation, afterLock.adoptOperationId());
            assertEquals(before + 1, afterLock.revision());
            assertNull(afterLock.adoptedAt());
            assertNull(afterLock.adoptedAssetId());

            Result<Unit> linked = await(rig.support.write(rig.session,
                    () -> participant.link(write, rig.candidateId, frame),
                    r -> r.status() == Status.OK));

            assertEquals(Status.OK, linked.status());
            CandidateRecord adopted = rig.candidate();
            assertEquals(CandidateRecord.State.ADOPTED, adopted.state());
            assertEquals(operation, adopted.adoptOperationId());
            assertEquals(frame.asset(), adopted.adoptedAssetId());
            assertEquals(frame.version(), adopted.adoptedVersionId());
            assertEquals(NOW, adopted.adoptedAt());
            assertEquals(before + 2, adopted.revision());
            assertEquals("候选已采用", adopted.message());
            assertEquals(view.revision(), before);
        }
    }

    @Test
    void adoptionLockRejectsStaleRevisionImageSourceAndNonAdoptionCommands() {
        try (var rig = new Rig("adopt-lock-reject")) {
            CandidateView view = availableView(rig);
            var participant = new CandidateParticipantImpl(rig.repository, CLOCK);
            OperationId operation = new OperationId(UUID.randomUUID());
            var write = new Write(rig.session, operation, null, null, null);
            CandidateRecord before = rig.candidate();

            Result<Unit> staleRevision = await(rig.support.write(rig.session,
                    () -> participant.lock(write, adoption(new CandidateView(view.source(),
                            view.image(), view.revision() + 1))), r -> r.status() == Status.OK));
            Result<Unit> wrongImage = await(rig.support.write(rig.session,
                    () -> participant.lock(write, adoption(new CandidateView(view.source(),
                            new ResourceId(UUID.randomUUID()), view.revision()))),
                    r -> r.status() == Status.OK));
            Incoming incoming = new Incoming(rig.taskId, 1, 1, rig.candidateId, rig.resourceId,
                    rig.preparation);
            Result<Unit> nonAdoption = await(rig.support.write(rig.session,
                    () -> participant.lock(write, incoming), r -> r.status() == Status.OK));

            assertEquals(Code.STATE_CONFLICT, staleRevision.problem().code());
            assertEquals(Code.STATE_CONFLICT, wrongImage.problem().code());
            assertEquals(Code.STATE_CONFLICT, nonAdoption.problem().code());
            assertEquals(before, rig.candidate());

            await(rig.support.write(rig.session, () -> sql().update(
                    "UPDATE gen_task SET prompt='已变化的提示词' WHERE task_id=?",
                    rig.taskId.value().toString()), rows -> rows == 1));
            Result<Unit> staleSource = await(rig.support.write(rig.session,
                    () -> participant.lock(write, adoption(view)), r -> r.status() == Status.OK));

            assertEquals(Code.STATE_CONFLICT, staleSource.problem().code());
            assertEquals(before, rig.candidate());

            await(rig.support.write(rig.session, () -> rig.repository.markCandidateRejected(
                    rig.session, rig.candidateId, view.revision(), "已明确不采用"),
                    changed -> changed));
            Result<Unit> rejected = await(rig.support.write(rig.session,
                    () -> participant.lock(write, adoption(view)), r -> r.status() == Status.OK));
            assertEquals(Code.STATE_CONFLICT, rejected.problem().code());
            assertEquals(CandidateRecord.State.REJECTED, rig.candidate().state());
        }
    }

    @Test
    void failedAdoptionTransactionRollsBackTheLockAndLinkDecision() {
        try (var rig = new Rig("adopt-lock-rollback")) {
            CandidateView view = availableView(rig);
            var participant = new CandidateParticipantImpl(rig.repository, CLOCK);
            var adoption = adoption(view);
            OperationId operation = new OperationId(UUID.randomUUID());
            var write = new Write(rig.session, operation, null, null, null);
            var frame = new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
            long beforeRevision = rig.candidate().revision();

            Result<Unit> checked = await(rig.support.write(rig.session, () -> {
                var locked = participant.lock(write, adoption);
                if (locked.status() != Status.OK) return locked;
                return new Result<>(Status.CHECK, null, new Problem(Code.VERSION_CONFLICT,
                        "模拟 Core 发现双重过期", null, UUID.randomUUID(), List.of(), List.of(),
                        List.of(), List.of(), null));
            }, r -> r.status() == Status.OK));

            assertEquals(Status.CHECK, checked.status());
            assertAvailableWithoutLock(rig, beforeRevision);

            Result<Unit> linkFailed = await(rig.support.write(rig.session, () -> {
                var locked = participant.lock(write, adoption);
                if (locked.status() != Status.OK) return locked;
                return participant.link(write, new CandidateId(UUID.randomUUID()), frame);
            }, r -> r.status() == Status.OK));

            assertEquals(Code.STATE_CONFLICT, linkFailed.problem().code());
            assertAvailableWithoutLock(rig, beforeRevision);

            var before = rig.candidate();
            var noLockLink = await(rig.support.write(rig.session,
                    () -> participant.link(write, rig.candidateId, frame),
                    r -> r.status() == Status.OK));
            assertEquals(Code.STATE_CONFLICT, noLockLink.problem().code());
            assertEquals(before, rig.candidate());
        }
    }

    private CandidateView availableView(Rig rig) {
        var service = new RecordingCandidates();
        var participant = new CandidateParticipantImpl(rig.repository, CLOCK);
        service.participant = participant;
        service.transactions = rig.support;
        var workflow = new CandidateWorkflow(rig.repository, rig.support, service, CLOCK);
        var retained = await(workflow.retain(rig.session, rig.candidateId));
        assertEquals(Status.OK, retained.status());
        return retained.value();
    }

    private static Adoption adoption(CandidateView view) {
        return new Adoption(view, "采用画格", view.source().originalFrame(),
                view.source().inputs().stream().map(Link::input).toList(), null, null);
    }

    private static void assertAvailableWithoutLock(Rig rig, long revision) {
        CandidateRecord after = rig.candidate();
        assertEquals(CandidateRecord.State.AVAILABLE, after.state());
        assertNull(after.adoptOperationId());
        assertNull(after.adoptedAssetId());
        assertNull(after.adoptedVersionId());
        assertNull(after.adoptedAt());
        assertEquals(revision, after.revision());
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private static AssetCommandService receiptQuery(AtomicInteger calls,
                                                    Result<Lookup> response) {
        return (AssetCommandService) Proxy.newProxyInstance(
                AssetCommandService.class.getClassLoader(),
                new Class<?>[]{AssetCommandService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("receipt")) {
                        calls.incrementAndGet();
                        return java.util.concurrent.CompletableFuture.completedFuture(response);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static ResourceService releaseRecorder(AtomicInteger calls) {
        return (ResourceService) Proxy.newProxyInstance(
                ResourceService.class.getClassLoader(),
                new Class<?>[]{ResourceService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("release")) {
                        calls.incrementAndGet();
                        return java.util.concurrent.CompletableFuture.completedFuture(
                                CandidateResults.ok(Unit.DONE));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private final class Rig implements AutoCloseable {
        final Session session;
        final Path directory;
        final SqliteProjectStorage storage;
        final ProjectTxSupport support;
        final GenerationRepository repository = new GenerationRepository();
        final TaskId taskId = new TaskId(UUID.randomUUID());
        final CandidateId candidateId = new CandidateId(UUID.randomUUID());
        final ResourceId resourceId = new ResourceId(UUID.randomUUID());
        final PreparationId preparation = new PreparationId(UUID.randomUUID());
        final Endpoint endpoint = new Endpoint(UUID.randomUUID(), Mode.MOCK, null, "mock-image");
        final Ref shot = new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
        final Ref character = new Ref(new AssetId(UUID.randomUUID()),
                new VersionId(UUID.randomUUID()));
        final Ref originalFrame = new Ref(new AssetId(UUID.randomUUID()),
                new VersionId(UUID.randomUUID()));
        final Parameters parameters = new Parameters(1, 8, 8, null);

        Rig(String name) {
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
            seed();
        }

        private void seed() {
            OperationId operation = new OperationId(UUID.randomUUID());
            TaskRecord task = new TaskRecord(taskId, session.project(), operation,
                    TaskState.QUEUED, null, null, shot, originalFrame, endpoint, 1,
                    "雨夜电影感", parameters, 1, 0, 0, Support.UNKNOWN, Support.UNKNOWN, 1,
                    NOW, NOW, NOW, "等待执行");
            AttemptRecord attempt = new AttemptRecord(taskId, 1, AttemptRecord.Phase.PREPARED,
                    AttemptRecord.RemoteOutcome.NOT_SENT,
                    AttemptRecord.DeliveryState.NOT_STARTED, operation, NOW, null, null,
                    null, null, null, "等待发送", 0, null, null, null, null, null, "NONE");
            List<TaskInputRecord> inputs = List.of(
                    new TaskInputRecord(taskId, 1, shot, Use.SOURCE, "shot", null),
                    new TaskInputRecord(taskId, 2, character, Use.CHARACTER, "character:1",
                            "主角"));
            var intent = new SendIntentRecord(UUID.randomUUID(), false, taskId, 1, 1,
                    endpoint.mode(), endpoint.id(), endpoint.model(), task.configRevision(),
                    "digest", SendIntentRecord.State.CONFIRMED_SENT,
                    SendIntentRecord.SendEvidence.PROVIDER_RESPONSE, NOW, NOW, NOW, null, null);
            var call = new CallRecord(UUID.randomUUID(), intent.intentId(), taskId, 1, 1,
                    endpoint.mode(), endpoint.id(), endpoint.model(), intent.sendEvidence(),
                    AttemptRecord.RemoteOutcome.SUCCEEDED, "mock-response", 200, null,
                    NOW, NOW, NOW, null, null, null, 1, null, null, "MOCK");
            await(support.write(session, () -> {
                assertTrue(repository.insertConfirmation(session, task, inputs, attempt));
                assertTrue(repository.insertIntent(session, intent));
                assertTrue(repository.insertCall(session, call));
                assertTrue(repository.updateAttemptAfterSend(session, taskId, 1,
                        AttemptRecord.Phase.PREPARED, AttemptRecord.Phase.DELIVERING,
                        AttemptRecord.RemoteOutcome.SUCCEEDED,
                        AttemptRecord.DeliveryState.READY, null, null, null,
                        "候选已准备，待登记", 0));
                assertTrue(repository.updateTaskStatus(session, taskId, TaskState.QUEUED,
                        TaskState.RUNNING, NOW, "候选已准备，待登记"));
                assertTrue(repository.insertCandidate(session, candidate(1, 3)));
                return CandidateResults.<Unit>ok(Unit.DONE);
            }, result -> result.status() == Status.OK));
        }

        private CandidateRecord candidate(int ordinal, long revision) {
            return new CandidateRecord(candidateId, taskId, 1, ordinal,
                    CandidateRecord.State.RETAIN_PENDING, null,
                    "response-" + candidateId.value() + ".png", "digest", 8L, 0, null,
                    Media.PNG, 8, 8, Access.AVAILABLE, resourceId, preparation, revision,
                    null, null, null, null, null, NOW, null, null, null, "待登记");
        }

        void setRetainOperation(OperationId operation) {
            await(support.write(session, () -> {
                assertTrue(repository.setRetainOperation(session, candidateId, operation));
                return CandidateResults.<Unit>ok(Unit.DONE);
            }, result -> result.status() == Status.OK));
        }

        void addSecondCandidateWithSamePreparation() {
            CandidateRecord second = new CandidateRecord(new CandidateId(UUID.randomUUID()),
                    taskId, 1, 2, CandidateRecord.State.RETAIN_PENDING, null,
                    "response-second.png", "digest", 8L, 0, null, Media.PNG, 8, 8,
                    Access.AVAILABLE, resourceId, preparation, 1, null, null, null, null,
                    null, NOW, null, null, null, "重复准备试验");
            await(support.write(session, () -> {
                assertTrue(repository.insertCandidate(session, second));
                return CandidateResults.<Unit>ok(Unit.DONE);
            }, result -> result.status() == Status.OK));
        }

        void deleteInputs() {
            await(support.write(session, () -> {
                assertEquals(2, sql().update("DELETE FROM gen_task_input WHERE task_id=?",
                        taskId.value().toString()));
                return CandidateResults.<Unit>ok(Unit.DONE);
            }, result -> result.status() == Status.OK));
        }

        Result<Unit> attach(CandidateParticipantImpl participant, Write write, Incoming incoming) {
            return await(support.write(write.session(), () -> participant.attach(write, incoming),
                    result -> result.status() == Status.OK));
        }

        CandidateRecord candidate() {
            return await(support.read(session,
                    () -> repository.findCandidate(session, candidateId)));
        }

        TaskRecord task() {
            return await(support.read(session, () -> repository.findTask(session, taskId)));
        }

        AttemptRecord attempt() {
            return await(support.read(session, () -> repository.findAttempt(session, taskId, 1)));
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

    private static final class RecordingCandidates implements CandidateService {
        final AtomicInteger retainCalls = new AtomicInteger();
        final AtomicInteger attachCalls = new AtomicInteger();
        final List<Write> writes = new ArrayList<>();
        final List<Incoming> incomings = new ArrayList<>();
        final Deque<Result<Receipt>> results = new ArrayDeque<>();
        CandidateParticipantImpl participant;
        ProjectTxSupport transactions;

        void enqueue(Result<Receipt> result) {
            results.addLast(result);
        }

        @Override
        public CompletionStage<Result<Receipt>> retain(Write write, Incoming image) {
            retainCalls.incrementAndGet();
            writes.add(write);
            incomings.add(image);
            Result<Receipt> scheduled = results.pollFirst();
            boolean coreCommits = scheduled == null || scheduled.status() == Status.OK;
            if (participant != null) {
                attachCalls.incrementAndGet();
                Result<Unit> attached = transactions.write(write.session(),
                        () -> participant.attach(write, image),
                        result -> result.status() == Status.OK && coreCommits)
                        .toCompletableFuture().join();
                if (attached.status() != Status.OK) {
                    return java.util.concurrent.CompletableFuture.completedFuture(
                            new Result<>(attached.status(), null, attached.problem()));
                }
            }
            Result<Receipt> result = scheduled;
            if (result == null) {
                result = CandidateResults.ok(new Receipt(
                        new OpKey(write.session().project(), Action.RETAIN, write.id()),
                        NOW, List.of(), null, List.of(image.candidate().value()), 0, true,
                        UUID.randomUUID()));
            }
            return java.util.concurrent.CompletableFuture.completedFuture(result);
        }

        @Override
        public CompletionStage<Result<Receipt>> adopt(Write write,
                                                      org.panelweft.api.Adoption adoption) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Receipt>> clean(Write write,
                                                      org.panelweft.api.Cleanup confirmed) {
            throw new UnsupportedOperationException();
        }
    }
}

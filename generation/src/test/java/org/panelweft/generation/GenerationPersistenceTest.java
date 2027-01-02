package org.panelweft.generation;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.CandidateId;
import org.panelweft.api.Endpoint;
import org.panelweft.api.Media;
import org.panelweft.api.Mode;
import org.panelweft.api.OperationId;
import org.panelweft.api.Parameters;
import org.panelweft.api.PreparationId;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.Support;
import org.panelweft.api.TaskId;
import org.panelweft.api.Use;
import org.panelweft.api.VersionId;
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
class GenerationPersistenceTest {
    private static final Migration CORE = new Migration("core", 1, List.of(
            "CREATE TABLE project(singleton INTEGER PRIMARY KEY, id TEXT UNIQUE)",
            "CREATE TABLE core_probe(id INTEGER PRIMARY KEY)"));

    private static final GenerationRepository REPOSITORY = new GenerationRepository();
    private static final Instant T0 = Instant.parse("2026-12-26T08:00:00Z");

    @TempDir Path temp;
    private final UUID project = UUID.randomUUID();
    private final UUID sessionId = UUID.randomUUID();
    private final Session session = new Session(new ProjectId(project), new SessionId(sessionId));

    @Test
    void generationMigrationCreatesOnlyItsOwnedTablesAndIsContiguous() throws Exception {
        try (var original = storage(false)) {
            create(original);
        }
        try (var upgraded = storage(true)) {
            open(upgraded);
            var tables = read(upgraded, () -> sql().query(
                    "SELECT name FROM sqlite_schema WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name",
                    row -> row.getString(1)));
            assertEquals(List.of("core_probe", "gen_attempt", "gen_call", "gen_candidate",
                    "gen_plan_feedback", "gen_plan_replacement", "gen_remote_image", "gen_send_intent", "gen_task", "gen_task_input",
                    "project", "schema_version"), tables);
            var indexes = read(upgraded, () -> sql().query(
                    "SELECT name FROM sqlite_schema WHERE type='index' AND name LIKE 'gen_%' ORDER BY name",
                    row -> row.getString(1)));
            assertTrue(indexes.containsAll(List.of(
                    "gen_task_project_updated", "gen_task_project_state_updated",
                    "gen_task_plan_step", "gen_task_shot", "gen_task_original",
                    "gen_task_input_asset", "gen_send_intent_state", "gen_call_task_started",
                    "gen_candidate_task_attempt", "gen_candidate_resource", "gen_candidate_state")));
            assertEquals(List.of(1, 2, 3, 4, 5, 6), read(upgraded, () -> sql().query(
                    "SELECT version FROM schema_version WHERE module='generation' ORDER BY version",
                    row -> row.getInt(1))));
        }
    }

    @Test
    void readsAndWritesAllSixRecordTypesWithBoundValues() {
        Fixture fixture = fixture();
        try (var storage = storage(true)) {
            create(storage);
            open(storage);
            var support = new ProjectTxSupport(storage);

            boolean inserted = write(support, () -> {
                assertTrue(REPOSITORY.insertConfirmation(session, fixture.task, fixture.inputs, fixture.attempt));
                assertTrue(REPOSITORY.insertIntent(session, fixture.intent));
                assertTrue(REPOSITORY.insertCall(session, fixture.call));
                assertTrue(REPOSITORY.insertCandidate(session, fixture.candidate));
                return true;
            });
            assertTrue(inserted);

            read(support, () -> {
                assertEquals(fixture.task, REPOSITORY.findTask(session, fixture.task.taskId()));
                assertEquals(fixture.task,
                        REPOSITORY.findTaskByOperation(session, fixture.task.submitOperationId()));
                assertEquals(List.of(fixture.task), REPOSITORY.listTasks(session));
                assertEquals(fixture.inputs, REPOSITORY.findInputs(session, fixture.task.taskId()));
                assertEquals(fixture.attempt,
                        REPOSITORY.findAttempt(session, fixture.task.taskId(), 1));
                assertEquals(List.of(fixture.attempt),
                        REPOSITORY.listAttempts(session, fixture.task.taskId()));
                assertEquals(fixture.intent, REPOSITORY.findIntent(session, fixture.intent.intentId()));
                assertEquals(List.of(fixture.intent),
                        REPOSITORY.listIntents(session, fixture.task.taskId(), 1));
                assertEquals(fixture.call, REPOSITORY.findCallByIntent(session, fixture.intent.intentId()));
                assertEquals(fixture.candidate,
                        REPOSITORY.findCandidate(session, fixture.candidate.candidateId()));
                assertEquals(fixture.candidate, REPOSITORY.findCandidate(
                        session, fixture.task.taskId(), 1, 1));
                assertEquals(1, count("core_probe"));
                return true;
            });
        }

        // Reopen a fresh storage instance to prove the records are durable, not in-memory views.
        try (var reopened = storage(true)) {
            open(reopened);
            read(reopened, () -> {
                assertEquals(fixture.task, REPOSITORY.findTask(session, fixture.task.taskId()));
                assertEquals(fixture.candidate,
                        REPOSITORY.findCandidate(session, fixture.candidate.candidateId()));
                assertEquals(1, count("core_probe"));
                return true;
            });
        }
    }

    @Test
    void duplicateConfirmationAndCandidateAreRejectedWithoutTouchingCoreRows() {
        Fixture fixture = fixture();
        try (var storage = storage(true)) {
            create(storage);
            open(storage);
            var support = new ProjectTxSupport(storage);
            TaskRecord otherTask = new TaskRecord(new TaskId(UUID.randomUUID()),
                    fixture.task.projectId(), fixture.task.submitOperationId(), TaskState.QUEUED,
                    fixture.task.planId(), fixture.task.planStepId(), fixture.task.shot(),
                    fixture.task.originalFrame(), fixture.task.endpoint(), fixture.task.configRevision(),
                    fixture.task.prompt(), fixture.task.parameters(), fixture.task.requestedCount(),
                    fixture.task.availableCount(), fixture.task.percent(), fixture.task.canQuery(),
                    fixture.task.canCancel(), fixture.task.currentAttemptNo(), fixture.task.createdAt(),
                    fixture.task.confirmedAt(), fixture.task.updatedAt(), fixture.task.message());
            AttemptRecord otherAttempt = new AttemptRecord(otherTask.taskId(), 1,
                    fixture.attempt.phase(), fixture.attempt.remoteOutcome(),
                    fixture.attempt.deliveryState(), fixture.attempt.operationId(),
                    fixture.attempt.confirmedAt(), null, null, null, null, null, null,
                    0, null, null, null, null, null, fixture.attempt.feedbackState());
            TaskInputRecord otherInput = new TaskInputRecord(otherTask.taskId(), 1,
                    fixture.inputs.getFirst().input(), Use.SOURCE, "shot", null);

            write(support, () -> {
                assertTrue(REPOSITORY.insertConfirmation(session, fixture.task, fixture.inputs, fixture.attempt));
                assertFalse(REPOSITORY.insertConfirmation(session, otherTask, List.of(otherInput), otherAttempt));
                assertTrue(REPOSITORY.insertCandidate(session, fixture.candidate));
                CandidateRecord duplicateOrdinal = new CandidateRecord(new CandidateId(UUID.randomUUID()),
                        fixture.candidate.taskId(), 1, 1, CandidateRecord.State.EXPECTED,
                        null, null, null, null, 0, null, null, null, null, null,
                        null, null, 0, null, null, null, null, null, T0, null, null, null, null);
                CandidateRecord duplicateId = new CandidateRecord(fixture.candidate.candidateId(),
                        fixture.candidate.taskId(), 1, 2, CandidateRecord.State.EXPECTED,
                        null, null, null, null, 0, null, null, null, null, null,
                        null, null, 0, null, null, null, null, null, T0, null, null, null, null);
                assertFalse(REPOSITORY.insertCandidate(session, duplicateOrdinal));
                assertFalse(REPOSITORY.insertCandidate(session, duplicateId));
                return true;
            });

            read(support, () -> {
                assertEquals(1, count("gen_task"));
                assertEquals(2, count("gen_task_input"));
                assertEquals(1, count("gen_attempt"));
                assertEquals(1, count("gen_candidate"));
                assertEquals(1, count("core_probe"));
                return true;
            });
        }
    }

    @Test
    void vetoedAndExceptionalWritesLeaveNoGenerationRows() {
        Fixture fixture = fixture();
        try (var storage = storage(true)) {
            create(storage);
            open(storage);
            var support = new ProjectTxSupport(storage);

            assertFalse(write(support, () -> {
                assertTrue(REPOSITORY.insertConfirmation(session, fixture.task, fixture.inputs, fixture.attempt));
                assertTrue(REPOSITORY.insertIntent(session, fixture.intent));
                assertTrue(REPOSITORY.insertCall(session, fixture.call));
                assertTrue(REPOSITORY.insertCandidate(session, fixture.candidate));
                return false;
            }, ignored -> false));
            read(support, () -> {
                assertEquals(0, count("gen_task"));
                assertEquals(0, count("gen_task_input"));
                assertEquals(0, count("gen_attempt"));
                assertEquals(0, count("gen_send_intent"));
                assertEquals(0, count("gen_call"));
                assertEquals(0, count("gen_candidate"));
                return true;
            });

            var expected = new IllegalStateException("abort after writes");
            var error = assertThrows(CompletionException.class, () -> support.write(session, () -> {
                REPOSITORY.insertConfirmation(session, fixture.task, fixture.inputs, fixture.attempt);
                REPOSITORY.insertCandidate(session, fixture.candidate);
                throw expected;
            }, ignored -> true).toCompletableFuture().join());
            assertSame(expected, error.getCause());
            read(support, () -> {
                assertEquals(0, count("gen_task"));
                assertEquals(0, count("gen_attempt"));
                assertEquals(0, count("gen_candidate"));
                assertEquals(1, count("core_probe"));
                return true;
            });
        }
    }

    @Test
    void failedUpgradeStopsBeforeBindingAndKeepsPreviousVersion() throws Exception {
        try (var initial = storage(true)) {
            create(initial);
        }
        var broken = new Migration("generation", 7, List.of(
                "CREATE TABLE gen_broken(id INTEGER)",
                "INSERT INTO missing_table VALUES(1)"));
        try (var upgrade = new SqliteProjectStorage(withMigrations(broken))) {
            await(upgrade.openExclusive(project, directory()));
            assertThrows(CompletionException.class, () -> await(upgrade.migrate(project)));
            assertThrows(RuntimeException.class, () -> upgrade.bind(project, sessionId));
            assertThrows(RuntimeException.class, () -> await(upgrade.write(project, sessionId,
                    () -> sql().update("INSERT INTO gen_task(task_id) VALUES('x')"), ignored -> true)));
        }
        try (var check = storage(true)) {
            open(check);
            var versions = read(check, () -> sql().query(
                    "SELECT version FROM schema_version WHERE module='generation' ORDER BY version",
                    row -> row.getInt(1)));
            assertEquals(List.of(1, 2, 3, 4, 5, 6), versions);
            assertEquals(List.of(), read(check, () -> sql().query(
                    "SELECT name FROM sqlite_schema WHERE name='gen_broken'", row -> row.getString(1))));
        }
    }

    @Test
    void callEvidenceMustBelongToTheSameTaskAndAttemptAsItsIntent() {
        Fixture fixture = fixture();
        try (var storage = storage(true)) {
            create(storage);
            open(storage);
            var support = new ProjectTxSupport(storage);
            TaskId otherTaskId = new TaskId(UUID.randomUUID());
            OperationId otherOperation = new OperationId(UUID.randomUUID());
            TaskRecord otherTask = new TaskRecord(otherTaskId, fixture.task.projectId(),
                    otherOperation, TaskState.QUEUED, null, null, fixture.task.shot(),
                    fixture.task.originalFrame(), fixture.task.endpoint(),
                    fixture.task.configRevision(), fixture.task.prompt(),
                    fixture.task.parameters(), fixture.task.requestedCount(),
                    fixture.task.availableCount(), fixture.task.percent(),
                    fixture.task.canQuery(), fixture.task.canCancel(), 1, T0, T0, T0,
                    "another");
            AttemptRecord otherAttempt = new AttemptRecord(otherTaskId, 1,
                    AttemptRecord.Phase.PREPARED, AttemptRecord.RemoteOutcome.NOT_SENT,
                    AttemptRecord.DeliveryState.NOT_STARTED, otherOperation, T0, null, null,
                    null, null, null, null, 0, null, null, null, null, null, "NONE");
            TaskInputRecord otherInput = new TaskInputRecord(otherTaskId, 1,
                    fixture.inputs.getFirst().input(), Use.SOURCE, "shot", null);
            AttemptRecord secondAttempt = new AttemptRecord(fixture.task.taskId(), 2,
                    AttemptRecord.Phase.PREPARED, AttemptRecord.RemoteOutcome.NOT_SENT,
                    AttemptRecord.DeliveryState.NOT_STARTED, new OperationId(UUID.randomUUID()),
                    T0, null, null, null, null, null, null, 0, null, null, null, null, null,
                    "NONE");

            write(support, () -> {
                assertTrue(REPOSITORY.insertConfirmation(session, fixture.task,
                        fixture.inputs, fixture.attempt));
                assertTrue(REPOSITORY.insertIntent(session, fixture.intent));
                assertTrue(REPOSITORY.insertConfirmation(session, otherTask, List.of(otherInput),
                        otherAttempt));
                assertTrue(REPOSITORY.insertAttempt(session, secondAttempt));
                assertFalse(REPOSITORY.insertCall(session, callFor(fixture.call,
                        otherTaskId, 1)));
                assertFalse(REPOSITORY.insertCall(session, callFor(fixture.call,
                        fixture.task.taskId(), 2)));
                assertEquals(0, count("gen_call"));
                assertTrue(REPOSITORY.insertCall(session, fixture.call));
                return true;
            });
            assertEquals(1, read(support, () -> count("gen_call")));
        }
    }

    // ---------------------------------------------------------------------

    private Fixture fixture() {
        UUID taskId = UUID.randomUUID();
        UUID intentId = UUID.randomUUID();
        UUID shotAsset = UUID.randomUUID();
        UUID shotVersion = UUID.randomUUID();
        UUID originalAsset = UUID.randomUUID();
        UUID originalVersion = UUID.randomUUID();
        UUID endpoint = UUID.randomUUID();
        Ref shot = new Ref(new AssetId(shotAsset), new VersionId(shotVersion));
        Ref originalFrame = new Ref(new AssetId(originalAsset), new VersionId(originalVersion));
        Endpoint endpointValue = new Endpoint(endpoint, Mode.REAL, "https://provider.invalid/v1", "test-model");
        OperationId submit = new OperationId(UUID.randomUUID());
        TaskRecord task = new TaskRecord(new TaskId(taskId), new ProjectId(project), submit,
                TaskState.QUEUED, null, null, shot, originalFrame, endpointValue, 7,
                "把这张分镜改成夜空。", new Parameters(1, 1024, 1024, "1:1"), 1,
                0, 0, Support.UNKNOWN, Support.UNKNOWN, 1, T0, T0, T0, "等待调度");
        List<TaskInputRecord> inputs = List.of(
                new TaskInputRecord(task.taskId(), 1, shot, Use.SOURCE, "shot", null),
                new TaskInputRecord(task.taskId(), 2, originalFrame, Use.CHARACTER, "character:1", "角色甲"));
        AttemptRecord attempt = new AttemptRecord(task.taskId(), 1, AttemptRecord.Phase.PREPARED,
                AttemptRecord.RemoteOutcome.NOT_SENT, AttemptRecord.DeliveryState.NOT_STARTED,
                submit, T0, null, null, null, null, null, null, 0,
                null, null, null, null, null, "NONE");
        SendIntentRecord intent = new SendIntentRecord(intentId, true, task.taskId(), 1, 1,
                Mode.REAL, endpoint, "test-model", 7, "a".repeat(64),
                SendIntentRecord.State.PREPARED, SendIntentRecord.SendEvidence.NOT_STARTED,
                T0, null, null, null, null);
        CallRecord call = new CallRecord(UUID.randomUUID(), intentId, task.taskId(), 1, 1,
                Mode.REAL, endpoint, "test-model", SendIntentRecord.SendEvidence.PROVIDER_RESPONSE,
                AttemptRecord.RemoteOutcome.SUCCEEDED, "req-1", 200, null,
                T0, T0.plusSeconds(1), T0.plusSeconds(2), 11, 7, 18, 1,
                new BigDecimal("12.34"), "USD", "PROVIDER");
        UUID candidate = UUID.randomUUID();
        CandidateRecord candidateRecord = new CandidateRecord(new CandidateId(candidate), task.taskId(),
                1, 1, CandidateRecord.State.AVAILABLE, "item-1", "temp/item-1.png",
                "b".repeat(64), 4096L, 2, null, Media.PNG, 1024, 1024, Access.AVAILABLE,
                new ResourceId(UUID.randomUUID()), new PreparationId(UUID.randomUUID()), 5L,
                new OperationId(UUID.randomUUID()), null, null, null, null, T0, T0.plusSeconds(3),
                null, null, "可用");
        return new Fixture(task, inputs, attempt, intent, call, candidateRecord);
    }

    private static CallRecord callFor(CallRecord base, TaskId taskId, int attemptNo) {
        return new CallRecord(UUID.randomUUID(), base.intentId(), taskId, attemptNo,
                base.callNo(), base.mode(), base.endpointId(), base.model(),
                base.sentEvidence(), base.remoteOutcome(), base.providerRequestId(),
                base.httpStatus(), base.errorCode(), base.startedAt(), base.remoteAckAt(),
                base.endedAt(), base.inputTokens(), base.outputTokens(), base.totalTokens(),
                base.reportedImageCount(), base.costAmount(), base.currency(), base.usageSource());
    }

    private record Fixture(TaskRecord task, List<TaskInputRecord> inputs, AttemptRecord attempt,
                           SendIntentRecord intent, CallRecord call, CandidateRecord candidate) {}

    private List<Migration> withMigrations(Migration... extra) {
        var all = new ArrayList<Migration>(List.of(CORE));
        all.addAll(GenerationSchema.migrations());
        all.addAll(List.of(extra));
        return all;
    }

    private SqliteProjectStorage storage(boolean withGeneration) {
        return withGeneration ? new SqliteProjectStorage(withMigrations()) : new SqliteProjectStorage(List.of(CORE));
    }

    private Path directory() {
        return temp.resolve("project-#1");
    }

    private void create(SqliteProjectStorage storage) {
        await(storage.create(project, directory(), () -> {
            assertEquals(false, Files.exists(directory().resolve("panelweft.sqlite")));
        }, () -> {
            sql().update("INSERT INTO project(singleton,id) VALUES(1,?)", project.toString());
            sql().update("INSERT INTO core_probe(id) VALUES(1)");
        }));
    }

    private void open(SqliteProjectStorage storage) {
        await(storage.openExclusive(project, directory()));
        await(storage.migrate(project));
        storage.bind(project, sessionId);
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private <T> T write(ProjectTxSupport support, java.util.function.Supplier<T> work) {
        return await(support.write(session, work, ignored -> true));
    }

    private <T> T write(ProjectTxSupport support, java.util.function.Supplier<T> work,
                        java.util.function.Predicate<T> commitIf) {
        return await(support.write(session, work, commitIf));
    }

    private <T> T read(ProjectTxSupport support, java.util.function.Supplier<T> work) {
        return await(support.read(session, work));
    }

    private <T> T read(SqliteProjectStorage storage, java.util.function.Supplier<T> work) {
        return await(storage.read(project, sessionId, work));
    }

    private static int count(String table) {
        return sql().query("SELECT count(*) FROM " + table, row -> row.getInt(1)).getFirst();
    }
}

package org.panelweft.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.GenerationPort;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.candidate.ResponseStore;
import org.panelweft.generation.provider.*;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.generation.store.*;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.generation.task.GenerationPreview;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** INT-B20-16. Create the old schema through persistence. Never rewrite an applied migration. */
class GenerationMigrationTest {
    // Published V1/V2 scripts from main (f703384) and PR20 (99c324d); V3/V4 add
    // gen_remote_image / fetch_claim from PR24 after #20 was merged to main.
    private static final List<String> CHECKSUMS = List.of(
            "d861771ba01fd6a2b11dfcdf3532b6022deb8698d96497bccf3bd2c5199c07c9",
            "fae4146aec3d43bd34ee2cbf7cc9f3194b33360d73fdc407fd9e536435e992c5",
            "1367b03cba736382d2fb79bfe0e5098000e8dbf557e9959c0221318c6f659103",
            "d97a56250bd0eb621062fa198590f21b720351c530fab685acc2f91f94e319e9",
            "c60a513499581f6218ef86fe0ff5b405e6ea528b45d0e35b47b51e7bf892d9e6",
            "f1a51efbe196e7872e7f2ca9b724a8837a2e8996fa43efe5a3484cecd50ec3c4");
    private final GenerationRepository repository = new GenerationRepository();
    private final ProjectId project = new ProjectId(randomUUID());
    private final TaskId task = new TaskId(randomUUID());
    private final OperationId confirmation = new OperationId(randomUUID());
    @TempDir Path root;

    private record Applied(int version, String checksum, String at) {}
    private record History(TaskRecord task, AttemptRecord attempt, SendIntentRecord intent, CallRecord call,
                           CandidateRecord candidate, Receipt receipt) {}

    @ParameterizedTest @ValueSource(ints = {1, 4, 5, 6})
    void int16UpgradeAndReopenPreserveRegisteredCandidateAndOriginals(int version) throws Exception {
        var directory = root.resolve("历史项目");
        var home = root.resolve("catalog");
        var historical = new Historical(version);
        History original;
        String owner;
        byte[] bytes;
        try (var runtime = version == 6 ? ProjectRuntime.production(home) : ProjectRuntime.assemble(home, historical)) {
            value(runtime.create(new CreateProject(project, new OperationId(randomUUID()), directory, "历史", null)));
            var session = value(runtime.open(null, project, directory)).session();
            var member = new ShotMember(new DraftId(randomUUID()), null, null, new AssetEdit(Kind.SHOT,
                    null, null, "清晨", new TextContent("海上日出", "", ""), List.of(), null, null, null));
            var write = new Write(session, new OperationId(randomUUID()), null, new DraftMark(member.local(), 1), null);
            var saved = value(runtime.structures().saveShots(write, new ShotOrder(0, List.of(member), List.of(), null)));
            var shot = saved.versions().getFirst().saved();
            var entry = new Location(View.GENERATE, session, shot.asset(), shot, null, null, null, null, null, null, null, null);
            var draft = new GenerationDraft(task, List.of(), null, "远景", new Parameters(1, null, null, null),
                    LocalGeneration.MOCK.endpoint().id());
            var local = runtime.localGeneration().orElseThrow();
            var preview = value(local.execute(session, b -> b.preview(entry, draft)));
            if (version == 1) {
                value(local.execute(session, b -> b.submit(preview, confirmation)));
                retainV1(runtime, historical.transactions, preview, directory);
            } else {
                value(local.execute(session, b -> b.generate(preview, confirmation)));
            }
            original = history(runtime, session, directory);
            owner = version == 1 ? null : session.id().value().toString();
            bytes = originalBytes(runtime, session, directory, original.candidate());
            value(runtime.close(session));
        }
        var initial = applied(directory);
        assertEquals(CHECKSUMS.subList(0, version),
                initial.stream().map(Applied::checksum).toList());
        List<Applied> upgraded = null;
        for (int pass = 0; pass < 2; pass++) {
            try (var runtime = ProjectRuntime.production(home)) {
                var session = value(runtime.open(null, project, directory)).session();
                var backups = directory.resolve("backups");
                if (version < 6) {
                    try (var files = Files.list(backups)) {
                        var copies = files.filter(Files::isDirectory).toList();
                        assertEquals(1, copies.size());
                        assertEquals(initial, applied(copies.getFirst()));
                    }
                } else {
                    assertTrue(Files.notExists(backups));
                }
                var now = applied(directory);
                assertEquals(List.of(1, 2, 3, 4, 5, 6), now.stream().map(Applied::version).toList());
                assertEquals(CHECKSUMS, now.stream().map(Applied::checksum).toList());
                assertEquals(initial, now.subList(0, initial.size()));
                if (pass == 0) upgraded = now;
                else assertEquals(upgraded, now);
                assertEquals(owner, SqliteProjectStorage.inspect(directory, () -> sql().query(
                        "SELECT preparation_session FROM gen_candidate", row -> row.getString(1)).getFirst()));
                var local = runtime.localGeneration().orElseThrow();
                assertEquals(TaskState.SUCCEEDED, value(local.reconcile(session, task, 1)).state());
                value(local.execute(session, b -> {
                    assertEquals(0, b.calls());
                    return b.view(original.candidate().candidateId());
                }));
                assertEquals(original, history(runtime, session, directory));
                assertArrayEquals(bytes, originalBytes(runtime, session, directory, original.candidate()));
                value(runtime.close(session));
            }
        }
    }

    @Test void int16SameVersionDifferentChecksumRefusesOpenWithoutChangingHistory() {
        var directory = root.resolve("conflict");
        var versions = GenerationSchema.migrations();
        // Even an equivalent column definition must not replace the recorded text of another V2.
        var other = new Migration("generation", 2,
                List.of(versions.get(1).statements().getFirst() + " /* branch-only */"));
        try (var branch = new ProjectRuntime(root.resolve("branch"), List.of(versions.getFirst(), other))) {
            value(branch.create(new CreateProject(project, new OperationId(randomUUID()), directory, "分支", null)));
        }
        var history = applied(directory);
        assertNotEquals(CHECKSUMS.get(1), history.get(1).checksum());
        try (var runtime = ProjectRuntime.production(root.resolve("catalog"))) {
            assertEquals(Status.FAILED, await(runtime.open(null, project, directory)).status());
            assertTrue(runtime.session().isEmpty());
        }
        assertEquals(history, applied(directory));
    }

    private List<Applied> applied(Path directory) {
        return SqliteProjectStorage.inspect(directory, () -> {
            assertEquals(List.of("ok"), sql().query("SELECT * FROM pragma_integrity_check", r -> r.getString(1)));
            assertTrue(sql().query("SELECT * FROM pragma_foreign_key_check", r -> true).isEmpty());
            return sql().query("SELECT version,checksum,applied FROM schema_version WHERE module='generation' ORDER BY version",
                    r -> new Applied(r.getInt(1), r.getString(2), r.getString(3)));
        });
    }

    private History history(ProjectRuntime runtime, Session session, Path directory) {
        var candidate = SqliteProjectStorage.inspect(directory, () -> repository.findCandidate(session, task, 1, 1));
        var key = new OpKey(project, Action.RETAIN, candidate.retainOperationId());
        var receipt = value(runtime.commands().receipt(new Query(session, randomUUID()), key)).outcome();
        assertEquals(Status.OK, receipt.status());
        assertEquals(List.of(candidate.candidateId().value()), receipt.value().objects());
        return SqliteProjectStorage.inspect(directory, () -> {
            var current = repository.findTaskByOperation(session, confirmation);
            var attempt = repository.findAttempt(session, task, 1);
            var intent = repository.listIntents(session, task, 1).getFirst();
            var call = repository.findCallByIntent(session, intent.intentId());
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, call.remoteOutcome());
            assertEquals(Mode.MOCK, call.mode());
            assertEquals(TaskState.SUCCEEDED, current.state());
            assertEquals(AttemptRecord.Phase.CLOSED, attempt.phase());
            assertFalse(repository.hasOpenAttempt(session));
            assertEquals(CandidateRecord.State.AVAILABLE, candidate.state());
            for (var source : List.of("gen_task", "gen_send_intent", "gen_attempt", "gen_call", "gen_candidate",
                    "resource", "preparation", "resource_hold WHERE purpose IN ('CANDIDATE','PENDING')",
                    "receipt r JOIN operation o ON o.seq=r.op WHERE o.action='RETAIN'")) {
                assertEquals(1, sql().query("SELECT count(*) FROM " + source, r -> r.getInt(1)).getFirst(), source);
            }
            assertEquals(List.of(candidate.preparationId().value().toString()), sql().query("""
                    SELECT p.id FROM preparation p JOIN resource_hold h ON h.resource_id=p.resource_id
                     WHERE p.state='CONSUMED' AND p.locked_op IS NULL AND h.purpose='CANDIDATE'
                       AND h.holder=? AND h.resource_id=?""", r -> r.getString(1),
                    candidate.candidateId().value().toString(), candidate.resourceId().value().toString()));
            return new History(current, attempt, intent, call, candidate, receipt.value());
        });
    }

    private static byte[] originalBytes(ProjectRuntime runtime, Session session, Path directory, CandidateRecord row)
            throws Exception {
        var bytes = Files.readAllBytes(directory.resolve(".generation-responses").resolve(row.tempRef()));
        assertEquals(row.downloadedSha256(), ResponseStore.sha256(bytes));
        try (var handle = value(runtime.resources().acquire(new Query(session, randomUUID()),
                new ReadImage(row.resourceId(), ReadUse.ORIGINAL, null, null, null)));
             var stream = handle.stream()) {
            assertArrayEquals(bytes, stream.readAllBytes());
        }
        return bytes;
    }

    /** Register the original prefix while keeping the real participant, project writer and service bindings. */
    private static final class Historical implements GenerationModule {
        private final int version;
        Historical(int version) { this.version = version; }
        private final ProjectGeneration module = new ProjectGeneration();
        private ProjectTxSupport transactions;
        @Override public List<Migration> migrations() { return GenerationSchema.migrations().subList(0, version); }
        @Override public CandidateParticipant participant() { return module.participant(); }
        @Override public GenerationPort connect(Services services) {
            transactions = new ProjectTxSupport(services.transactions());
            return module.connect(services);
        }
    }

    // Only the historical B candidate insert needs V1 SQL. Today's two-stage landing writes a V2-only column.
    private void retainV1(ProjectRuntime runtime, ProjectTxSupport tx, GenerationPreview preview, Path directory)
            throws Exception {
        var session = preview.session();
        var endpoint = preview.endpoint();
        var intent = randomUUID();
        var candidate = new CandidateId(randomUUID());
        var operation = new OperationId(randomUUID());
        var start = Instant.now();
        assertTrue(await(tx.write(session, () -> repository.insertIntent(session, new SendIntentRecord(intent, false,
                task, 1, 1, Mode.MOCK, endpoint.id(), endpoint.model(), preview.settingRevision(), "legacy-preview",
                SendIntentRecord.State.PREPARED, SendIntentRecord.SendEvidence.NOT_STARTED, start, null, null, null, null))
                && repository.claimSending(session, intent, task, 1, start), Boolean::booleanValue)));
        var provider = new MockImageProvider();
        var result = await(provider.submit(new ProviderRequest(intent, task, 1, endpoint, preview.prompt(),
                preview.parameters()), new CredentialGuard(runtime.credentials(), new EndpointCapabilityCache())));
        assertEquals(1, provider.calls());
        var now = Instant.now();
        var bytes = result.images().getFirst().bytes();
        var file = directory.resolve(".generation-responses").resolve("response-" + candidate.value() + ".png");
        Files.write(file, bytes);
        var ready = value(runtime.resources().prepare(session, file));
        var image = ready.image();
        assertTrue(await(tx.write(session, () -> {
            assertTrue(repository.updateIntentAfterSend(session, intent, SendIntentRecord.State.SENDING,
                    SendIntentRecord.State.CONFIRMED_SENT, result.sendEvidence(), now, null, null));
            assertTrue(repository.insertCall(session, new CallRecord(randomUUID(), intent, task, 1, 1, Mode.MOCK,
                    endpoint.id(), endpoint.model(), result.sendEvidence(), result.remoteOutcome(),
                    result.providerRequestId(), result.httpStatus(), null, start, now, now, null, null, null,
                    result.reportedImageCount(), null, null, result.usageSource())));
            assertTrue(repository.updateAttemptAfterSend(session, task, 1, AttemptRecord.Phase.SENDING,
                    AttemptRecord.Phase.DELIVERING, result.remoteOutcome(), AttemptRecord.DeliveryState.READY,
                    null, null, null, null, 0));
            return sql().update("""
                    INSERT INTO gen_candidate(candidate_id,task_id,attempt_no,ordinal,state,temp_ref,downloaded_sha256,
                        byte_size,media,width,height,access,resource_id,preparation_id,retain_operation_id,created_at)
                    VALUES(?,?,1,1,'RETAIN_PENDING',?,?,?,?,?,?,?,?,?,?,?)""",
                    candidate.value().toString(), task.value().toString(), file.getFileName().toString(),
                    ResponseStore.sha256(bytes), bytes.length, image.format().name(), image.width(), image.height(),
                    image.access().name(), image.id().value().toString(), ready.preparation().value().toString(),
                    operation.value().toString(), start.toString()) == 1;
        }, Boolean::booleanValue)));
        value(runtime.candidates().retain(new Write(session, operation, null, null, null),
                new Incoming(task, 1, 1, candidate, image.id(), ready.preparation())));
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(15, TimeUnit.SECONDS).join();
    }

    private static <T> T value(CompletionStage<Result<T>> stage) {
        var result = await(stage);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }
}

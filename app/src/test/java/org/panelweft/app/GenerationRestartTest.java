package org.panelweft.app;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.GenerationPort;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.candidate.ResponseStore;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CallRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.SendIntentRecord;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.generation.task.GenerationPreview;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** INT-B20-06 and 11–13. No in-memory state, preview registry or provider survives the child JVM. */
class GenerationRestartTest {
    private static Ref createLegacyProject(Path home, Path directory, ProjectId project) {
        Ref shot;
        try (var legacy = new ProjectRuntime(home, List.of())) {
            value(legacy.create(new CreateProject(project, id(), directory, "旧项目", null)));
            var session = value(legacy.open(null, project, directory)).session();
            var edit = new AssetEdit(Kind.SHOT, null, null, "潮汐", new TextContent("海边灯塔", "", ""),
                    List.of(), null, null, null);
            var member = new ShotMember(new DraftId(randomUUID()), null, null, edit);
            var write = new Write(session, id(), null, new DraftMark(new DraftId(randomUUID()), 1), null);
            var saved = value(legacy.structures().saveShots(write, new ShotOrder(0, List.of(member), List.of(), null)));
            shot = saved.versions().getFirst().saved();
            value(legacy.acknowledge(legacy.session(), saved.key(), Status.OK));
            value(legacy.close(session));
        }
        assertTrue(SqliteProjectStorage.inspect(directory, () -> sql().query(
                "SELECT 1 FROM sqlite_master WHERE name='gen_task'", row -> true).isEmpty()));
        return shot;
    }

    private enum Exit {
        COMMITTED(0), BEFORE_RETAIN(11), BEFORE_PREPARE(12), PREPARED(13);
        final int code;
        Exit(int code) { this.code = code; }
    }

    private static void runChild(Path directory, TaskId task, OperationId confirmation, Exit exit) throws Exception {
        var java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
                "-Djava.awt.headless=true", "-cp", cp, GenerationRestartTest.class.getName(),
                directory.toUri().toASCIIString(), task.value().toString(), confirmation.value().toString(), exit.name())
                .inheritIO().start();
        try {
            assertTrue(child.waitFor(45, TimeUnit.SECONDS), "generation JVM timed out");
            assertEquals(exit.code, child.exitValue(), exit.name());
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        }
    }

    @Test void upgradedProjectRecoversUndeliveredRetainAcrossJvmAndProjectSwitch(@TempDir Path root)
            throws Exception {
        var directory = root.resolve("旧项目 #1");
        var home = root.resolve("catalog");
        var project = new ProjectId(randomUUID());
        var shot = createLegacyProject(home, directory, project);
        var task = new TaskId(randomUUID());
        var confirmation = id();
        runChild(directory, task, confirmation, Exit.COMMITTED);
        var operation = new OperationId(UUID.fromString(Files.readString(root.resolve("committed.id"))));
        var key = new OpKey(project, Action.RETAIN, operation);
        try (var runtime = ProjectRuntime.production(home)) {
            var session = value(runtime.open(null, project, directory)).session();
            var local = runtime.localGeneration().orElseThrow();
            var pending = value(runtime.pending(runtime.session()));
            assertEquals(List.of(key), pending.stream().map(PendingOperation::key).toList());
            var candidate = pending.getFirst().candidate();
            var before = snapshot(directory, session, task, confirmation);
            assertEquals(candidate, before.candidateId());
            assertEquals(operation, before.retainOperationId());
            assertEquals(pending.getFirst().resource(), before.resourceId());
            var query = new Query(session, randomUUID());
            var original = value(runtime.commands().receipt(query, key)).outcome();
            assertEquals(Status.OK, original.status());
            assertEquals(List.of(candidate.value()), original.value().objects());
            var status = value(local.reconcile(session, task, 1));
            assertEquals(TaskState.SUCCEEDED, status.state());
            assertEquals(1, status.available());
            var view = value(local.execute(session, b -> b.view(candidate)));
            assertEquals(shot, view.source().shot());
            assertEquals(task, view.source().task());
            assertEquals(before.resourceId(), view.image());
            assertEquals(Access.AVAILABLE, value(runtime.resources().inspect(query, view.image())).access());
            assertEquals(view, value(local.execute(session, b -> b.reconcileRetained(candidate))));
            assertEquals(0, calls(local, session));
            value(runtime.acknowledge(runtime.session(), key, Status.OK));

            var other = value(runtime.create(new CreateProject(new ProjectId(randomUUID()), id(),
                    root.resolve("other"), "其他项目", null)));
            var next = value(runtime.open(session, other.id(), other.directory())).session();
            assertEquals(Code.SESSION_INVALID, local.status(query, task).toCompletableFuture().join().problem().code());
            assertEquals(Status.FAILED, local.status(new Query(next, randomUUID()), task).toCompletableFuture().join().status());
            assertEquals(Status.FAILED, local.execute(next, b -> b.view(candidate)).toCompletableFuture().join().status());
            assertTrue(value(runtime.pending(runtime.session())).isEmpty());
            var back = value(runtime.open(next, project, directory)).session();
            assertTrue(value(runtime.pending(runtime.session())).isEmpty());
            assertEquals(original, value(runtime.commands().receipt(new Query(back, randomUUID()), key)).outcome());
            assertEquals(before, snapshot(directory, back, task, confirmation));
            assertEquals(0, calls(local, back));
            value(runtime.close(back));
        }
    }

    @Test void int11RetainIntentWithoutCoreAcceptanceClosesUnderOriginalKey(@TempDir Path root) throws Exception {
        recoverInterrupted(root, Exit.BEFORE_RETAIN);
    }

    @Test void int12PreparingBeforeCoreCallRecoversOriginalResponse(@TempDir Path root) throws Exception {
        recoverInterrupted(root, Exit.BEFORE_PREPARE);
    }

    @Test void int13LostPreparationReleasesOldTokenAndReusesOriginalResource(@TempDir Path root) throws Exception {
        recoverInterrupted(root, Exit.PREPARED);
    }

    private record Preparation(PreparationId id, ResourceId resource, UUID session) {}
    private record Evidence(Ref shot, SendIntentRecord intent, CallRecord call) {}

    private static Evidence evidence(Path directory, Session session, TaskId task) {
        return SqliteProjectStorage.inspect(directory, () -> {
            var repository = new GenerationRepository();
            var intents = repository.listIntents(session, task, 1);
            assertEquals(1, intents.size());
            var intent = intents.getFirst();
            var call = repository.findCallByIntent(session, intent.intentId());
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, call.remoteOutcome());
            return new Evidence(repository.findTask(session, task).shot(), intent, call);
        });
    }

    private static int count(String table, Object... args) {
        return sql().query("SELECT count(*) FROM " + table, r -> r.getInt(1), args).getFirst();
    }

    // Inspect the WAL before exclusive open can release obsolete preparations.
    private static List<Preparation> atExit(Path directory, Exit exit) {
        return SqliteProjectStorage.inspect(directory, () -> {
            assertEquals(0, count("operation WHERE action='RETAIN'"));
            assertEquals(0, count("resource_hold WHERE purpose IN ('PENDING','CANDIDATE')"));
            assertEquals(1, count("gen_call WHERE remote_outcome='SUCCEEDED'"));
            assertEquals(1, count("gen_candidate WHERE state=?",
                    exit == Exit.BEFORE_RETAIN ? "RETAIN_PENDING" : "PREPARING"));
            var held = sql().query("""
                    SELECT id,resource_id,session_id FROM preparation WHERE state='HELD' AND locked_op IS NULL""",
                    r -> new Preparation(new PreparationId(UUID.fromString(r.getString(1))),
                            new ResourceId(UUID.fromString(r.getString(2))), UUID.fromString(r.getString(3))));
            assertEquals(exit == Exit.BEFORE_PREPARE ? 0 : 1, held.size());
            assertEquals(held.size(), count("resource"));
            assertEquals(held.size(), count("preparation"));
            return held;
        });
    }

    private static void recoverInterrupted(Path root, Exit exit) throws Exception {
        var directory = root.resolve("中断 #1");
        var home = root.resolve("catalog");
        var project = new ProjectId(randomUUID());
        var shot = createLegacyProject(home, directory, project);
        var task = new TaskId(randomUUID());
        var confirmation = id();
        runChild(directory, task, confirmation, exit);
        var old = atExit(directory, exit);
        boolean expired = exit == Exit.BEFORE_RETAIN;
        try (var runtime = ProjectRuntime.production(home)) {
            var session = value(runtime.open(null, project, directory)).session();
            var local = runtime.localGeneration().orElseThrow();
            var repository = new GenerationRepository();
            var source = evidence(directory, session, task);
            assertEquals(shot, source.shot());
            var before = SqliteProjectStorage.inspect(directory, () -> {
                assertTrue(repository.hasOpenAttempt(session));
                assertTrue(repository.hasSuccessfulResponseEvidence(session, task, 1));
                assertEquals(old.size(), count("preparation WHERE state='RELEASED'"));
                assertEquals(0, count("operation WHERE action='RETAIN'"));
                return repository.findCandidate(session, task, 1, 1);
            });
            if (expired) {
                assertNotNull(before.retainOperationId());
                assertEquals(old.getFirst().id(), before.preparationId());
                assertEquals(old.getFirst().resource(), before.resourceId());
            } else {
                assertNull(before.retainOperationId());
                assertNull(before.preparationId());
                assertNull(before.resourceId());
            }
            var file = directory.resolve(".generation-responses").resolve(before.tempRef());
            var original = Files.readAllBytes(file);
            assertTrue(original.length > 0);
            assertEquals(before.byteSize().longValue(), original.length);
            assertEquals(before.downloadedSha256(), ResponseStore.sha256(original));

            value(runtime.reconcile(session));
            var after = recovered(directory, session, task, confirmation, old, expired);
            assertEquals(before.candidateId(), after.candidateId());
            assertEquals(before.tempRef(), after.tempRef());
            assertEquals(before.downloadedSha256(), after.downloadedSha256());
            if (expired) assertEquals(before.retainOperationId(), after.retainOperationId());
            var key = new OpKey(project, Action.RETAIN, after.retainOperationId());
            var query = new Query(session, randomUUID());
            var result = value(runtime.commands().receipt(query, key)).outcome();
            assertEquals(expired ? Status.FAILED : Status.OK, result.status());
            if (!expired) assertEquals(List.of(after.candidateId().value()), result.value().objects());
            assertEquals(List.of(key), value(runtime.pending(runtime.session())).stream()
                    .map(PendingOperation::key).toList());

            value(runtime.reconcile(session));
            assertEquals(after, recovered(directory, session, task, confirmation, old, expired));
            assertEquals(result, value(runtime.commands().receipt(query, key)).outcome());
            assertEquals(source, evidence(directory, session, task));
            assertEquals(0, calls(local, session));
            assertArrayEquals(original, Files.readAllBytes(file));
            try (var image = value(runtime.resources().acquire(query,
                    new ReadImage(after.resourceId(), ReadUse.ORIGINAL, null, null, null)));
                 var stream = image.stream()) {
                assertArrayEquals(original, stream.readAllBytes());
            }
            if (expired) {
                var next = preview(local, session, shot, new TaskId(randomUUID()));
                var view = value(local.execute(session, b -> b.generate(next, id())));
                assertNotEquals(after.candidateId(), view.source().candidate());
                assertEquals(1, calls(local, session));
                assertEquals(after, SqliteProjectStorage.inspect(directory, () -> {
                    assertEquals(2, count("gen_call"));
                    assertEquals(1, count("resource_hold WHERE purpose='CANDIDATE'"));
                    assertFalse(repository.hasOpenAttempt(session));
                    return repository.findCandidate(session, task, 1, 1);
                }));
            }
            value(runtime.close(session));
        }
    }

    private static CandidateRecord recovered(Path directory, Session session, TaskId task, OperationId confirmation,
                                             List<Preparation> old, boolean expired) {
        return SqliteProjectStorage.inspect(directory, () -> {
            var repository = new GenerationRepository();
            var stored = repository.findTaskByOperation(session, confirmation);
            assertEquals(task, stored.taskId());
            assertEquals(expired ? TaskState.FAILED : TaskState.SUCCEEDED, stored.state());
            assertEquals(expired ? 0 : 1, stored.availableCount());
            var attempt = repository.findAttempt(session, task, 1);
            assertEquals(AttemptRecord.Phase.CLOSED, attempt.phase());
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, attempt.remoteOutcome());
            assertEquals(expired ? AttemptRecord.DeliveryState.UNRECOVERABLE : AttemptRecord.DeliveryState.READY,
                    attempt.deliveryState());
            assertFalse(repository.hasOpenAttempt(session));
            var row = repository.findCandidate(session, task, 1, 1);
            assertEquals(expired ? CandidateRecord.State.RETAIN_FAILED : CandidateRecord.State.AVAILABLE, row.state());
            assertNotNull(row.retainOperationId());
            for (var table : List.of("gen_task", "gen_attempt", "gen_call", "gen_send_intent", "gen_candidate",
                    "resource", "operation WHERE action='RETAIN'")) assertEquals(1, count(table), table);
            assertEquals(1, count("""
                    operation WHERE action='RETAIN' AND operation_id=? AND candidate_id=? AND subject_id=?
                        AND candidate_attempt=1 AND prep_id=? AND resource_id=? AND status=?""",
                    row.retainOperationId().value().toString(), row.candidateId().value().toString(),
                    task.value().toString(), row.preparationId().value().toString(), row.resourceId().value().toString(),
                    expired ? "FAILED" : "OK"));
            assertEquals(0, count("resource_hold WHERE purpose='PENDING'"));
            assertEquals(expired ? 0 : 1, count("resource_hold WHERE purpose='CANDIDATE'"));
            assertEquals(expired ? 0 : 1, count("receipt r JOIN operation o ON o.seq=r.op WHERE o.action='RETAIN'"));
            assertEquals(old.size() + (expired ? 0 : 1), count("preparation"));
            for (var previous : old) {
                assertNotEquals(session.id().value(), previous.session());
                assertEquals(previous.resource(), row.resourceId());
                assertEquals(1, count("""
                        preparation WHERE id=? AND session_id=? AND state='RELEASED' AND locked_op IS NULL""",
                        previous.id().value().toString(), previous.session().toString()));
            }
            if (expired) {
                assertEquals(old.getFirst().id(), row.preparationId());
            } else {
                assertEquals(1, count("preparation WHERE id=? AND session_id=? AND resource_id=? AND state='CONSUMED'",
                        row.preparationId().value().toString(), session.id().value().toString(),
                        row.resourceId().value().toString()));
                assertEquals(1, count("resource_hold WHERE purpose='CANDIDATE' AND holder=? AND resource_id=?",
                        row.candidateId().value().toString(), row.resourceId().value().toString()));
            }
            return row;
        });
    }

    /** Only used in the child. Stop at a service boundary without closing the project or detaching resources. */
    private record InterruptedModule(Exit exit, ProjectGeneration real) implements GenerationModule {
        @Override public List<Migration> migrations() { return real.migrations(); }
        @Override public CandidateParticipant participant() { return real.participant(); }

        @Override public GenerationPort connect(Services services) {
            var resources = new ResourceService() {
                @Override public CompletionStage<Result<PreparedImage>> prepare(Session session, Path file) {
                    if (exit == Exit.BEFORE_PREPARE) Runtime.getRuntime().halt(exit.code);
                    return services.resources().prepare(session, file).thenApply(result -> {
                        if (exit == Exit.PREPARED && result.status() == Status.OK) Runtime.getRuntime().halt(exit.code);
                        return result;
                    });
                }
                @Override public CompletionStage<Result<ImageInfo>> inspect(Query query, ResourceId id) {
                    return services.resources().inspect(query, id);
                }
                @Override public CompletionStage<Result<ImageHandle>> acquire(Query query, ReadImage image) {
                    return services.resources().acquire(query, image);
                }
                @Override public CompletionStage<Result<Unit>> release(Session session, PreparationId preparation) {
                    return services.resources().release(session, preparation);
                }
                @Override public CompletionStage<Result<Unit>> releaseExport(Session session, UUID lease) {
                    return services.resources().releaseExport(session, lease);
                }
            };
            var candidates = new CandidateService() {
                @Override public CompletionStage<Result<Receipt>> retain(Write write, Incoming image) {
                    if (exit == Exit.BEFORE_RETAIN) Runtime.getRuntime().halt(exit.code);
                    return services.candidates().retain(write, image);
                }
                @Override public CompletionStage<Result<Receipt>> adopt(Write write, Adoption adoption) {
                    return services.candidates().adopt(write, adoption);
                }
                @Override public CompletionStage<Result<Receipt>> clean(Write write, Cleanup item) {
                    return services.candidates().clean(write, item);
                }
            };
            return real.connect(new Services(services.transactions(), services.assets(), services.commands(),
                    resources, candidates, services.plans(), services.platform(), services.credentials(),
                    services.events(), services.context(), services.retainCheck()));
        }
    }

    private static GenerationPreview preview(ProjectGeneration local, Session session, Ref shot, TaskId task) {
        var location = new Location(View.GENERATE, session, shot.asset(), shot, null, null, null, null, null, null, null, null);
        var draft = new GenerationDraft(task, List.of(), null, "朝霞", new Parameters(1, null, null, null),
                LocalGeneration.MOCK.endpoint().id());
        return value(local.execute(session, b -> b.preview(location, draft)));
    }

    public static void main(String[] args) throws Exception {
        var directory = Path.of(URI.create(args[0]));
        var task = new TaskId(UUID.fromString(args[1]));
        var confirmation = new OperationId(UUID.fromString(args[2]));
        var exit = Exit.valueOf(args[3]);
        var home = directory.getParent().resolve("catalog");
        var runtime = exit == Exit.COMMITTED ? ProjectRuntime.production(home)
                : ProjectRuntime.assemble(home, new InterruptedModule(exit, new ProjectGeneration()));
        var session = value(runtime.open(null, null, directory)).session();
        var query = new Query(session, randomUUID());
        var asset = value(runtime.structures().order(query, OrderKind.SHOTS)).members().getFirst();
        var shot = value(runtime.queries().summary(query, asset)).current();
        var local = runtime.localGeneration().orElseThrow();
        var preview = preview(local, session, shot, task);
        if (exit != Exit.COMMITTED) {
            value(local.execute(session, b -> b.generate(preview, confirmation)));
            throw new AssertionError("missed interruption point " + exit);
        }
        // Discard the returned stage. Observe only the post-commit event and exit without acknowledging.
        var committed = new CompletableFuture<Event>();
        try (var subscription = runtime.events().subscribe(runtime.session(), Set.of(Topic.CANDIDATE_CHANGED),
                committed::complete)) {
            local.execute(session, b -> b.generate(preview, confirmation));
            var event = committed.get(20, TimeUnit.SECONDS);
            assertEquals(task, event.task());
            assertEquals(Action.RETAIN, event.cause().action());
            assertEquals(1, calls(local, session));
            Files.writeString(directory.getParent().resolve("committed.id"), event.cause().id().value().toString());
        }
    }

    private static CandidateRecord snapshot(Path directory, Session session, TaskId task, OperationId confirmation) {
        return SqliteProjectStorage.inspect(directory, () -> {
            var repository = new GenerationRepository();
            assertEquals(task, repository.findTaskByOperation(session, confirmation).taskId());
            var attempt = repository.findAttempt(session, task, 1);
            assertEquals(AttemptRecord.Phase.CLOSED, attempt.phase());
            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, attempt.remoteOutcome());
            assertEquals(AttemptRecord.DeliveryState.READY, attempt.deliveryState());
            assertFalse(repository.hasOpenAttempt(session));
            var row = repository.findCandidate(session, task, 1, 1);
            assertEquals(CandidateRecord.State.AVAILABLE, row.state());
            for (var table : List.of("gen_task", "gen_attempt", "gen_call", "gen_candidate", "resource", "preparation")) {
                assertEquals(1, sql().query("SELECT COUNT(*) FROM " + table, r -> r.getInt(1)).getFirst(), table);
            }
            assertEquals(List.of(row.candidateId().value() + "/" + row.resourceId().value()), sql().query(
                    "SELECT holder,resource_id FROM resource_hold WHERE purpose='CANDIDATE'",
                    r -> r.getString(1) + "/" + r.getString(2)));
            return row;
        });
    }

    private static int calls(ProjectGeneration local, Session session) {
        return value(local.execute(session, b ->
                CompletableFuture.completedFuture(org.panelweft.core.Results.ok(b.calls()))));
    }

    private static OperationId id() { return new OperationId(randomUUID()); }

    private static <T> T value(CompletionStage<Result<T>> stage) {
        var result = stage.toCompletableFuture().orTimeout(15, TimeUnit.SECONDS).join();
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }
}

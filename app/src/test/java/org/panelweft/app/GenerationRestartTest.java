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
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** INT-B20-06. No in-memory state, preview registry or provider survives the child JVM. */
class GenerationRestartTest {
    @Test void upgradedProjectRecoversUndeliveredRetainAcrossJvmAndProjectSwitch(@TempDir Path root)
            throws Exception {
        var directory = root.resolve("旧项目 #1");
        var home = root.resolve("catalog");
        var project = new ProjectId(randomUUID());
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

        var task = new TaskId(randomUUID());
        var confirmation = id();
        var java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
                "-Djava.awt.headless=true", "-cp", cp, GenerationRestartTest.class.getName(),
                directory.toUri().toASCIIString(), task.value().toString(), confirmation.value().toString())
                .inheritIO().start();
        try {
            assertTrue(child.waitFor(45, TimeUnit.SECONDS), "generation JVM timed out");
            assertEquals(0, child.exitValue());
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        }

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

    /** Discard the returned stage. Observe only the post-commit event, then exit without acknowledging. */
    public static void main(String[] args) throws Exception {
        var directory = Path.of(URI.create(args[0]));
        var task = new TaskId(UUID.fromString(args[1]));
        var confirmation = new OperationId(UUID.fromString(args[2]));
        var runtime = ProjectRuntime.production(directory.getParent().resolve("catalog"));
        var session = value(runtime.open(null, null, directory)).session();
        var query = new Query(session, randomUUID());
        var asset = value(runtime.structures().order(query, OrderKind.SHOTS)).members().getFirst();
        var shot = value(runtime.queries().summary(query, asset)).current();
        var location = new Location(View.GENERATE, session, asset, shot, null, null, null, null, null, null, null, null);
        var draft = new GenerationDraft(task, List.of(), null, "朝霞", new Parameters(1, null, null, null),
                LocalGeneration.MOCK.endpoint().id());
        var local = runtime.localGeneration().orElseThrow();
        var preview = value(local.execute(session, b -> b.preview(location, draft)));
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

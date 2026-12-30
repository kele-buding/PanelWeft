package org.panelweft.app;

import java.io.IOException;
import java.lang.ref.Reference;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

/** Real local catalog, project databases and OS locks. No JavaFX toolkit or shared user home. */
class DesktopStateTest {
    @TempDir Path root;

    private ProjectRuntime runtime() { return new ProjectRuntime(root.resolve("catalog"), List.of()); }

    private CreateProject request(String folder) {
        return new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()),
                root.resolve(folder), "同名项目", "简介 · " + folder);
    }

    private static OpKey key(CreateProject request) {
        return new OpKey(request.id(), Action.CREATE_PROJECT, request.operation());
    }

    private static <T> T await(CompletionStage<T> call) {
        return call.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
    }

    private static <T> T ok(CompletionStage<Result<T>> call) {
        var result = await(call);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private static ProjectRuntime.Recent recent(ProjectRuntime runtime, ProjectId id) {
        return ok(runtime.recentEntries()).stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
    }

    private static void create(ProjectRuntime runtime, CreateProject request) {
        ok(runtime.create(request));
        ok(runtime.acknowledge(Optional.empty(), key(request), Status.OK));
    }

    private static AssetEdit role(String text) {
        return new AssetEdit(Kind.CHARACTER, null, null, "小安", new TextContent(text, "", ""),
                List.of(), null, null, null);
    }

    @Test void onlySuccessfulOpenSuppliesDisplayTimeAndRelocationRejectsStaleRemoval() throws IOException {
        var first = request("同名 甲");
        var second = request("同名 乙");
        var moved = root.resolve("重定位 #1");
        try (var owner = runtime(); var welcome = runtime()) {
            create(owner, first);
            create(owner, second);
            assertEquals(2, ok(welcome.recentEntries()).size());
            assertNull(recent(welcome, first.id()).opened());
            assertNull(recent(welcome, second.id()).opened());
            assertEquals(Code.INVALID_ARGUMENT, await(owner.open(null, second.id(), first.directory())).problem().code());
            assertNull(recent(welcome, second.id()).opened());

            var opened = ok(owner.open(null, first.id(), first.directory().resolve("tmp/..")));
            assertEquals(first.directory(), opened.project().directory());
            ok(owner.close(opened.session()));
            var original = recent(welcome, first.id());
            assertNotNull(original.opened());
            assertEquals(first.name(), original.name());
            assertNull(original.problem());
            Files.move(first.directory(), moved);
            var missing = recent(welcome, first.id());
            assertEquals("未找到项目文件夹", missing.problem());
            assertTrue(missing.relocate());
            assertEquals(original.name(), missing.name());
            assertEquals(original.opened(), missing.opened());
            assertEquals(List.of(second.id()), ok(welcome.recent()).stream().map(ProjectInfo::id).toList());

            var reopened = ok(owner.open(null, first.id(), moved));
            assertNotEquals(opened.session(), reopened.session());
            assertEquals(first.description(), reopened.project().description());
            ok(owner.close(reopened.session()));
            assertEquals(moved, recent(welcome, first.id()).directory());
            assertEquals(Code.STALE_QUERY, await(welcome.forget(first.id(), first.directory())).problem().code());
            assertEquals(2, ok(welcome.recentEntries()).size());
            var marker = Files.writeString(moved.resolve("exports/用户文件.txt"), "保留");
            ok(welcome.forget(first.id(), moved));
            assertEquals("保留", Files.readString(marker));
            assertTrue(Files.isRegularFile(moved.resolve("panelweft.sqlite")));
            assertEquals(List.of(second.id()), ok(owner.recentEntries()).stream().map(ProjectRuntime.Recent::id).toList());
        }
        try (var again = runtime()) {
            assertEquals(1, ok(again.recentEntries()).size());
            assertEquals(first.description(), ok(again.open(null, first.id(), moved)).project().description());
        }
    }

    @Test void aMovedCreationRequiresItsOwnReceiptAndExplicitDelivery() throws IOException {
        var first = request("待确认项目");
        var moved = root.resolve("新目录");
        try (var owner = runtime(); var welcome = runtime()) {
            ok(owner.create(first));
            Files.move(first.directory(), moved);
            var other = new CreateProject(first.id(), new OperationId(randomUUID()), root.resolve("同名副本"),
                    first.name(), null);
            try (var separate = new ProjectRuntime(root.resolve("other-catalog"), List.of())) {
                create(separate, other);
            }
            ok(owner.close(ok(owner.open(null, first.id(), other.directory())).session()));
            assertEquals(first.directory(), ok(welcome.pending(Optional.empty())).getFirst().directory());
            assertNotEquals(Status.OK, await(welcome.acknowledge(Optional.empty(), key(first), Status.OK)).status());
            ok(owner.close(ok(owner.open(null, first.id(), moved)).session()));
            var pending = ok(welcome.pending(Optional.empty())).getFirst();
            assertEquals(moved, pending.directory());
            assertEquals(key(first), pending.key());
            assertEquals(key(first), ok(welcome.creation(pending.key())).outcome().value().key());
            assertEquals(1, ok(welcome.pending(Optional.empty())).size());
            ok(welcome.acknowledge(Optional.empty(), pending.key(), Status.OK));
            assertTrue(ok(welcome.pending(Optional.empty())).isEmpty());
            assertTrue(Files.notExists(first.directory()));
        }
    }

    @Test void replacementAtOldPathCannotSupplyADifferentProjectsCreationReceipt() throws IOException {
        var first = request("原路径");
        // Even reusing the operation number and display name must not alias two project identities.
        var second = new CreateProject(new ProjectId(randomUUID()), first.operation(), first.directory(),
                first.name(), "另一个项目");
        var original = root.resolve("原件");
        try (var runtime = runtime()) {
            ok(runtime.create(first));
            Files.move(first.directory(), original);
            ok(runtime.create(second));
            assertEquals("目录已指向其他项目", recent(runtime, first.id()).problem());
            assertNull(recent(runtime, second.id()).problem());
            assertEquals(Code.INVALID_ARGUMENT, await(runtime.open(null, first.id(), first.directory())).problem().code());
            assertTrue(runtime.session().isEmpty());
            assertEquals(Status.UNKNOWN, ok(runtime.creation(key(first))).outcome().status());
            assertEquals(Code.STATE_CONFLICT, await(runtime.acknowledge(Optional.empty(), key(first), Status.OK))
                    .problem().code());
            ok(runtime.forget(first.id(), first.directory()));
            assertEquals(2, ok(runtime.pending(Optional.empty())).size());
            assertEquals(key(second), ok(runtime.creation(key(second))).outcome().value().key());
            ok(runtime.acknowledge(Optional.empty(), key(second), Status.OK));
            assertEquals(List.of(key(first)), ok(runtime.pending(Optional.empty())).stream()
                    .map(PendingOperation::key).toList());
            Files.move(second.directory(), root.resolve("另一个项目"));
            Files.move(original, first.directory());
            assertEquals(key(first), ok(runtime.creation(key(first))).outcome().value().key());
            ok(runtime.acknowledge(Optional.empty(), key(first), Status.OK));
            assertTrue(ok(runtime.pending(Optional.empty())).isEmpty());
        }
    }

    @Test void unreadableEntryCanBeForgottenWithoutTouchingUnknownFiles() throws IOException {
        var request = request("不可用");
        try (var runtime = runtime()) {
            create(runtime, request);
            var session = ok(runtime.open(null, request.id(), request.directory())).session();
            ok(runtime.close(session));
            Files.move(request.directory(), root.resolve("实际项目"));
            var path = Files.createDirectory(request.directory());
            var file = Files.writeString(path.resolve("panelweft.sqlite"), "这不是项目数据库");
            var entry = recent(runtime, request.id());
            assertNotNull(entry.problem());
            assertNotNull(entry.opened());
            assertEquals(request.name(), entry.name());
            assertTrue(ok(runtime.recent()).isEmpty());
            assertEquals(Status.FAILED, await(runtime.open(null, entry.id(), entry.directory())).status());
            ok(runtime.forget(entry.id(), path));
            assertEquals("这不是项目数据库", Files.readString(file));
            assertTrue(ok(runtime.recentEntries()).isEmpty());
        }
    }

    @Test void separateRuntimesShareRecentsButNeverSessionsOrDrafts() {
        var one = request("甲");
        var two = request("乙");
        try (var a = runtime(); var b = runtime()) {
            create(a, one);
            create(b, two);
            var openingA = a.open(null, one.id(), one.directory());
            var openingB = b.open(null, two.id(), two.directory());
            var left = ok(openingA).session();
            var right = ok(openingB).session();
            var entries = ok(a.recentEntries());
            assertEquals(2, entries.size());
            assertTrue(entries.stream().allMatch(row -> row.problem() == null && row.opened() != null));
            assertEquals(entries, ok(b.recentEntries()));

            var mark = new DraftMark(new DraftId(randomUUID()), 1);
            ok(a.drafts().put(left, mark, role("甲的内容")));
            ok(b.drafts().put(right, mark, role("乙的内容")));
            assertEquals(Code.SESSION_INVALID, await(b.drafts().read(new Query(left, randomUUID()), mark.draft()))
                    .problem().code());
            assertEquals(Code.RESOURCE_BUSY, await(a.open(left, two.id(), two.directory())).problem().code());
            assertEquals(left, a.session().orElseThrow());
            assertEquals(role("甲的内容"), ok(a.drafts().read(new Query(left, randomUUID()), mark.draft()))
                    .orElseThrow().edit());
            ok(a.close(left));
            assertEquals(right, b.session().orElseThrow());
            assertEquals(role("乙的内容"), ok(b.drafts().read(new Query(right, randomUUID()), mark.draft()))
                    .orElseThrow().edit());
            ok(b.close(right));
            var newSession = ok(a.open(null, two.id(), two.directory())).session();
            assertNotEquals(right, newSession);
            assertEquals(role("乙的内容"), ok(a.drafts().read(new Query(newSession, randomUUID()), mark.draft()))
                    .orElseThrow().edit());
        }
    }

    @Test void anotherJvmOwnsTheLockUntilProcessExitThenDraftAndUndeliveredSaveRecover() throws Exception {
        var project = request("跨进程 #1");
        var operation = new OperationId(randomUUID());
        var draft = new DraftId(randomUUID());
        try (var runtime = runtime()) {
            create(runtime, project);
            String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            String java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
                    "-cp", cp, DesktopStateTest.class.getName(), root.toUri().toASCIIString(),
                    project.directory().toUri().toASCIIString(), project.id().value().toString(),
                    operation.value().toString(), draft.value().toString())
                    .redirectError(ProcessBuilder.Redirect.INHERIT).redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
            // Closing this pipe releases the child even if an assertion fails. No termination signal.
            try (var release = child.getOutputStream()) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
                while (child.isAlive() && Files.notExists(root.resolve("ready")) && System.nanoTime() < deadline) {
                    Thread.sleep(25);
                }
                assertTrue(child.isAlive() && Files.exists(root.resolve("ready")), "child did not open the project");
                assertNotNull(recent(runtime, project.id()).opened());
                assertEquals(Code.RESOURCE_BUSY, await(runtime.open(null, project.id(), project.directory())).problem().code());
                assertTrue(runtime.session().isEmpty());
            } finally {
                assertTrue(child.waitFor(20, TimeUnit.SECONDS), "child did not exit on EOF");
            }
            assertEquals(0, child.exitValue());
            var session = ok(runtime.open(null, project.id(), project.directory())).session();
            var query = new Query(session, randomUUID());
            assertEquals(role("未提交的草稿"), ok(runtime.drafts().read(query, draft)).orElseThrow().edit());
            var key = new OpKey(project.id(), Action.SAVE_ASSET, operation);
            var pending = ok(runtime.pending(runtime.session()));
            assertEquals(List.of(key), pending.stream().map(PendingOperation::key).toList());
            var receipt = ok(runtime.commands().receipt(query, key)).outcome().value();
            assertEquals(key, receipt.key());
            var asset = receipt.versions().getFirst().saved();
            assertEquals(1, ok(runtime.queries().summary(query, asset.asset())).versionCount());
            ok(runtime.acknowledge(runtime.session(), key, Status.OK));
            assertTrue(ok(runtime.pending(runtime.session())).isEmpty());
        }
    }

    /** Child JVM deliberately returns from main without running the application's close path. */
    public static void main(String[] args) throws IOException {
        var root = Path.of(URI.create(args[0]));
        var runtime = new ProjectRuntime(root.resolve("catalog"), List.of());
        var session = ok(runtime.open(null, new ProjectId(UUID.fromString(args[2])), Path.of(URI.create(args[1])))).session();
        var write = new Write(session, new OperationId(UUID.fromString(args[3])), null,
                new DraftMark(new DraftId(randomUUID()), 0), null);
        ok(runtime.commands().save(write, role("正式保存")));
        ok(runtime.drafts().put(session, new DraftMark(new DraftId(UUID.fromString(args[4])), 1), role("未提交的草稿")));
        Files.createFile(root.resolve("ready"));
        System.in.read();
        Reference.reachabilityFence(runtime);
    }
}

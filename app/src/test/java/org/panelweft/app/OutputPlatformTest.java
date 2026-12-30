package org.panelweft.app;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class OutputPlatformTest {
    @TempDir Path root;
    private final Session session = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
    private Path project, home, external;
    private OutputPlatform output;

    @BeforeEach void setup() throws IOException {
        project = Files.createDirectory(root.resolve("项目 #1")).toRealPath();
        home = Files.createDirectory(root.resolve("索引")).toRealPath();
        external = Files.createDirectory(root.resolve("出图 Café")).toRealPath();
        output = platform(session, project);
    }

    private OutputPlatform platform(Session active, Path location) {
        var info = new ProjectInfo(active.project(), "画格", null, location, true, true);
        return new OutputPlatform(home, () -> Optional.of(new Context(active, info)));
    }

    @AfterEach void close() { output.close(); }

    private static <T> T await(CompletionStage<T> task) {
        return task.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
    }

    private static <T> T value(CompletionStage<Result<T>> task) {
        var result = await(task);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private static void fails(Code code, CompletionStage<? extends Result<?>> task) {
        var result = await(task);
        assertNotNull(result.problem());
        assertEquals(code, result.problem().code());
    }

    private Path journal(OutputTarget target) {
        return home.resolve("output-recovery").resolve(target.stamp() + ".grant");
    }

    @Test void cancellingRunningInspectionAndQueuedReplyLeavesNoGrantOrBusyProject() throws Exception {
        var context = new Context(session, new ProjectInfo(session.project(), "画格", null, project, true, true));
        var block = new AtomicBoolean();
        var entered = new CompletableFuture<Void>();
        var proceed = new CompletableFuture<Void>();
        try (var port = new OutputPlatform(home, () -> {
            if (block.compareAndSet(true, false)) {
                entered.complete(null);
                await(proceed);
            }
            return Optional.of(context);
        })) {
            var directory = value(port.authorizeDirectory(session, external));
            var target = directory.resolve("不应发布.png");
            var previous = value(port.inspectOutput(session, directory.resolve("已放弃.png")));
            block.set(true);
            var running = port.inspectOutput(session, target).toCompletableFuture();
            try {
                await(entered);
                var queued = port.exportDirectory(session).toCompletableFuture();
                assertTrue(queued.cancel(false));
                assertTrue(port.abandon(session, previous).toCompletableFuture().cancel(false));
                assertTrue(running.cancel(false));
                assertFalse(port.pauseIfIdle());
            } finally {
                proceed.complete(null);
            }
            value(port.authorizeDirectory(session, directory)); // Drain both tasks on the serial worker.
            assertTrue(port.pauseIfIdle());
            port.resume();
            try (var entries = Files.list(directory)) { assertEquals(0, entries.count()); }
            try (var entries = Files.list(home.resolve("output-recovery"))) { assertEquals(0, entries.count()); }
            var next = value(port.inspectOutput(session, target));
            value(port.abandon(session, next));
        }
    }

    @Test void aliasesOtherProjectsAndUnauthorisedLocationsAreExcluded() throws Exception {
        var target = external.resolve("图.png");
        fails(Code.FORBIDDEN, output.inspectOutput(session, target));
        var protectedDir = Files.createDirectory(project.resolve("resources"));
        var original = Files.writeString(protectedDir.resolve("original"), "private");
        fails(Code.FORBIDDEN, output.authorizeDirectory(session, protectedDir));
        fails(Code.FORBIDDEN, output.authorizeDirectory(session, home));
        var other = Files.createDirectory(root.resolve("另一漫画"));
        Files.createFile(other.resolve("panelweft.sqlite"));
        fails(Code.FORBIDDEN, output.authorizeDirectory(session, Files.createDirectory(other.resolve("nested"))));
        value(output.authorizeDirectory(session, external));
        Files.createLink(target, original);
        fails(Code.FORBIDDEN, output.inspectOutput(session, target));
        Files.delete(target);
        if (Files.getFileStore(root).supportsFileAttributeView("posix")) {
            Files.createSymbolicLink(target, original);
            fails(Code.FORBIDDEN, output.inspectOutput(session, target));
            Files.delete(target);
        }
        fails(Code.FORBIDDEN, output.inspectOutput(session, external.resolve("secret.txt")));
        assertEquals("private", Files.readString(original));
        assertEquals(52, new OutputFiles.FileInfo().size());
    }

    @Test void identityAndBytesBothMatterAndAnAbandonedStampCannotPublish() throws Exception {
        value(output.authorizeDirectory(session, external));
        var target = Files.writeString(external.resolve("图.png"), "previous");
        var seen = value(output.inspectOutput(session, target));
        fails(Code.RESOURCE_BUSY, output.inspectOutput(session, target));
        Files.writeString(seen.temporary(), "prepared");
        Files.writeString(target, "tampered");
        fails(Code.STATE_CONFLICT, output.publish(session, seen.temporary(), seen, true));
        Files.move(target, external.resolve("old"));
        Files.writeString(target, "previous");
        fails(Code.STATE_CONFLICT, output.publish(session, seen.temporary(), seen, true));
        value(output.abandon(session, seen));
        fails(Code.STATE_CONFLICT, output.publish(session, seen.temporary(), seen, true));
        assertEquals("previous", Files.readString(target));
        assertFalse(Files.exists(journal(seen)));
    }

    @Test void separateRuntimesCannotBothReplaceTheSameObservedFile() throws Exception {
        var other = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
        var destination = Files.writeString(external.resolve("末页.png"), "original");
        try (var second = platform(other, Files.createDirectory(root.resolve("另一项目")))) {
            value(output.authorizeDirectory(session, external));
            value(second.authorizeDirectory(other, external));
            var a = value(output.inspectOutput(session, destination));
            var b = value(second.inspectOutput(other, destination));
            Files.writeString(a.temporary(), "first");
            Files.writeString(b.temporary(), "second");
            var first = output.publish(session, a.temporary(), a, true);
            var next = second.publish(other, b.temporary(), b, true);
            var left = await(first);
            var right = await(next);
            boolean won = left.status() == Status.OK;
            assertNotEquals(won, right.status() == Status.OK);
            var loser = won ? right : left;
            assertTrue(loser.problem().code() == Code.RESOURCE_BUSY || loser.problem().code() == Code.STATE_CONFLICT);
            var port = won ? second : output;
            var grant = won ? b : a;
            var owner = won ? other : session;
            fails(Code.STATE_CONFLICT, port.publish(owner, grant.temporary(), grant, true));
            value(port.abandon(owner, grant));
            assertEquals(won ? "first" : "second", Files.readString(destination));
            try (var contents = Files.list(external)) { assertEquals(1, contents.count()); }
        }
    }

    @Test void secondJvmHonorsThePublisherEvenWithASeparateLocalIndex() throws Exception {
        var destination = Files.writeString(external.resolve("Résumé.png"), "original");
        var directory = OutputFiles.identity(external, true);
        var marker = OutputFiles.publicationMarker(destination, directory);
        try (var lock = OutputLock.Publication.acquire(destination, directory, randomUUID())) {
            assertEquals(marker, lock.marker());
            var java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            var classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
                    "-cp", classpath, OutputPlatformTest.class.getName(), destination.toUri().toASCIIString())
                    .inheritIO().start();
            try {
                assertTrue(child.waitFor(15, TimeUnit.SECONDS));
                assertEquals(0, child.exitValue());
            } finally {
                if (child.isAlive()) child.destroyForcibly();
            }
            assertTrue(Files.exists(marker));
            assertEquals("original", Files.readString(destination));
        }
        assertFalse(Files.exists(marker));
    }

    public static void main(String[] args) throws IOException {
        var target = Path.of(URI.create(args[0]));
        var root = target.getParent().getParent();
        var current = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
        var project = Files.createDirectory(root.resolve("child-project"));
        var context = new Context(current, new ProjectInfo(current.project(), "漫画", null, project, true, true));
        try (var platform = new OutputPlatform(Files.createDirectory(root.resolve("child-index")),
                () -> Optional.of(context))) {
            value(platform.authorizeDirectory(current, target.getParent()));
            var seen = value(platform.inspectOutput(current, target));
            Files.writeString(seen.temporary(), "second JVM");
            fails(Code.RESOURCE_BUSY, platform.publish(current, seen.temporary(), seen, true));
            value(platform.abandon(current, seen));
        }
    }

    @Test void markerCollisionsAreNeverAdoptedAndLostMarkersNeverDeleteSuccessors() throws Exception {
        var target = Files.writeString(external.resolve("图.png"), "before");
        value(output.authorizeDirectory(session, external));
        var seen = value(output.inspectOutput(session, target));
        Files.writeString(seen.temporary(), "after");
        var directory = OutputFiles.identity(external, true);
        var marker = OutputFiles.publicationMarker(target, directory);
        Files.writeString(marker, "foreign");
        fails(Code.RESOURCE_BUSY, output.publish(session, seen.temporary(), seen, true));
        assertEquals("foreign", Files.readString(marker));
        Files.move(marker, external.resolve("foreign"));
        try (var lock = OutputLock.Publication.acquire(target, directory, seen.stamp())) {
            Files.move(lock.marker(), external.resolve("moved"));
            Files.writeString(marker, "successor");
        }
        assertEquals("successor", Files.readString(marker));
        assertEquals("before", Files.readString(target));
        value(output.abandon(session, seen));
    }

    @Test void modifiedTimesCanChangeButRecreatedFilesAreNotTheOnesInspected() throws Exception {
        var target = Files.writeString(external.resolve("新图.png"), "initial");
        value(output.authorizeDirectory(session, external));
        var seen = value(output.inspectOutput(session, target));
        var before = OutputFiles.identity(seen.temporary(), false);
        Files.writeString(seen.temporary(), "new content");
        Files.setLastModifiedTime(seen.temporary(), FileTime.fromMillis(1_700_000_000_000L));
        assertEquals(before, OutputFiles.identity(seen.temporary(), false));
        Files.delete(target);
        Files.writeString(target, "initial");
        fails(Code.STATE_CONFLICT, output.publish(session, seen.temporary(), seen, true));
        Files.delete(seen.temporary());
        Files.writeString(seen.temporary(), "new content");
        fails(Code.STATE_CONFLICT, output.abandon(session, seen));
        assertEquals("new content", Files.readString(seen.temporary()));
    }

    @Test void secondProjectCannotRecoverAnActiveGrantInSharedDirectory() throws Exception {
        var otherProject = Files.createDirectory(root.resolve("新项目"));
        var other = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
        var directory = value(output.authorizeDirectory(session, external));
        var target = directory.resolve("Résumé.png");
        var active = value(output.inspectOutput(session, target));
        Files.writeString(active.temporary(), "rendering");
        try (var second = platform(other, otherProject)) {
            value(second.authorizeDirectory(other, external));
            assertEquals("rendering", Files.readString(active.temporary()));
            assertTrue(Files.exists(journal(active)));
            fails(Code.SESSION_INVALID, second.publish(session, active.temporary(), active, false));
            fails(Code.STATE_CONFLICT, second.publish(other, active.temporary(), active, false));
        }
        output.close();
        try (var reopened = platform(other, otherProject)) {
            value(reopened.authorizeDirectory(other, external));
            assertFalse(Files.exists(active.temporary()));
            assertFalse(Files.exists(journal(active)));
            assertFalse(Files.exists(target));
        }
    }

    @Test void recoveryLeavesReplacedTemporaryAndMalformedJournalUntouched() throws Exception {
        value(output.authorizeDirectory(session, external));
        var replaced = value(output.inspectOutput(session, external.resolve("页.png")));
        var corrupt = value(output.inspectOutput(session, external.resolve("另页.png")));
        Files.move(replaced.temporary(), external.resolve("prior"));
        Files.writeString(replaced.temporary(), "unrelated");
        fails(Code.STATE_CONFLICT, output.publish(session, replaced.temporary(), replaced, false));
        output.close();
        Files.writeString(journal(corrupt), "name=\\uXXXX");
        try (var reopened = platform(session, project)) {
            value(reopened.authorizeDirectory(session, external));
            assertTrue(Files.exists(corrupt.temporary()));
            assertEquals("unrelated", Files.readString(replaced.temporary()));
            assertTrue(Files.exists(journal(replaced)));
            assertTrue(Files.exists(journal(corrupt)));
        }
    }

    @Test void interruptedCreateChecksBothLinksAndNeverPublishesAnUnverifiedTarget() throws Exception {
        var directory = value(output.authorizeDirectory(session, external));
        var ready = value(output.inspectOutput(session, directory.resolve("已发布.png")));
        var unknown = value(output.inspectOutput(session, directory.resolve("未核实.png")));
        makeReady(ready);
        makeReady(unknown);
        Files.createLink(ready.path(), ready.temporary());
        Files.writeString(unknown.path(), "concurrent");
        output.close();
        try (var reopened = platform(session, project)) {
            value(reopened.authorizeDirectory(session, directory));
            assertEquals("submitted", Files.readString(ready.path()));
            assertFalse(Files.exists(ready.temporary()));
            assertFalse(Files.exists(journal(ready)));
            assertEquals("concurrent", Files.readString(unknown.path()));
            assertTrue(Files.exists(unknown.temporary()));
            assertTrue(Files.exists(journal(unknown)));
        }
    }

    @Test void interruptedPublisherReleasesOnlyTheLockAttestedInItsJournal() throws Exception {
        value(output.authorizeDirectory(session, external));
        var target = external.resolve("恢复.png");
        var grant = value(output.inspectOutput(session, target));
        makeReady(grant);
        var lock = OutputLock.Publication.acquire(target, OutputFiles.identity(external, true), grant.stamp());
        try (var channel = lock.channel()) {
            var facts = new Properties();
            try (var in = Files.newInputStream(journal(grant))) { facts.load(in); }
            facts.setProperty("publication", lock.identity());
            try (var out = Files.newOutputStream(journal(grant))) { facts.store(out, null); }
        }
        output.close();
        assertTrue(Files.exists(lock.marker()));
        try (var reopened = platform(session, project)) {
            value(reopened.authorizeDirectory(session, external));
            assertFalse(Files.exists(lock.marker()));
            assertFalse(Files.exists(grant.temporary()));
            assertFalse(Files.exists(target));
            var next = value(reopened.inspectOutput(session, target));
            Files.writeString(next.temporary(), "complete");
            value(reopened.publish(session, next.temporary(), next, false));
            assertEquals("complete", Files.readString(target));
            assertFalse(Files.exists(lock.marker()));
        }
    }

    @Test void afterAnInterruptionInodeReuseAloneNeverAuthorizesDeletingAnUnrelatedFile() throws Exception {
        value(output.authorizeDirectory(session, external));
        var seen = value(output.inspectOutput(session, external.resolve("待核对.png")));
        output.close();
        Files.delete(seen.temporary());
        Files.writeString(seen.temporary(), "unrelated");
        try (var reopened = platform(session, project)) {
            value(reopened.authorizeDirectory(session, external));
            assertEquals("unrelated", Files.readString(seen.temporary()));
            assertTrue(Files.exists(journal(seen)));
        }
    }

    private void makeReady(OutputTarget grant) throws IOException {
        Files.writeString(grant.temporary(), "submitted");
        var facts = new Properties();
        try (var in = Files.newInputStream(journal(grant))) { facts.load(in); }
        facts.setProperty("ready", OutputFiles.evidence(grant.temporary()).toString());
        try (var out = Files.newOutputStream(journal(grant))) { facts.store(out, null); }
    }
}

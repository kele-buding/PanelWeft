package org.panelweft.app;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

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

    private void makeReady(OutputTarget grant) throws IOException {
        Files.writeString(grant.temporary(), "submitted");
        var facts = new Properties();
        try (var in = Files.newInputStream(journal(grant))) { facts.load(in); }
        facts.setProperty("ready", OutputFiles.evidence(grant.temporary()).toString());
        try (var out = Files.newOutputStream(journal(grant))) { facts.store(out, null); }
    }
}

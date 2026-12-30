package org.panelweft.app;

import java.nio.file.*;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.core.AssetOperations;
import org.panelweft.core.CoreSchema;
import org.panelweft.core.ResourceOperations;
import org.panelweft.core.WriteCoordinator;
import org.panelweft.persistence.SqliteProjectStorage;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class VerificationRoundTest {
    @TempDir Path home;
    private ProjectRuntime runtime;
    private Path project;
    private DemoProject demo;
    private Session session;
    private ResourceId image;
    private Path original;

    @BeforeEach void start() {
        project = home.resolve("潮汐邮局");
        runtime = new ProjectRuntime(home.resolve("index"), List.of());
        demo = DemoProject.seed(runtime, project);
        session = demo.session();
        image = ((ImageContent) ok(runtime.queries().detail(query(), demo.frame())).content()).resource();
        original = project.resolve("resources").resolve(image.value().toString());
    }

    @AfterEach void stop() { runtime.close(); }
    private Query query() { return new Query(session, randomUUID()); }
    private Write write() { return new Write(session, new OperationId(randomUUID()), null, null, null); }
    private static <T> T ok(CompletionStage<Result<T>> task) {
        var result = task.toCompletableFuture().orTimeout(15, TimeUnit.SECONDS).join();
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }
    private List<Issue> live() {
        return ok(runtime.dependencies().impacts(new Window(query(), 0, 100, null), null)).items().stream()
                .filter(row -> row.output().equals(demo.page())).flatMap(i -> i.causes().stream()).toList();
    }
    private List<Issue> broken() { return live().stream().filter(i -> i.kind() == IssueKind.BROKEN).toList(); }
    private void reopen() {
        session = ok(runtime.open(null, null, project)).session();
        runtime.scan().toCompletableFuture().orTimeout(15, TimeUnit.SECONDS).join();
    }
    private String change(Ref ref, String body) throws Exception {
        // Deliberate fault in an exclusively closed temporary fixture. Never open a user's project.
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + project.resolve("panelweft.sqlite").toUri());
             var read = connection.prepareStatement("SELECT content FROM asset_version WHERE id=?");
             var update = connection.prepareStatement("UPDATE asset_version SET content=? WHERE id=?")) {
            read.setString(1, ref.version().value().toString());
            String previous;
            try (var row = read.executeQuery()) { assertTrue(row.next()); previous = row.getString(1); }
            update.setString(1, body);
            update.setString(2, ref.version().value().toString());
            assertEquals(1, update.executeUpdate());
            return previous;
        }
    }

    @Test void historicalContentBreakOnRestartRetainsPositionsAndRecoversOnlyThatRound() throws Exception {
        ok(runtime.close(session));
        var previous = change(demo.role(), "{\"format\":1,\"content\":{}}");
        reopen();
        var failure = runtime.queries().detail(query(), demo.role()).toCompletableFuture().join().problem();
        assertEquals(Code.PERSISTENCE_ERROR, failure.code());
        assertEquals(demo.role().version().value().toString(), failure.location());
        var reason = broken().getFirst();
        assertEquals(demo.role(), reason.actual());
        assertNull(reason.resource());
        assertEquals(Set.of("TOP", "BOTTOM"), Set.copyOf(reason.positions()));
        assertFalse(ok(runtime.dependencies().recheck(write(), reason.id(), reason.revision())).changed());
        ok(runtime.close(session));
        change(demo.role(), previous);
        reopen();
        assertTrue(broken().isEmpty());
        assertTrue(live().stream().anyMatch(i -> i.id().equals(demo.issue())));
        assertEquals(1, ok(runtime.queries().detail(query(), demo.role())).info().versionNumber());
    }

    @Test void exportChecksExactSnapshotsBeforeTheBackgroundScanUpdatesAccess() throws Exception {
        var info = ok(runtime.current()).orElseThrow().project();
        ok(runtime.close(session));
        change(demo.frame(), "{\"format\":1}");
        assertUnreadableBeforeScan(info, demo.frame(), "page[1].TOP");
        change(demo.page(), "{\"format\":1}");
        assertUnreadableBeforeScan(info, demo.page(), "page[1]");
    }

    private void assertUnreadableBeforeScan(ProjectInfo info, Ref damaged, String location) {
        // Admit the closed fixture with the real coordinator but deliberately withhold resources.scan().
        session = new Session(info.id(), new SessionId(randomUUID()));
        var context = new Context(session, info);
        var id = session.project().value();
        var sid = session.id().value();
        try (var storage = new SqliteProjectStorage(CoreSchema.migrations(), CoreSchema::verifyExisting);
             var events = new SessionEventBus();
             var resources = new ResourceOperations(storage, () -> Optional.of(context), events, OutputFiles::identity)) {
            storage.openExclusive(id, project).toCompletableFuture().join();
            storage.migrate(id).toCompletableFuture().join();
            storage.bind(id, sid);
            assertTrue(storage.read(id, sid, CoreSchema::verify).toCompletableFuture().join().contains(damaged));
            var writes = new WriteCoordinator(storage, () -> Optional.of(session), events, resources);
            var assets = new AssetOperations(writes, resources);
            assertEquals(Access.AVAILABLE, ok(assets.summary(query(), damaged.asset())).content());
            var denied = assets.freezeExport(query(), new PageRange(null, null)).toCompletableFuture()
                    .orTimeout(15, TimeUnit.SECONDS).join();
            assertEquals(Status.FAILED, denied.status());
            assertEquals(Code.RESOURCE_UNREADABLE, denied.problem().code());
            assertEquals(location, denied.problem().location());
            assertEquals(0, storage.read(id, sid, () -> SqliteProjectStorage.sql()
                    .query("SELECT count(*) FROM resource_hold WHERE purpose='EXPORT'", row -> row.getInt(1))
                    .getFirst()).toCompletableFuture().join().intValue());
        }
    }

    @Test void imageAndVersionContentRecoverSeparatelyEvenWhenImageIsMissingOnOpen() throws Exception {
        ok(runtime.close(session));
        var previous = change(demo.frame(), "{\"format\":1}");
        var backup = Files.move(original, home.resolve("backup"));
        reopen();
        assertEquals(2, broken().size());
        assertTrue(broken().stream().anyMatch(i -> i.resource() == null));
        ok(runtime.close(session));
        change(demo.frame(), previous);
        reopen();
        assertEquals(1, broken().size());
        var fault = broken().getFirst();
        assertEquals(image, fault.resource());
        assertEquals(Access.MISSING, ok(runtime.queries().detail(query(), demo.frame())).info().content());
        Files.move(backup, original);
        var command = write();
        var checked = ok(runtime.dependencies().recheck(command, fault.id(), fault.revision()));
        assertTrue(checked.changed());
        assertEquals(checked, ok(runtime.dependencies().recheck(command, fault.id(), fault.revision())));
        assertTrue(broken().isEmpty());
        assertTrue(live().stream().anyMatch(i -> i.id().equals(demo.issue())));
    }

    @Test void replacedImageBlocksWholeExportAndRecheckPreservesTwoOtherReasons() throws Exception {
        var used = ok(runtime.dependencies().usage(query(), demo.role().asset()));
        var current = ok(runtime.queries().summary(query(), demo.role().asset())).current();
        ok(runtime.versions().setActive(write(), current, true, false, used.revision()));
        var originalBytes = Files.readAllBytes(original);
        Files.writeString(original, "bad png");
        var failed = runtime.queries().freezeExport(query(), new PageRange(null, null)).toCompletableFuture().join();
        assertEquals(Code.RESOURCE_UNREADABLE, failed.problem().code());
        assertEquals("page[1].TOP", failed.problem().location());
        var open = live();
        assertEquals(Set.of(IssueKind.BROKEN, IssueKind.DISABLED, IssueKind.CHANGED),
                open.stream().map(Issue::kind).collect(java.util.stream.Collectors.toSet()));
        var item = broken().getFirst();
        assertEquals(List.of("TOP"), item.positions());
        for (int i = 0; i < 3; i++) assertEquals(Access.CORRUPT, ok(runtime.resources().inspect(query(), image)).access());
        assertEquals(open, live());
        Files.write(original, originalBytes);
        ok(runtime.dependencies().recheck(write(), item.id(), item.revision()));
        assertEquals(open.stream().filter(i -> i.kind() != IssueKind.BROKEN).toList(), live());
        var frozen = ok(runtime.queries().freezeExport(query(), new PageRange(null, null)));
        assertTrue(frozen.sampleRequired());
        ok(runtime.resources().releaseExport(session, frozen.lease()));
        var other = ((PageLayout) ok(runtime.queries().detail(query(), demo.page())).content()).slots().getLast().frame();
        var id = ((ImageContent) ok(runtime.queries().detail(query(), other)).content()).resource();
        Files.copy(original.resolveSibling(id.value().toString()), original, StandardCopyOption.REPLACE_EXISTING);
        assertEquals(Access.CORRUPT, ok(runtime.resources().inspect(query(), image)).access());
        assertNotEquals(item.id(), broken().getFirst().id());
    }

    @Test void staleSessionDoesNotAffectNextProjectOrReuseOldReads() throws Exception {
        var old = query();
        ok(runtime.close(session));
        Files.move(original, home.resolve("missing"));
        var next = DemoProject.seed(runtime, home.resolve("另一个项目"));
        session = next.session();
        assertEquals(Code.SESSION_INVALID, runtime.resources().inspect(old, image).toCompletableFuture().join().problem().code());
        assertEquals(Code.SESSION_INVALID, runtime.plans().list(new Window(old, 0, 40, null))
                .toCompletableFuture().join().problem().code());
        assertEquals(Code.VERSION_MISSING, runtime.queries().detail(query(),
                new Ref(next.frame().asset(), demo.frame().version())).toCompletableFuture().join().problem().code());
        assertEquals(Access.AVAILABLE, ok(runtime.queries().detail(query(), next.frame())).info().content());
    }
}

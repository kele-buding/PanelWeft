package org.panelweft.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.core.CoreSchema;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.SqliteProjectStorage;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

class ProjectRuntimeTest {
    @TempDir Path root;

    private ProjectRuntime start() {
        return new ProjectRuntime(root.resolve("本地 索引"), List.of());
    }

    private CreateProject project(String directory) {
        return new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()),
                root.resolve(directory), "  同名  ", "独立项目");
    }

    private static OpKey key(CreateProject request) {
        return new OpKey(request.id(), Action.CREATE_PROJECT, request.operation());
    }

    private static <T> T await(CompletionStage<T> operation) {
        return operation.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
    }

    private static <T> T value(CompletionStage<Result<T>> operation) {
        var result = await(operation);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private static Write first(Session session) {
        return new Write(session, new OperationId(randomUUID()), null, new DraftMark(new DraftId(randomUUID()), 8), null);
    }

    private static AssetEdit hero() {
        return new AssetEdit(Kind.CHARACTER, null, null, "小安", new TextContent("圆形袖章", "", ""),
                List.of(), null, null, null);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void mismatchedRequestNeverDeliversOriginalEvenForTwoFailures(boolean success) {
        var p = project("交付 异内容");
        try (var runtime = start()) {
            value(runtime.create(p));
            var session = value(runtime.open(null, p.id(), p.directory())).session();
            var w = first(session);
            var key = new OpKey(p.id(), Action.SAVE_ASSET, w.id());
            var invalid = new AssetEdit(Kind.CHARACTER, null, null, " ", hero().content(),
                    List.of(), null, null, null);
            var original = await(runtime.commands().save(w, success ? hero() : invalid));
            assertEquals(success ? Status.OK : Status.FAILED, original.status());
            var wrong = new org.panelweft.ui.ReceiptDelivery(runtime.session(), key, runtime,
                    runtime.commands(), Runnable::run, () -> true);
            assertEquals(Code.OPERATION_MISMATCH, await(wrong.submit(() ->
                    runtime.commands().save(w, success ? invalid : hero()))).orElseThrow().problem().code());
            assertTrue(await(wrong.deliver(result -> assertEquals(Status.FAILED, result.status()))));
            assertFalse(wrong.unresolved());
            assertEquals(key, value(runtime.pending(runtime.session())).getFirst().key());
        }
        try (var again = start()) {
            value(again.open(null, p.id(), p.directory()));
            var item = value(again.pending(again.session())).getFirst();
            var delivery = new org.panelweft.ui.ReceiptDelivery(again.session(), item.key(), again,
                    again.commands(), Runnable::run, () -> true);
            assertEquals(success ? Status.OK : Status.FAILED, await(delivery.lookup()).orElseThrow().status());
            assertTrue(await(delivery.deliver(outcome -> assertEquals(item.status(), outcome.status()))));
            assertTrue(value(again.pending(again.session())).isEmpty());
        }
    }

    @Test void registeredFailureIsAppliedAndAcknowledgedOnFirstDelivery() {
        var p = project("正式失败");
        try (var runtime = start()) {
            value(runtime.create(p));
            var w = first(value(runtime.open(null, p.id(), p.directory())).session());
            var delivery = new org.panelweft.ui.ReceiptDelivery(runtime.session(),
                    new OpKey(p.id(), Action.SAVE_ASSET, w.id()), runtime, runtime.commands(), Runnable::run, () -> true);
            var edit = new AssetEdit(Kind.CHARACTER, null, null, "", hero().content(), List.of(), null, null, null);
            var failed = await(delivery.submit(() -> runtime.commands().save(w, edit))).orElseThrow();
            assertEquals(Status.FAILED, failed.status());
            assertEquals(1, value(runtime.pending(runtime.session())).size());
            assertTrue(await(delivery.deliver(r -> assertEquals(failed, r))));
            assertTrue(value(runtime.pending(runtime.session())).isEmpty());
        }
    }

    @Test void creationRejectionCannotClearEarlierFailureForTheSameKey() throws IOException {
        var p = project("目录非空");
        Files.createDirectories(p.directory());
        Files.writeString(p.directory().resolve("keep"), "preserved");
        try (var runtime = start()) {
            var first = await(runtime.create(p));
            assertEquals(Status.FAILED, first.status());
            var changed = await(runtime.create(new CreateProject(p.id(), p.operation(), p.directory(), "另一名称", null)));
            assertEquals(Code.OPERATION_MISMATCH, changed.problem().code());
            assertTrue(await(org.panelweft.ui.ReceiptDelivery.confirmDisplayed(runtime, runtime.commands(),
                    Optional.empty(), key(p), changed)));
            assertEquals(1, value(runtime.pending(Optional.empty())).size());
            assertTrue(await(org.panelweft.ui.ReceiptDelivery.confirmDisplayed(runtime, runtime.commands(),
                    Optional.empty(), key(p), first)));
            assertTrue(value(runtime.pending(Optional.empty())).isEmpty());
        }
    }

    @Test void k09CreateDoesNotSwitchAndOnlyTheCurrentSessionCanHandOver() {
        var p = project("甲 #1");
        var q = project("乙");
        try (var runtime = start()) {
            var service = runtime.projects();
            var one = value(service.create(p));
            assertEquals(one, value(service.create(p)));
            assertEquals(Code.OPERATION_MISMATCH, await(service.create(new CreateProject(p.id(), p.operation(),
                    p.directory(), "改名", null))).problem().code());
            assertTrue(value(service.current()).isEmpty());
            var context = value(service.open(null, null, p.directory()));
            assertEquals(one, context.project());
            var old = context.session();
            var two = value(service.create(q));
            assertEquals(old, runtime.session().orElseThrow());
            assertEquals(List.of(two, one), value(service.recent()));
            assertEquals(context, value(service.open(old, p.id(), p.directory())));
            assertEquals(Code.INVALID_ARGUMENT, await(service.open(old, p.id(), q.directory())).problem().code());
            assertEquals(context, value(service.current()).orElseThrow());
            var next = value(service.open(old, q.id(), q.directory()));
            assertEquals(Code.SESSION_INVALID, await(service.close(old)).problem().code());
            assertEquals(Code.SESSION_INVALID, await(runtime.commands().save(first(old), hero())).problem().code());
            assertEquals(next, value(service.current()).orElseThrow());
            assertEquals(2, value(service.pending(Optional.empty())).size());
            assertTrue(value(service.pending(runtime.session())).isEmpty());
            assertEquals(Code.STATE_CONFLICT, await(service.acknowledge(runtime.session(), key(q), Status.OK)).problem().code());
            assertEquals(Code.STATE_CONFLICT, await(service.acknowledge(Optional.empty(), key(p), Status.FAILED)).problem().code());
            value(service.acknowledge(Optional.empty(), key(p), Status.OK));
            value(service.acknowledge(Optional.empty(), key(p), Status.OK));
            value(service.close(next.session()));
        }
        try (var again = start()) {
            var pending = value(again.pending(Optional.empty()));
            assertEquals(1, pending.size());
            assertEquals(key(q), pending.getFirst().key());
            assertEquals(p.id().value(), value(again.creation(key(p))).outcome().value().objects().getFirst());
            assertEquals(Status.UNKNOWN, value(again.creation(key(project("missing")))).outcome().status());
        }
    }

    @Test void j01FailedHandoverRetainsAccessToThePreviousProject() throws IOException {
        var p = project("p");
        var q = project("q");
        try (var runtime = start(); var other = new ProjectRuntime(root.resolve("other"), List.of())) {
            value(runtime.create(p));
            value(runtime.create(q));
            var old = value(runtime.open(null, p.id(), p.directory())).session();
            var owner = value(other.open(null, null, q.directory())).session();
            assertEquals(Code.RESOURCE_BUSY, await(runtime.open(old, q.id(), q.directory())).problem().code());
            assertEquals(old, runtime.session().orElseThrow());
            value(other.close(owner));
            Files.writeString(q.directory().resolve("panelweft.sqlite"), "damaged");
            assertEquals(Status.FAILED, await(runtime.open(old, q.id(), q.directory())).status());
            assertEquals(old, runtime.session().orElseThrow());
            assertEquals(1, value(runtime.commands().save(first(old), hero())).versions().getFirst().versionNumber());
            assertEquals(List.of(p.id()), value(runtime.recent()).stream().map(ProjectInfo::id).toList());
        }
    }

    @Test void j02CoreAndContributedMigrationsRunInOrderAndAFailedUpgradeIsRetryable() {
        var p = project("migration");
        var migration = new Migration("generation", 1, List.of(
                "CREATE TABLE gen_test(id TEXT PRIMARY KEY REFERENCES project(id))",
                "INSERT INTO gen_test SELECT id FROM project"));
        try (var runtime = start()) {
            value(runtime.create(p));
        }
        var bad = new Migration("generation", 2, List.of("INSERT INTO gen_test SELECT id FROM project"));
        try (var runtime = new ProjectRuntime(root.resolve("failure"), List.of(migration, bad))) {
            assertEquals(Status.FAILED, await(runtime.open(null, p.id(), p.directory())).status());
            assertTrue(runtime.session().isEmpty());
            assertTrue(SqliteProjectStorage.inspect(p.directory(), () ->
                    sql().query("SELECT 1 FROM schema_version WHERE module='generation'", r -> 1)).isEmpty());
        }
        for (int i = 0; i < 2; i++) {
            try (var runtime = new ProjectRuntime(root.resolve("retry"), List.of(migration))) {
                value(runtime.open(null, p.id(), p.directory()));
                assertEquals(List.of(p.id().value().toString()), SqliteProjectStorage.inspect(p.directory(),
                        () -> sql().query("SELECT id FROM gen_test", r -> r.getString(1))));
            }
        }
    }

    @Test void j03IndexBeforeEntryAfterCommitAndUnavailableAreDistinguished() throws Exception {
        var indexed = project("indexed");
        var committed = project("committed");
        var missing = project("missing");
        Files.createDirectory(indexed.directory());
        try (var catalog = new ProjectCatalog(root.resolve("本地 索引"));
             var storage = new SqliteProjectStorage(CoreSchema.migrations())) {
            for (var p : List.of(indexed, committed, missing)) {
                assertTrue(catalog.index(key(p), p.directory(), CoreSchema.creationDigest(p)));
            }
            await(storage.create(committed.id().value(), committed.directory(), () -> catalog.entering(key(committed)),
                    () -> CoreSchema.initialize(committed, CoreSchema.creationDigest(committed))));
        }
        try (var runtime = start()) {
            var pending = value(runtime.pending(Optional.empty()));
            assertEquals(3, pending.size());
            var refused = value(runtime.creation(key(indexed))).outcome();
            assertEquals(Code.PERSISTENCE_ERROR, refused.problem().code());
            assertEquals(refused.problem(), await(runtime.create(indexed)).problem());
            assertFalse(Files.exists(indexed.directory().resolve("panelweft.sqlite")));
            assertEquals(Status.OK, value(runtime.creation(key(committed))).outcome().status());
            assertEquals(List.of(committed.id()), value(runtime.recent()).stream().map(ProjectInfo::id).toList());
            assertEquals(Status.UNKNOWN, await(runtime.create(missing)).status());
            assertFalse(Files.exists(missing.directory()));
            assertEquals(Status.UNKNOWN, value(runtime.pending(Optional.empty())).stream()
                    .filter(o -> o.key().equals(key(missing))).findFirst().orElseThrow().status());
        }
    }

    @Test void j05LostDeliverySurvivesTwoReopensWithOneVersionAndOneEvent() throws Exception {
        var p = project("reply");
        Write write;
        Receipt receipt;
        try (var runtime = start()) {
            value(runtime.create(p));
            var session = value(runtime.open(null, null, p.directory())).session();
            var calls = new LinkedBlockingQueue<Event>();
            var topics = Set.of(Topic.VERSION_CREATED);
            runtime.events().subscribe(runtime.session(), topics, e -> { throw new IllegalStateException("private"); });
            runtime.events().subscribe(runtime.session(), topics, calls::add);
            write = first(session);
            var a = runtime.commands().save(write, hero());
            var b = runtime.commands().save(write, hero());
            var r1 = await(a);
            var r2 = await(b);
            assertTrue(r1.status() == Status.OK || r2.status() == Status.OK);
            receipt = r1.status() == Status.OK ? r1.value() : r2.value();
            var second = r1.status() == Status.OK ? r2 : r1;
            if (second.status() == Status.OK) assertEquals(receipt, second.value());
            else assertEquals(Status.UNKNOWN, second.status());
            var event = calls.poll(3, TimeUnit.SECONDS);
            assertNotNull(event);
            assertEquals(receipt.key(), event.cause());
            assertTrue(calls.isEmpty());
        }
        for (int i = 0; i < 2; i++) {
            try (var runtime = start()) {
                var session = value(runtime.open(null, null, p.directory())).session();
                var pending = value(runtime.pending(runtime.session()));
                assertEquals(1, pending.size());
                assertEquals(write.submitted(), pending.getFirst().submitted());
                var query = new Query(session, randomUUID());
                assertEquals(receipt, value(runtime.commands().receipt(query, receipt.key())).outcome().value());
                assertEquals(receipt, value(runtime.commands().save(
                        new Write(session, write.id(), null, write.submitted(), null), hero())));
                var ref = receipt.versions().getFirst().saved();
                assertEquals(hero().content(), value(runtime.queries().detail(query, ref)).content());
                assertEquals(1, value(runtime.queries().summary(query, ref.asset())).versionCount());
                if (i == 1) {
                    value(runtime.acknowledge(runtime.session(), receipt.key(), Status.OK));
                    assertTrue(value(runtime.pending(runtime.session())).isEmpty());
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void j04InterruptedAfterAcceptanceNeedsExclusiveEvidenceBeforeFailure(boolean reopen) throws Exception {
        var p = project("interrupted");
        // Abort the terminal CHECK transaction. The durable acceptance is all a restart will see.
        try (var runtime = start()) {
            value(runtime.create(p));
        }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + p.directory().resolve("panelweft.sqlite").toUri());
             var statement = db.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER lost_terminal BEFORE UPDATE OF status ON operation
                    WHEN NEW.status='CHECK' BEGIN SELECT RAISE(ABORT,'test'); END""");
        }
        Write write;
        OpKey key;
        try (var runtime = start()) {
            var session = value(runtime.open(null, null, p.directory())).session();
            var saved = value(runtime.commands().save(first(session), hero()));
            value(runtime.acknowledge(runtime.session(), saved.key(), Status.OK));
            write = first(session);
            key = new OpKey(p.id(), Action.SAVE_ASSET, write.id());
            assertEquals(Status.UNKNOWN, await(runtime.commands().save(write, hero())).status());
            assertEquals(Status.UNKNOWN, value(runtime.pending(runtime.session())).getFirst().status());
            assertEquals(Status.UNKNOWN, value(runtime.commands().receipt(
                    new Query(session, randomUUID()), key)).outcome().status());
            var another = new Write(session, new OperationId(randomUUID()), null, write.submitted(), null);
            assertEquals(Code.STATE_CONFLICT, await(runtime.commands().save(another, hero())).problem().code());
            assertEquals(Code.STATE_CONFLICT, await(runtime.acknowledge(runtime.session(), key, Status.UNKNOWN)).problem().code());
            if (!reopen) {
                value(runtime.reconcile(session));
                assertEquals(session, runtime.session().orElseThrow());
                assertEquals(Status.FAILED, value(runtime.pending(runtime.session())).getFirst().status());
            }
        }
        try (var runtime = start()) {
            var session = value(runtime.open(null, p.id(), p.directory())).session();
            var query = new Query(session, randomUUID());
            var result = value(runtime.commands().receipt(query, key)).outcome();
            assertEquals(Code.PERSISTENCE_ERROR, result.problem().code());
            assertEquals(result, await(runtime.commands().save(
                    new Write(session, write.id(), null, write.submitted(), null), hero())));
            var found = value(runtime.queries().search(new Window(query, 0, 50, null),
                    new Filter(Kind.CHARACTER, null, Purpose.MANAGE, false)));
            assertEquals(1, found.items().size());
            assertEquals(1, found.items().getFirst().versionCount());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"DELETE FROM op_binding",
            "UPDATE op_binding SET local_id='a5553e33-96ad-4773-90b3-aa9483820223'",
            "DELETE FROM op_object"})
    void j06MissingSuccessEvidenceRefusesPublicationInsteadOfRepairingTheReceipt(String damage) throws Exception {
        var p = project("inconsistent");
        try (var runtime = start()) {
            value(runtime.create(p));
            var session = value(runtime.open(null, p.id(), p.directory())).session();
            value(runtime.commands().save(first(session), hero()));
        }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + p.directory().resolve("panelweft.sqlite").toUri());
             var statement = db.createStatement()) {
            assertEquals(1, statement.executeUpdate(damage));
        }
        try (var runtime = start()) {
            assertEquals(Status.FAILED, await(runtime.open(null, p.id(), p.directory())).status());
            assertTrue(runtime.session().isEmpty());
        }
    }

    @Test void k03QueuedEventsRecheckSubscriptionAndSessionBeforeDelivery() throws Exception {
        try (var bus = new SessionEventBus()) {
            var session = new Session(project("first").id(), new SessionId(randomUUID()));
            var next = new Session(project("next").id(), new SessionId(randomUUID()));
            var topics = Set.of(Topic.CURRENT_CHANGED);
            assertThrows(IllegalArgumentException.class, () -> bus.subscribe(Optional.empty(), topics, e -> {}));
            var entered = new CountDownLatch(1);
            var resume = new CountDownLatch(1);
            var changed = new CountDownLatch(1);
            var count = new AtomicInteger();
            bus.change(session);
            bus.subscribe(Optional.empty(), Set.of(Topic.PROJECT_OPENED), event -> changed.countDown());
            bus.subscribe(Optional.of(session), topics, event -> {
                entered.countDown();
                awaitLatch(resume);
            });
            Subscription closed = bus.subscribe(Optional.of(session), topics, event -> count.incrementAndGet());
            bus.subscribe(Optional.of(session), topics, event -> count.incrementAndGet());
            var event = new Event(randomUUID(), session, Topic.CURRENT_CHANGED, java.time.Instant.now(),
                    new OpKey(session.project(), Action.SWITCH_VERSION, new OperationId(randomUUID())),
                    new Ref(new AssetId(randomUUID()), new VersionId(randomUUID())), null, null, null);
            bus.publish(event);
            awaitLatch(entered);
            bus.publish(event);
            closed.close();
            closed.close();
            bus.change(next);
            bus.publish(event);
            resume.countDown();
            awaitLatch(changed);
            assertEquals(0, count.get());
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}

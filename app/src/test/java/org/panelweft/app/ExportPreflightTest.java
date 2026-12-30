package org.panelweft.app;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.app.ExportPreflight.Basis;
import org.panelweft.app.ExportPreflight.Report;
import org.panelweft.persistence.SqliteProjectStorage;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.core.Results.*;

class ExportPreflightTest {
    private final Session session = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
    private Session current = session;
    private final Queue<Runnable> ui = new ArrayDeque<>();
    private final Queue<CompletableFuture<Result<ExportSnapshot>>> frozen = new ArrayDeque<>();
    private final List<UUID> released = new ArrayList<>();
    private final List<Result<Report>> shown = new ArrayList<>();
    private Basis basis = new Basis(3, 2);
    private BiFunction<Session, UUID, CompletionStage<Result<Unit>>> release = (s, id) -> completedFuture(ok(Unit.DONE));
    private final ExportPreflight check = new ExportPreflight(session, () -> Optional.ofNullable(current), ui::add,
            q -> completedFuture(ok(basis)), q -> frozen.remove().minimalCompletionStage(), (owner, lease) -> {
                assertEquals(session, owner);
                released.add(lease);
                return release.apply(owner, lease);
            });

    private CompletableFuture<Result<ExportSnapshot>> start() {
        var stage = new CompletableFuture<Result<ExportSnapshot>>();
        frozen.add(stage);
        check.start(shown::add);
        return stage;
    }

    private static Ref ref() { return new Ref(new AssetId(randomUUID()), new VersionId(randomUUID())); }

    private ExportSnapshot snapshot(boolean sample) {
        var layout = new PageLayout(Layout.SINGLE, List.of(new Slot(Position.FULL, ref())));
        var page = new ExportPage(1, ref(), layout, List.of(new ResourceId(randomUUID())), List.of());
        return new ExportSnapshot(randomUUID(), session, basis.order(), List.of(page), sample);
    }

    private Event event(Topic topic) {
        var cause = topic == Topic.ASSET_STATE_CHANGED
                ? new OpKey(session.project(), Action.SET_ACTIVE, new OperationId(randomUUID())) : null;
        var subject = topic == Topic.ORDER_CHANGED ? session.project().value() : randomUUID();
        return new Event(randomUUID(), session, topic, Instant.now(), cause, ref(), subject, null, null);
    }

    @Test void successfulCheckSurvivesItsOwnRefreshButNotAChangedProject() {
        for (var topic : List.of(Topic.ORDER_CHANGED, Topic.VERSION_CREATED, Topic.CURRENT_CHANGED,
                Topic.ASSET_STATE_CHANGED, Topic.LINKS_CHANGED, Topic.ISSUES_CHANGED)) {
            var snapshot = snapshot(false);
            start().complete(ok(snapshot));
            assertEquals(snapshot.lease(), released.getLast());
            assertTrue(shown.isEmpty());
            ui.remove().run();
            assertEquals(ok(new Report(3, 1, false)), shown.removeFirst());
            assertFalse(check.pending());
            assertFalse(check.newerBatch(3));
            assertFalse(check.newerBatch(2));
            assertTrue(check.changed(event(topic)), topic.name());
            assertFalse(check.changed(event(topic)));
        }
        start().complete(ok(snapshot(true)));
        ui.remove().run();
        assertTrue(shown.getFirst().value().sample());
        assertTrue(check.newerBatch(4));
    }

    @Test void newerImpactPageCanArriveWhileTheSuccessIsAlreadyQueued() {
        start().complete(ok(snapshot(false)));
        assertFalse(check.newerBatch(4));
        ui.remove().run();
        assertEquals(Code.STALE_QUERY, shown.removeFirst().problem().code());
    }

    @Test void repliesAreDiscardedEvenIfAlreadyQueuedAndNewerLeaseReturnsFirst() {
        var old = start();
        var previous = snapshot(false);
        assertTrue(check.changed(event(Topic.LINKS_CHANGED)));
        var next = snapshot(true);
        start().complete(ok(next));
        ui.remove().run();
        assertFalse(check.drained().toCompletableFuture().isDone());
        old.complete(ok(previous));
        assertTrue(check.drained().toCompletableFuture().isDone());
        assertEquals(List.of(next.lease(), previous.lease()), released);
        assertEquals(List.of(ok(new Report(3, 1, true))), shown);
        start().complete(ok(snapshot(false)));
        assertTrue(check.changed(event(Topic.CURRENT_CHANGED)));
        ui.remove().run();
        assertEquals(1, shown.size());
    }

    @Test void closedTabAndSwitchedSessionDiscardResultsWithoutCancellingOriginalRelease() {
        var suspended = new CompletableFuture<Result<Unit>>();
        release = (s, id) -> suspended;
        var first = snapshot(false);
        var closed = start();
        check.clear();
        closed.complete(ok(first));
        assertFalse(check.drained().toCompletableFuture().isDone());
        suspended.complete(ok(Unit.DONE));
        assertTrue(check.drained().toCompletableFuture().isDone());
        var second = snapshot(false);
        var switched = start();
        current = new Session(session.project(), new SessionId(randomUUID()));
        switched.complete(ok(second));
        assertEquals(List.of(first.lease(), second.lease()), released);
        assertTrue(ui.isEmpty());
        current = session;
        start().complete(ok(snapshot(false)));
        current = null;
        ui.remove().run();
        assertTrue(shown.isEmpty());
    }

    @Test void revisionAndPageOrderAreRecheckedAfterLeaseReturnEvenBeforeEventsArrive() {
        for (var change : List.of(new Basis(4, 2), new Basis(3, 3))) {
            basis = new Basis(3, 2);
            var suspended = new CompletableFuture<Result<Unit>>();
            release = (s, id) -> suspended;
            start().complete(ok(snapshot(false)));
            assertTrue(ui.isEmpty());
            basis = change;
            suspended.complete(ok(Unit.DONE));
            ui.remove().run();
            assertEquals(Code.STALE_QUERY, shown.removeFirst().problem().code());
        }
        assertEquals(2, released.size());
    }

    @Test void independentResourceNoticeInvalidatesSuccessButKeepsTheFailingPageAndSlot() {
        var task = start();
        assertFalse(check.changed(event(Topic.ISSUES_CHANGED)));
        task.complete(ok(snapshot(true)));
        ui.remove().run();
        assertEquals(Code.STALE_QUERY, shown.removeFirst().problem().code());

        var fault = new Problem(Code.RESOURCE_UNREADABLE, "无法读取", "page[2].TOP", randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null);
        task = start();
        assertFalse(check.changed(event(Topic.ISSUES_CHANGED)));
        task.complete(new Result<>(Status.FAILED, null, fault));
        ui.remove().run();
        assertEquals(fault, shown.getFirst().problem());
        assertFalse(check.changed(event(Topic.ISSUES_CHANGED)));
        assertEquals(1, released.size()); // Only the first freeze supplied a lease.
    }

    @Test void releaseFailureAndExceptionsNeverProduceSuccessOrBlockTheNextRequest() {
        release = (s, id) -> completedFuture(fail(Code.RESOURCE_BUSY));
        var busy = snapshot(false);
        start().complete(ok(busy));
        ui.remove().run();
        assertEquals(Code.RESOURCE_BUSY, shown.removeFirst().problem().code());
        release = (s, id) -> { throw new IllegalStateException(); };
        var failure = snapshot(false);
        start().complete(ok(failure));
        ui.remove().run();
        assertEquals(Code.PERSISTENCE_ERROR, shown.removeFirst().problem().code());
        start().completeExceptionally(new CancellationException());
        ui.remove().run();
        assertNotEquals(Status.OK, shown.removeFirst().status());
        assertEquals(List.of(busy.lease(), busy.lease(), failure.lease(), failure.lease()), released);
        assertFalse(check.pending());
        assertTrue(check.drained().toCompletableFuture().isDone());
    }

    @Test void lostReleaseReplyRetriesOnlyTheSameLeaseAndAFailedFinalReadCannotResurrectIt() {
        var snapshot = snapshot(false);
        release = (s, id) -> released.size() == 1 ? CompletableFuture.failedFuture(new IllegalStateException())
                : completedFuture(ok(Unit.DONE));
        start().complete(ok(snapshot));
        ui.remove().run();
        assertEquals(List.of(snapshot.lease(), snapshot.lease()), released);
        assertEquals(Status.OK, shown.removeFirst().status());

        var next = snapshot(false);
        var calls = new ArrayDeque<Basis>(List.of(basis));
        var failedRead = new ExportPreflight(session, () -> Optional.of(session), ui::add,
                q -> completedFuture(ok(calls.remove())), q -> completedFuture(ok(next)), (s, lease) -> {
                    released.add(lease);
                    return completedFuture(ok(Unit.DONE));
                });
        failedRead.start(shown::add);
        ui.remove().run();
        assertEquals(Code.PERSISTENCE_ERROR, shown.removeFirst().problem().code());
        assertEquals(List.of(snapshot.lease(), snapshot.lease(), next.lease()), released);
    }

    @Test void realPreflightReleasesEachBatchAndRefreezesAfterReorderAndMissingOriginal(@TempDir Path home)
            throws Exception {
        var project = home.resolve("潮汐邮局");
        try (var runtime = new ProjectRuntime(home.resolve("index"), List.of())) {
            var demo = DemoProject.seed(runtime, project);
            var session = demo.session();
            var checker = new ExportPreflight(runtime, session, Runnable::run);
            var result = new LinkedBlockingQueue<Result<Report>>();
            checker.start(result::add);
            var first = result.poll(15, TimeUnit.SECONDS);
            assertEquals(Status.OK, first.status());
            assertEquals(2, first.value().pages());
            assertTrue(first.value().sample());
            noHolds(project);
            var changes = new LinkedBlockingQueue<Event>();
            try (var subscription = runtime.events().subscribe(Optional.of(session), ExportPreflight.CHANGES, changes::add)) {
                var order = runtime.structures().order(new Query(session, randomUUID()), OrderKind.PAGES)
                        .toCompletableFuture().join().value();
                var command = new Write(session, new OperationId(randomUUID()), null,
                        new DraftMark(new DraftId(randomUUID()), 1), null);
                var swap = new PageOrder(order.revision(), order.members().reversed());
                assertEquals(Status.OK, runtime.structures().reorderPages(command, swap).toCompletableFuture().join().status());
                var event = changes.poll(10, TimeUnit.SECONDS);
                assertEquals(Topic.ORDER_CHANGED, event.topic());
                assertTrue(checker.changed(event));
                var frame = runtime.queries().detail(new Query(session, randomUUID()), demo.frame())
                        .toCompletableFuture().join().value();
                var image = ((ImageContent) frame.content()).resource();
                Files.move(project.resolve("resources").resolve(image.value().toString()), home.resolve("backup.png"));
                checker.start(result::add);
                var missing = result.poll(15, TimeUnit.SECONDS);
                assertEquals(Code.RESOURCE_UNREADABLE, missing.problem().code());
                assertEquals("page[2].TOP", missing.problem().location());
                assertTrue(ImpactTab.exportFailure(missing.problem()).contains("第 2 页上格"));
                noHolds(project);
            }
        }
    }

    private static void noHolds(Path project) {
        assertEquals(0, SqliteProjectStorage.inspect(project, () -> SqliteProjectStorage.sql()
                .query("SELECT count(*) FROM resource_hold WHERE purpose='EXPORT'", r -> r.getInt(1))
                .getFirst()).intValue());
    }

    @Test void committedReviewLinkCorrectionPageSlotAndResourceEventsEachInvalidateTheReport(@TempDir Path home)
            throws Exception {
        var project = home.resolve("潮汐邮局");
        try (var runtime = new ProjectRuntime(home.resolve("index"), List.of())) {
            var story = DemoProject.seed(runtime, project);
            var scope = story.session();
            var checker = new ExportPreflight(runtime, scope, Runnable::run);
            Supplier<Query> query = () -> new Query(scope, randomUUID());
            Supplier<Write> plain = () -> new Write(scope, new OperationId(randomUUID()), null, null, null);
            Supplier<Write> edit = () -> new Write(scope, new OperationId(randomUUID()), null,
                    new DraftMark(new DraftId(randomUUID()), 1), null);
            var issues = runtime.dependencies().impacts(new Window(query.get(), 0, 10, null), story.page())
                    .toCompletableFuture().join().value().items().getFirst().causes();
            var cause = issues.stream().filter(i -> i.id().equals(story.issue())).findFirst().orElseThrow();
            var defer = new Decision(cause.id(), cause.revision(), cause.output(), cause.actual(), cause.target(),
                    Choice.DEFER, "保留待复核");
            invalidates(runtime, checker, Topic.ISSUES_CHANGED, () -> runtime.dependencies().review(plain.get(), defer));
            var frame = runtime.queries().detail(query.get(), story.frame()).toCompletableFuture().join().value();
            var links = List.of(frame.effective().getFirst(), new Link(story.role(), Use.CHARACTER, "袖章", null, null, null));
            invalidates(runtime, checker, Topic.LINKS_CHANGED, () -> runtime.dependencies().correct(
                    plain.get(), story.frame(), frame.linkRevision(), links, "核实服饰位置"));
            var page = runtime.queries().detail(query.get(), story.page()).toCompletableFuture().join().value();
            var layout = (PageLayout) page.content();
            var rename = new PageEdit(story.page(), "退潮", layout, null, null, page.linkRevision(), null, null);
            invalidates(runtime, checker, Topic.VERSION_CREATED, () -> runtime.commands().savePage(edit.get(), rename));
            var current = runtime.queries().summary(query.get(), story.page().asset()).toCompletableFuture().join().value();
            var change = new SlotChange(Position.BOTTOM, layout.slots().getLast().frame(), story.frame());
            var swap = new Swap(current.current(), 0, List.of(change), List.of(), null, null);
            invalidates(runtime, checker, Topic.CURRENT_CHANGED, () -> runtime.commands().replaceSlots(edit.get(), swap));
            var image = ((ImageContent) frame.content()).resource();
            invalidates(runtime, checker, Topic.ISSUES_CHANGED, () -> {
                Files.move(project.resolve("resources").resolve(image.value().toString()), home.resolve("held"));
                return runtime.resources().inspect(query.get(), image);
            });
            noHolds(project);
        }
    }

    private static void invalidates(ProjectRuntime runtime, ExportPreflight checker, Topic topic,
                                    Callable<? extends CompletionStage<? extends Result<?>>> mutate) throws Exception {
        var checked = new CompletableFuture<Result<Report>>();
        checker.start(checked::complete);
        assertEquals(Status.OK, checked.get(15, TimeUnit.SECONDS).status());
        var event = new CompletableFuture<Event>();
        try (var subscription = runtime.events().subscribe(runtime.session(), Set.of(topic), event::complete)) {
            var reply = mutate.call().toCompletableFuture().get(15, TimeUnit.SECONDS);
            assertEquals(Status.OK, reply.status(), () -> reply.problem().code().name());
            assertTrue(checker.changed(event.get(10, TimeUnit.SECONDS)), topic.name());
        }
    }
}

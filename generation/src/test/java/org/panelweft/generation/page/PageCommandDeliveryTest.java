package org.panelweft.generation.page;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

import org.junit.jupiter.api.Test;
import org.panelweft.api.*;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.*;

class PageCommandDeliveryTest {
    private final Session session = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
    private final OpKey key = new OpKey(session.project(), Action.ORDER_PAGES, new OperationId(randomUUID()));
    private final List<AssetId> members = List.of(new AssetId(randomUUID()), new AssetId(randomUUID()));
    private final DraftMark mark = new DraftMark(new DraftId(randomUUID()), 1);
    private final DraftService drafts = unused(DraftService.class);
    private final PageDraftCoordinator editor = new PageDraftCoordinator(drafts, mark.draft());
    private final PageOrderEditing editing = new PageOrderEditing(session, 3, members, members.reversed(),
            editor, 3, editor.beginEdit().sequence());
    private int writes, reads, acknowledgements;
    private List<PendingOperation> records = List.of();
    private final AssetCommandService commands = proxy(AssetCommandService.class, (self, method, args) -> {
        assertEquals("receipt", method.getName());
        assertEquals(session, ((Query) args[0]).session());
        assertEquals(key, args[1]);
        reads++;
        return completedFuture(PageResults.ok(new Lookup(key, receipt(4, true))));
    });
    private final PageOrderService orders = new PageOrderService(proxy(StructureService.class, (self, method, args) -> {
        assertEquals("reorderPages", method.getName());
        assertEquals(key.id(), ((Write) args[0]).id());
        writes++;
        return completedFuture(PageResults.unknown("lost"));
    }), drafts);
    private final ProjectService projects = proxy(ProjectService.class, (self, method, args) -> {
        assertEquals(Optional.of(session), args[0]);
        if (method.getName().equals("pending")) return completedFuture(PageResults.ok(records));
        assertEquals("acknowledge", method.getName());
        assertEquals(key, args[1]);
        assertEquals(Status.OK, args[2]);
        return completedFuture(++acknowledgements == 1 ? PageResults.failed(Code.PERSISTENCE_ERROR, "ack")
                : PageResults.ok(Unit.DONE));
    });

    private PageCommandDelivery receiver() {
        var queries = unused(AssetQueryService.class);
        var resources = unused(ResourceService.class);
        var tools = new PageTools(new ReplacementService(queries, unused(DependencyService.class), commands), orders,
                new ExportPreflightService(queries, resources), new ExportService(unused(PlatformService.class), resources),
                commands, drafts, projects);
        return new PageCommandDelivery(session, tools);
    }

    private PendingOperation record(OpKey original, DraftMark submitted) {
        return new PendingOperation(original, submitted, null, null, null, null, original.project().value(),
                null, Status.OK, Instant.EPOCH);
    }

    private Result<Receipt> receipt(long revision, boolean changed) {
        return PageResults.ok(new Receipt(key, Instant.EPOCH, List.of(), revision, List.of(), 0, changed, randomUUID()));
    }

    private PageCommandDelivery loseResponse() {
        var receiver = receiver();
        var lost = await(orders.submit(editing, key.id(), receiver));
        assertEquals(Status.UNKNOWN, lost.status());
        assertTrue(receiver.pending());
        assertEquals(1, writes);
        return receiver;
    }

    @Test void admissionRaceNeverInstallsAnUnsentKeyAndAckRetryDoesNotReapply() {
        var owner = loseResponse();
        var other = receiver();
        assertEquals(Status.UNKNOWN, await(orders.submit(editing, new OperationId(randomUUID()), other)).status());
        assertFalse(other.pending());
        assertEquals(1, writes);
        var oldQuery = await(owner.lookup());
        assertEquals(0, editor.formalSequence());
        assertTrue(PageCommand.busy(session, null));
        assertEquals(Status.OK, await(orders.reconcile(editing, key.id(), commands)).status());
        assertEquals(1, editor.formalSequence());
        editor.beginEdit();
        assertEquals(oldQuery, owner.accept(oldQuery, true));
        assertFalse(await(owner.acknowledge()));
        assertTrue(owner.displayed());
        assertEquals(oldQuery, owner.accept(PageResults.unknown("late"), true));
        assertTrue(await(owner.acknowledge()));
        assertEquals(2, acknowledgements);
        assertEquals(2, reads);
        assertTrue(editor.dirty());
        assertEquals(1, editor.formalSequence());
        assertEquals(1, writes);
    }

    @Test void onlyExactDurableIdentityAllowsDetachAndReattachWithWriteGuardIntact() {
        var owner = loseResponse();
        assertFalse(await(owner.recorded()));
        records = List.of(record(key, new DraftMark(mark.draft(), 2)));
        assertFalse(await(owner.recorded()));
        var otherProject = new ProjectId(randomUUID());
        records = List.of(record(new OpKey(otherProject, Action.ORDER_PAGES, key.id()), mark));
        assertEquals(Status.FAILED, await(owner.discover(null)).status());
        assertFalse(await(owner.recorded()));
        assertFalse(PageCommand.busy(new Session(otherProject, session.id()), null));
        records = List.of(record(key, mark));
        assertTrue(await(owner.recorded()));
        var next = receiver();
        var recorded = await(next.discover(null)).value().orElseThrow();
        assertFalse(next.restore(recorded));
        owner.detach();
        records = List.of(); // The project inbox acknowledged it while the original tab was closed.
        assertEquals(Status.UNKNOWN, await(orders.submit(editing, key.id())).status());
        var inSession = await(next.discover(null)).value().orElseThrow();
        assertTrue(recorded.sameIdentity(inSession));
        assertTrue(next.restore(inSession));
        assertFalse(await(next.recorded()), "detached memory is not durable evidence");
        assertEquals(Status.UNKNOWN, next.accept(receipt(3, false), true).status());
        assertEquals(Status.UNKNOWN, next.accept(receipt(99, true), true).status());
        assertTrue(PageCommand.busy(session, null));
        assertEquals(Status.OK, next.accept(await(next.lookup()), true).status());
        assertFalse(PageCommand.busy(session, null));
        assertEquals(0, editor.formalSequence(), "closed editor was modified");
        assertEquals(Status.FAILED, await(orders.submit(editing, key.id())).status());
        assertEquals(1, writes);
    }

    private static <T> T await(CompletionStage<T> stage) { return stage.toCompletableFuture().join(); }

    private static <T> T unused(Class<T> type) {
        return proxy(type, (self, method, args) -> fail("unexpected " + method));
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}

package org.panelweft.testing;

import org.junit.jupiter.api.Test;
import org.panelweft.api.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class FixtureEventTest {
    private final ContractFixture fixture = new InMemoryContractFixture();
    private final Session session = fixture.reset();
    private final Write write = new Write(session, new OperationId(randomUUID()), null,
            new DraftMark(new DraftId(randomUUID()), 1), null);
    private final AssetEdit edit = new AssetEdit(Kind.CHARACTER, null, null, "司机",
            new TextContent("戴蓝帽子", "", ""), List.of(), null, null, null);

    @Test
    void subscriberFailureDoesNotChangeCommittedSaveOrBlockDelivery() {
        var before = fixture.inspect(session.project());
        var bus = fixture.events();
        var scope = Optional.of(session);
        var topics = Set.of(Topic.VERSION_CREATED);
        var attempted = new ArrayList<Event>();
        var received = new ArrayList<Event>();
        bus.subscribe(scope, topics, event -> {
            attempted.add(event);
            throw new IllegalStateException("private callback details");
        });
        bus.subscribe(scope, topics, received::add);

        var result = fixture.commands().save(write, edit).toCompletableFuture().join();
        assertEquals(Status.OK, result.status());
        var key = new OpKey(session.project(), Action.SAVE_ASSET, write.id());
        var query = new Query(session, randomUUID());
        var lookup = fixture.commands().receipt(query, key).toCompletableFuture().join();
        assertEquals(Status.OK, lookup.status());
        assertEquals(result, lookup.value().outcome());
        Ref saved = result.value().versions().getFirst().saved();
        var detail = fixture.queries().detail(query, saved).toCompletableFuture().join();
        assertEquals(Status.OK, detail.status());
        assertEquals(edit.content(), detail.value().content());
        assertEquals(1, received.size());
        assertEquals(key, received.getFirst().cause());
        assertEquals(saved, received.getFirst().version());

        bus.publish(received.getFirst());
        assertEquals(result, fixture.commands().save(write, edit).toCompletableFuture().join());
        assertEquals(1, received.size());
        assertEquals(received, attempted);
        var after = fixture.inspect(session.project());
        assertEquals(before.versions() + 1, after.versions());
        assertEquals(before.successReceipts() + 1, after.successReceipts());
    }

    @Test
    void heldDeliveryRespectsClosedSubscriptionsAndRejectsOldSessionEvents() {
        var bus = fixture.events();
        var topics = Set.of(Topic.VERSION_CREATED);
        var closed = bus.subscribe(Optional.of(session), topics, event -> fail("closed subscriber invoked"));
        var received = new ArrayList<Event>();
        bus.subscribe(Optional.of(session), topics, received::add);
        fixture.next("AssetCommandService.save", Injection.HOLD);
        assertEquals(Status.OK, fixture.commands().save(write, edit).toCompletableFuture().join().status());
        assertTrue(received.isEmpty());
        closed.close();
        closed.close();
        fixture.deliver(write.id().value());
        assertEquals(1, received.size());

        Session reopened = fixture.reopen(session.project());
        bus.publish(received.getFirst());
        assertTrue(fixture.events(session).isEmpty());
        assertTrue(fixture.events(reopened).isEmpty());
    }

    @Test
    void subscriberAssertionsRemainVisibleToTheTest() {
        var failure = new AssertionError("subscriber assertion");
        fixture.events().subscribe(Optional.of(session), Set.of(Topic.PROJECT_OPENED), event -> {
            throw failure;
        });
        var received = new ArrayList<Event>();
        fixture.events().subscribe(Optional.of(session), Set.of(Topic.PROJECT_OPENED), received::add);
        var opened = new Event(randomUUID(), session, Topic.PROJECT_OPENED, Instant.EPOCH,
                null, null, null, null, null);
        assertSame(failure, assertThrows(AssertionError.class, () -> fixture.events().publish(opened)));
        assertEquals(List.of(opened), received);
    }
}

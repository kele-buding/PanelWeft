package org.panelweft.app;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;
import org.panelweft.ui.ReceiptDelivery;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class ReceiptDeliveryTest {
    private final InMemoryContractFixture fixture = new InMemoryContractFixture();
    private final Session session = fixture.reset();
    private final DraftMark submitted = new DraftMark(new DraftId(randomUUID()), 8);
    private final Write write = new Write(session, new OperationId(randomUUID()), null, submitted, null);
    private final AssetEdit character = new AssetEdit(Kind.CHARACTER, null, null, "车站检票员",
            new TextContent("圆形袖章", "", ""), List.of(), null, null, null);

    private ReceiptDelivery editor(Write request) {
        var key = new OpKey(session.project(), Action.SAVE_ASSET, request.id());
        return new ReceiptDelivery(Optional.of(session), key, fixture.projects(), fixture.commands(),
                Runnable::run, () -> true);
    }

    @Test void preAcceptanceRejectionsReleaseEditorWithoutAcknowledgingMissingOperation() {
        for (var code : List.of(Code.RESOURCE_BUSY, Code.STATE_CONFLICT, Code.SESSION_INVALID)) {
            var delivery = editor(write);
            var rejected = await(delivery.submit(() -> FxWorkbench.failure(code, "尚未受理")));
            assertEquals(code, rejected.orElseThrow().problem().code());
            assertTrue(await(delivery.deliver(result -> assertEquals(rejected.get(), result))), code.name());
            assertFalse(delivery.unresolved());
            assertTrue(await(delivery.deliver(result -> fail("duplicate display"))));
        }
    }

    @Test void editorRecoversOriginalBindingAfterLostReplyWithoutSubmittingAgain() {
        var before = fixture.inspect(session.project());
        var delivery = editor(write);
        fixture.next("AssetCommandService.save", Injection.LOST_REPLY);
        var first = delivery.submit(() -> fixture.commands().save(write, character));
        assertTrue(await(first).isEmpty());
        assertSame(first, delivery.submit(() -> fail("double click")));
        assertTrue(delivery.unresolved());
        var reopened = fixture.reopen(session.project());
        var scope = Optional.of(reopened);
        var pending = await(fixture.projects().pending(scope)).value().getFirst();
        assertEquals(write.id(), pending.key().id());
        var resumed = new ReceiptDelivery(scope, pending.key(), fixture.projects(), fixture.commands(),
                Runnable::run, () -> true);
        for (var fault : List.of(Injection.READ_FAILURE, Injection.NO_RECORD)) {
            fixture.next("AssetCommandService.receipt", fault);
            assertTrue(await(resumed.lookup()).isEmpty());
            assertFalse(await(resumed.deliver(result -> fail("missing result"))));
            assertTrue(resumed.unresolved());
            assertTrue(await(resumed.submit(() -> fail("must only look up"))).isEmpty());
        }
        assertEquals(Status.OK, await(resumed.lookup()).orElseThrow().status());
        var bindings = new ArrayList<Binding>();
        assertTrue(await(resumed.deliver(result -> bindings.addAll(result.value().versions()))));
        assertTrue(await(resumed.deliver(result -> fail("duplicate rebind"))));
        assertFalse(resumed.unresolved());
        assertTrue(await(fixture.projects().pending(scope)).value().isEmpty());
        assertEquals(submitted.draft(), bindings.getFirst().local());
        assertEquals(1, bindings.getFirst().versionNumber());
        assertEquals(before.versions() + 1, fixture.inspect(session.project()).versions());
    }

    @Test void duplicateRequiresDisplayedEvidenceAndSharesOneNewIdAcrossClicks() {
        assertEquals(Status.OK, await(fixture.commands().save(write, character)).status());
        var other = new Write(session, new OperationId(randomUUID()), null,
                new DraftMark(new DraftId(randomUUID()), 1), null);
        var duplicate = editor(other);
        var result = await(duplicate.submit(() -> fixture.commands().save(other, character))).orElseThrow();
        assertEquals(Status.CHECK, result.status());
        assertThrows(IllegalStateException.class, () -> duplicate.reconfirm(other));
        assertTrue(await(duplicate.deliver(check -> assertEquals(1, check.problem().matches().size()))));
        var confirmed = duplicate.reconfirm(other);
        assertSame(confirmed, duplicate.reconfirm(other));
        assertNotEquals(other.id(), confirmed.id());
        assertEquals(result.problem().evidence(), confirmed.confirmed());
        assertEquals(other.submitted(), confirmed.submitted());
        assertEquals(Status.OK, await(editor(confirmed).submit(() -> fixture.commands().save(confirmed, character)))
                .orElseThrow().status());
    }

    @Test void leaveRequiresSuccessfulLookupOfAllPendingLocalWrites() {
        fixture.next("AssetCommandService.save", Injection.CRASH_BEFORE_COMMIT);
        assertTrue(await(editor(write).submit(() -> fixture.commands().save(write, character))).isEmpty());
        assertFalse(LeaveChecks.settled(await(fixture.projects().pending(Optional.of(session)))));
        assertFalse(LeaveChecks.settled(Feedback.failed(Code.PERSISTENCE_ERROR)));
        fixture.next("ProjectService.open", Injection.UNTRUSTED);
        var untrusted = fixture.reopen(session.project());
        assertFalse(LeaveChecks.settled(await(fixture.projects().pending(Optional.of(untrusted)))));
        var recovered = fixture.reopen(session.project());
        var finalItems = await(fixture.projects().pending(Optional.of(recovered)));
        assertEquals(Status.FAILED, finalItems.value().getFirst().status());
        assertTrue(LeaveChecks.settled(finalItems));
    }

    @Test void pageUsesTheSameDeliveryAndRetryAfterAcknowledgementFailureOnlyRetriesAcknowledgement() {
        var key = new OpKey(session.project(), Action.SAVE_PAGE, write.id());
        var page = new PageEdit(null, "第 1 页", new PageLayout(Layout.SINGLE,
                List.of(new Slot(Position.FULL, new Ref(new AssetId(randomUUID()), new VersionId(randomUUID()))))),
                0L, null, null, null, null);
        var port = new PageSample();
        var active = new AtomicBoolean(true);
        var delivery = new ReceiptDelivery(Optional.of(session), key, port, port, Runnable::run, active::get);
        var outcome = await(delivery.submit(() -> port.savePage(write, page))).orElseThrow();
        assertEquals(Status.OK, outcome.status());
        var applied = new AtomicInteger();
        assertFalse(await(delivery.deliver(result -> {
            assertEquals(0, port.acknowledgements);
            assertEquals(1, result.value().structureRevision());
            assertEquals(submitted.draft(), result.value().versions().getFirst().local());
            applied.incrementAndGet();
        })));
        assertFalse(delivery.unresolved());
        assertEquals(outcome, await(delivery.submit(() -> fail("must not resave"))).orElseThrow());
        assertTrue(await(delivery.deliver(result -> applied.incrementAndGet())));
        assertEquals(1, applied.get());
        assertEquals(2, port.acknowledgements);
        assertEquals(1, port.saves);
        active.set(false);
        assertFalse(await(delivery.deliver(result -> fail("editor closed"))));
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    // Narrow page-side example only. Real page persistence comes with CORE-S2-04.
    private static final class PageSample implements AssetCommandService, ProjectService {
        private int saves;
        private int acknowledgements;
        private OpKey key;

        @Override public CompletionStage<Result<Receipt>> savePage(Write write, PageEdit page) {
            saves++;
            key = new OpKey(write.session().project(), Action.SAVE_PAGE, write.id());
            var saved = new Ref(new AssetId(randomUUID()), new VersionId(randomUUID()));
            var binding = new Binding(write.submitted().draft(), saved, 1);
            return FxWorkbench.success(new Receipt(key, Instant.now(), List.of(binding), page.orderRevision() + 1,
                    List.of(), 0, true, randomUUID()));
        }

        @Override public CompletionStage<Result<Unit>> acknowledge(Optional<Session> scope, OpKey key, Status seen) {
            assertEquals(this.key, key);
            assertEquals(Status.OK, seen);
            assertEquals(scope.orElseThrow().project(), key.project());
            return ++acknowledgements == 1 ? FxWorkbench.failure(Code.PERSISTENCE_ERROR, "交付失败")
                    : FxWorkbench.success(Unit.DONE);
        }

        public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) { throw new AssertionError(); }
        public CompletionStage<Result<Receipt>> replaceSlots(Write write, Swap swap) { throw new AssertionError(); }
        public CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) { throw new AssertionError(); }
        public CompletionStage<Result<Lookup>> receipt(Query query, OpKey key) { throw new AssertionError(); }
        public CompletionStage<Result<Lookup>> creation(OpKey key) { throw new AssertionError(); }
        public CompletionStage<Result<List<ProjectInfo>>> recent() { throw new AssertionError(); }
        public CompletionStage<Result<ProjectInfo>> create(CreateProject request) { throw new AssertionError(); }
        public CompletionStage<Result<List<PendingOperation>>> pending(Optional<Session> scope) { throw new AssertionError(); }
        public CompletionStage<Result<Context>> open(Session s, ProjectId id, Path dir) { throw new AssertionError(); }
        public CompletionStage<Result<Optional<Context>>> current() { throw new AssertionError(); }
        public CompletionStage<Result<Unit>> close(Session expected) { throw new AssertionError(); }
    }
}

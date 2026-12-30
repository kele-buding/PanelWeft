package org.panelweft.generation.page;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.junit.jupiter.api.Test;
import org.panelweft.api.AssetId;
import org.panelweft.api.Batch;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Kind;
import org.panelweft.api.PageOrder;
import org.panelweft.api.Query;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.api.Window;
import org.panelweft.api.ProjectId;

import static org.junit.jupiter.api.Assertions.*;

class PageDraftCoordinatorTest {
    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");
    private static final Session SESSION = new Session(new ProjectId(UUID.randomUUID()),
            new SessionId(UUID.randomUUID()));

    @Test
    void freshDraftStartsAtZeroAndOnlySuccessAdvancesSavedSequence() {
        var drafts = new ScriptedDrafts();
        var coordinator = new PageDraftCoordinator(drafts, new DraftId(UUID.randomUUID()));
        var firstEdit = new PageOrder(1, List.of(new AssetId(UUID.randomUUID())));

        assertEquals(0, coordinator.submitMark().sequence());
        var first = coordinator.store(SESSION, firstEdit);

        assertEquals(1, coordinator.localSequence());
        assertTrue(coordinator.dirty());
        assertEquals(1, drafts.marks.getFirst().sequence());
        assertSame(firstEdit, drafts.edits.getFirst());
        drafts.responses.getFirst().complete(PageResults.ok(
                new DraftHead(coordinator.draftId(), 1, Kind.PAGE, null, NOW)));

        assertEquals(Status.OK, await(first).status());
        assertEquals(1, coordinator.savedSequence());
        assertEquals(1, coordinator.latestHead().sequence());
        assertTrue(coordinator.dirty());
    }

    @Test
    void lateOlderDraftResponseCannotReplaceANewerSavedHead() {
        var drafts = new ScriptedDrafts();
        var id = new DraftId(UUID.randomUUID());
        var coordinator = new PageDraftCoordinator(drafts, id);
        var first = coordinator.store(SESSION, new PageOrder(1, List.of()));
        var second = coordinator.store(SESSION, new PageOrder(1, List.of()));

        drafts.responses.get(1).complete(PageResults.ok(
                new DraftHead(id, 2, Kind.PAGE, null, NOW.plusSeconds(2))));
        assertEquals(Status.OK, await(second).status());
        drafts.responses.get(0).complete(PageResults.ok(
                new DraftHead(id, 1, Kind.PAGE, null, NOW.plusSeconds(1))));
        assertEquals(Status.OK, await(first).status());

        assertEquals(2, coordinator.localSequence());
        assertEquals(2, coordinator.savedSequence());
        assertEquals(2, coordinator.latestHead().sequence());
    }

    @Test
    void failedOrUnknownStoreDoesNotAdvanceTheDraftLowerBound() {
        var drafts = new ScriptedDrafts();
        var id = new DraftId(UUID.randomUUID());
        var coordinator = new PageDraftCoordinator(drafts, id);
        var first = coordinator.store(SESSION, new PageOrder(1, List.of()));
        drafts.responses.getFirst().complete(PageResults.unknown("draft result unknown"));

        assertEquals(Status.UNKNOWN, await(first).status());
        assertEquals(1, coordinator.localSequence());
        assertEquals(0, coordinator.savedSequence());
        assertNull(coordinator.latestHead());

        var second = coordinator.store(SESSION, new PageOrder(1, List.of()));
        assertEquals(2, drafts.marks.get(1).sequence());
        drafts.responses.get(1).complete(PageResults.failed(
                org.panelweft.api.Code.PERSISTENCE_ERROR, "draft write failed"));
        assertEquals(Status.FAILED, await(second).status());
        assertEquals(0, coordinator.savedSequence());
    }

    @Test
    void restoredDraftContinuesSequenceAndFormalSavePreservesNewerInput() {
        var drafts = new ScriptedDrafts();
        var id = new DraftId(UUID.randomUUID());
        var restored = new DraftHead(id, 7, Kind.PAGE, null, NOW);
        var coordinator = new PageDraftCoordinator(drafts, restored);

        assertTrue(coordinator.dirty());
        var eighth = coordinator.store(SESSION, new PageOrder(1, List.of()));
        assertEquals(8, drafts.marks.getFirst().sequence());
        drafts.responses.getFirst().complete(PageResults.ok(
                new DraftHead(id, 8, Kind.PAGE, null, NOW)));
        assertEquals(Status.OK, await(eighth).status());
        DraftMark submittedAtEight = coordinator.submitMark();
        var ninth = coordinator.store(SESSION, new PageOrder(1, List.of()));
        assertEquals(9, drafts.marks.get(1).sequence());

        coordinator.formalSaveSucceeded(submittedAtEight);

        assertEquals(8, coordinator.formalSequence());
        assertEquals(9, coordinator.localSequence());
        assertTrue(coordinator.dirty());
        drafts.responses.get(1).complete(PageResults.ok(
                new DraftHead(id, 9, Kind.PAGE, null, NOW)));
        assertEquals(Status.OK, await(ninth).status());
        assertEquals(9, coordinator.savedSequence());
        assertTrue(coordinator.dirty());
        coordinator.formalSaveSucceeded(coordinator.submitMark());
        assertFalse(coordinator.dirty());
        assertEquals(9, coordinator.formalSequence());
    }

    @Test
    void beginEditReservesASequenceBeforeAnyDraftStore() {
        var drafts = new ScriptedDrafts();
        var id = new DraftId(UUID.randomUUID());
        var coordinator = new PageDraftCoordinator(drafts, id);

        DraftMark reserved = coordinator.beginEdit();

        assertEquals(1, reserved.sequence());
        assertEquals(1, coordinator.localSequence());
        assertTrue(coordinator.dirty());
        assertTrue(drafts.marks.isEmpty());
        var stored = coordinator.store(SESSION, reserved, new PageOrder(1, List.of()));
        assertEquals(1, drafts.marks.getFirst().sequence());
        drafts.responses.getFirst().complete(PageResults.ok(
                new DraftHead(id, 1, Kind.PAGE, null, NOW)));
        assertEquals(Status.OK, await(stored).status());
        assertEquals(1, coordinator.localSequence());
        assertEquals(1, coordinator.savedSequence());
        assertEquals(Status.FAILED, coordinator.store(SESSION,
                new DraftMark(id, 2), new PageOrder(1, List.of()))
                .toCompletableFuture().join().status());
        assertEquals(Status.FAILED, coordinator.store(SESSION,
                new DraftMark(new DraftId(UUID.randomUUID()), 1), new PageOrder(1, List.of()))
                .toCompletableFuture().join().status());
        assertEquals(1, drafts.marks.size());
    }

    @Test
    void discardDelegatesCoreDiscardAndClosesTheDraftSession() {
        var drafts = new ScriptedDrafts();
        var id = new DraftId(UUID.randomUUID());
        var coordinator = new PageDraftCoordinator(drafts, id);
        DraftMark reserved = coordinator.beginEdit();
        var stored = coordinator.store(SESSION, reserved, new PageOrder(1, List.of()));
        drafts.responses.getFirst().complete(PageResults.ok(
                new DraftHead(id, 1, Kind.PAGE, null, NOW)));
        assertEquals(Status.OK, await(stored).status());

        var discarded = await(coordinator.discard(SESSION));

        assertEquals(Status.OK, discarded.status());
        assertTrue(coordinator.discarded());
        assertFalse(coordinator.dirty());
        assertEquals(1, drafts.discardCalls);
        assertEquals(1, drafts.discardThrough.sequence());
        var after = await(coordinator.store(SESSION, new PageOrder(1, List.of())));
        assertEquals(Status.FAILED, after.status());
        assertEquals(org.panelweft.api.Code.STATE_CONFLICT, after.problem().code());
        assertThrows(IllegalStateException.class, coordinator::beginEdit);
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private static final class ScriptedDrafts implements DraftService {
        final List<DraftMark> marks = new ArrayList<>();
        final List<Edit> edits = new ArrayList<>();
        final List<CompletableFuture<Result<DraftHead>>> responses = new ArrayList<>();
        int discardCalls;
        DraftMark discardThrough;

        @Override
        public CompletionStage<Result<Batch<DraftHead>>> list(Window window, AssetId asset) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Optional<org.panelweft.api.Draft>>> read(Query query,
                                                                              DraftId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<DraftHead>> put(Session session, DraftMark mark, Edit edit) {
            marks.add(mark);
            edits.add(edit);
            var response = new CompletableFuture<Result<DraftHead>>();
            responses.add(response);
            return response;
        }

        @Override
        public CompletionStage<Result<Unit>> discard(Session session, DraftMark through) {
            discardCalls++;
            discardThrough = through;
            return CompletableFuture.completedFuture(PageResults.ok(Unit.DONE));
        }
    }
}

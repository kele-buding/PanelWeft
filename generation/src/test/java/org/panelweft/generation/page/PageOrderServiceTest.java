package org.panelweft.generation.page;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.junit.jupiter.api.Test;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetId;
import org.panelweft.api.Batch;
import org.panelweft.api.Code;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Kind;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.Order;
import org.panelweft.api.OrderKind;
import org.panelweft.api.PageOrder;
import org.panelweft.api.Problem;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Write;
import org.panelweft.api.Window;

import static org.junit.jupiter.api.Assertions.*;

class PageOrderServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-30T00:00:00Z");
    private static final Session SESSION = new Session(new ProjectId(UUID.randomUUID()),
            new SessionId(UUID.randomUUID()));

    @Test
    void moveStagesCompletePageOrderAndSubmitUsesTheSameDraftMark() {
        Fixture f = new Fixture();
        PageOrderEditing opened = await(f.service.open(SESSION)).value();
        assertFalse(opened.staged());
        assertEquals(f.order.members(), opened.members());
        assertEquals(f.order.members(), opened.local());
        assertEquals(0, opened.localSequence());

        PageOrderEditing moved = await(f.service.move(opened, 0, 2)).value();

        assertEquals(List.of(f.members.get(1), f.members.get(2), f.members.get(0)),
                moved.local());
        assertEquals(1, moved.localSequence());
        assertTrue(moved.staged());
        assertEquals(1, f.drafts.puts.size());
        DraftMark storedMark = f.drafts.puts.getFirst();
        assertEquals(moved.draftId(), storedMark.draft());
        assertEquals(1, storedMark.sequence());
        PageOrder stored = (PageOrder) f.drafts.edits.getFirst();
        assertEquals(5L, stored.revision());
        assertEquals(moved.local(), stored.members());

        OperationId operation = new OperationId(UUID.randomUUID());
        f.structure.receipts.add(PageResults.ok(receipt(operation, 6L)));
        PageOrderSubmission submission = await(f.service.submit(moved, operation)).value();

        assertEquals(6L, submission.editing().revision());
        assertEquals(moved.local(), submission.editing().members());
        assertEquals(moved.local(), submission.editing().local());
        assertFalse(submission.editing().staged());
        assertEquals(6L, submission.receipt().structureRevision());
        assertEquals(moved.localSequence(), moved.drafts().formalSequence());
        assertFalse(moved.drafts().dirty());
        Write write = f.structure.writes.getFirst();
        assertEquals(operation, write.id());
        assertEquals(moved.draftId(), write.submitted().draft());
        assertEquals(1, write.submitted().sequence());
        assertNull(write.confirmed());
        assertNull(write.step());
        assertEquals(stored, f.structure.pageOrders.getFirst());
        assertEquals(1, f.drafts.puts.size());
    }

    @Test
    void structureConflictKeepsLocalOrderAndReloadRequiresANewStagedMark() {
        Fixture f = new Fixture();
        PageOrderEditing editing = await(f.service.move(
                await(f.service.open(SESSION)).value(), 0, 1)).value();
        OperationId firstOperation = new OperationId(UUID.randomUUID());
        f.structure.receipts.add(check(Code.STRUCTURE_CONFLICT, "another page order won"));

        Result<PageOrderSubmission> conflict = await(f.service.submit(editing, firstOperation));

        assertEquals(Status.CHECK, conflict.status());
        assertEquals(Code.STRUCTURE_CONFLICT, conflict.problem().code());
        assertEquals(List.of(f.members.get(1), f.members.get(0), f.members.get(2)),
                editing.local());
        assertEquals(1, f.structure.writes.size());
        assertEquals(1, f.drafts.puts.size());
        assertEquals(0, editing.drafts().formalSequence());

        f.structure.orderResult = PageResults.ok(new Order(OrderKind.PAGES, 6L,
                List.of(f.members.get(2), f.members.get(0), f.members.get(1))));
        PageOrderEditing reloaded = await(f.service.reload(editing)).value();

        assertEquals(6L, reloaded.revision());
        assertEquals(f.structure.orderResult.value().members(), reloaded.members());
        assertEquals(editing.local(), reloaded.local());
        assertFalse(reloaded.staged());
        Result<PageOrderSubmission> beforeStage = await(f.service.submit(reloaded,
                new OperationId(UUID.randomUUID())));
        assertEquals(Status.FAILED, beforeStage.status());
        assertEquals(Code.STATE_CONFLICT, beforeStage.problem().code());
        assertEquals(1, f.structure.writes.size());

        PageOrderEditing restaged = await(f.service.reorder(reloaded, reloaded.local())).value();
        assertEquals(2, restaged.localSequence());
        assertTrue(restaged.staged());
        assertEquals(2, restaged.stagedSequence());
        OperationId secondOperation = new OperationId(UUID.randomUUID());
        f.structure.receipts.add(PageResults.ok(receipt(secondOperation, 7L)));

        PageOrderSubmission accepted = await(f.service.submit(restaged, secondOperation)).value();

        assertEquals(7L, accepted.editing().revision());
        assertEquals(6L, f.structure.pageOrders.getLast().revision());
        assertEquals(restaged.local(), f.structure.pageOrders.getLast().members());
        assertEquals(2, f.structure.writes.getLast().submitted().sequence());
        assertEquals(2, accepted.editing().localSequence());
    }

    @Test
    void restoreUsesTheSameDraftAndContinuesItsSequence() {
        Fixture f = new Fixture();
        PageOrderEditing editing = await(f.service.move(
                await(f.service.open(SESSION)).value(), 0, 2)).value();
        DraftId draftId = editing.draftId();

        PageOrderEditing restored = await(f.service.restore(SESSION, draftId)).value();

        assertEquals(draftId, restored.draftId());
        assertEquals(editing.local(), restored.local());
        assertEquals(5L, restored.revision());
        assertEquals(1, restored.localSequence());
        assertTrue(restored.staged());
        assertEquals(1, f.drafts.puts.size());

        PageOrderEditing second = await(f.service.move(restored, 1, 0)).value();

        assertEquals(2, second.localSequence());
        assertEquals(2, f.drafts.puts.getLast().sequence());
        assertEquals(draftId, f.drafts.puts.getLast().draft());
        assertEquals(second.local(), ((PageOrder) f.drafts.edits.getLast()).members());
    }

    @Test
    void reloadWithChangedMembersPreservesLocalAndDoesNotAutoMerge() {
        Fixture f = new Fixture();
        PageOrderEditing editing = await(f.service.move(
                await(f.service.open(SESSION)).value(), 0, 1)).value();
        AssetId newPage = new AssetId(UUID.randomUUID());
        f.structure.orderResult = PageResults.ok(new Order(OrderKind.PAGES, 8L,
                List.of(f.members.get(0), f.members.get(1), f.members.get(2), newPage)));

        PageOrderEditing reloaded = await(f.service.reload(editing)).value();

        assertEquals(8L, reloaded.revision());
        assertEquals(4, reloaded.members().size());
        assertEquals(editing.local(), reloaded.local());
        assertFalse(reloaded.staged());
        Result<PageOrderEditing> retry = await(f.service.reorder(reloaded, reloaded.local()));
        assertEquals(Status.CHECK, retry.status());
        assertEquals(Code.STRUCTURE_CONFLICT, retry.problem().code());
        assertEquals(1, f.drafts.puts.size());
        assertEquals(0, f.structure.writes.size());

        PageOrderEditing accepted = f.service.acceptCurrentOrder(reloaded).value();
        assertEquals(reloaded.members(), accepted.local());
        assertFalse(accepted.staged());
        assertEquals(1, accepted.localSequence());
        PageOrderEditing moved = await(f.service.move(accepted, 0, 3)).value();
        assertEquals(2, moved.localSequence());
        assertEquals(2, f.drafts.puts.size());
        OperationId next = new OperationId(UUID.randomUUID());
        f.structure.receipts.add(PageResults.ok(receipt(next, 9L)));
        PageOrderSubmission submitted = await(f.service.submit(moved, next)).value();
        assertEquals(9L, submitted.editing().revision());
        assertEquals(8L, f.structure.pageOrders.getLast().revision());
        assertEquals(moved.local(), f.structure.pageOrders.getLast().members());
    }

    @Test
    void incompleteDuplicateAndUnstagedSubmissionsNeverCallReorderPages() {
        Fixture f = new Fixture();
        PageOrderEditing opened = await(f.service.open(SESSION)).value();

        Result<PageOrderEditing> missing = await(f.service.reorder(opened,
                List.of(f.members.get(0), f.members.get(1))));
        Result<PageOrderEditing> duplicate = await(f.service.reorder(opened,
                List.of(f.members.get(0), f.members.get(0), f.members.get(2))));
        Result<PageOrderEditing> invalidMove = await(f.service.move(opened, -1, 1));
        Result<PageOrderSubmission> unstaged = await(f.service.submit(opened,
                new OperationId(UUID.randomUUID())));

        assertEquals(Status.CHECK, missing.status());
        assertEquals(Code.STRUCTURE_CONFLICT, missing.problem().code());
        assertEquals(Status.CHECK, duplicate.status());
        assertEquals(Code.STRUCTURE_CONFLICT, duplicate.problem().code());
        assertEquals(Status.FAILED, invalidMove.status());
        assertEquals(Code.INVALID_ARGUMENT, invalidMove.problem().code());
        assertEquals(Status.FAILED, unstaged.status());
        assertEquals(Code.STATE_CONFLICT, unstaged.problem().code());
        assertTrue(f.drafts.puts.isEmpty());
        assertTrue(f.structure.writes.isEmpty());
    }

    @Test
    void unknownOrMismatchedReceiptDoesNotAdvanceRevisionOrFormalSequence() {
        Fixture f = new Fixture();
        PageOrderEditing editing = await(f.service.move(
                await(f.service.open(SESSION)).value(), 0, 1)).value();
        OperationId lostOperation = new OperationId(UUID.randomUUID());
        f.structure.receipts.add(PageResults.unknown("reorder response lost"));

        Result<PageOrderSubmission> lost = await(f.service.submit(editing, lostOperation));

        assertEquals(Status.UNKNOWN, lost.status());
        assertEquals(5L, editing.revision());
        assertEquals(0, editing.drafts().formalSequence());
        assertEquals(1, editing.localSequence());
        assertTrue(editing.staged());

        OperationId secondOperation = new OperationId(UUID.randomUUID());
        Result<PageOrderSubmission> wrongKey = await(f.service.submit(editing, secondOperation));

        assertEquals(Status.UNKNOWN, wrongKey.status());
        assertEquals(5L, editing.revision());
        assertEquals(0, editing.drafts().formalSequence());
        assertEquals(1, f.structure.writes.size());

        var replies = new ArrayDeque<Result<Lookup>>();
        var key = new OpKey(SESSION.project(), Action.ORDER_PAGES, lostOperation);
        replies.add(PageResults.ok(new Lookup(new OpKey(SESSION.project(), Action.ORDER_PAGES, secondOperation),
                PageResults.ok(receipt(secondOperation, 6L)))));
        replies.add(PageResults.failed(Code.PERSISTENCE_ERROR, "receipt unavailable"));
        replies.add(PageResults.ok(new Lookup(key, PageResults.ok(receipt(lostOperation, 6L)))));
        var commands = (AssetCommandService) Proxy.newProxyInstance(AssetCommandService.class.getClassLoader(),
                new Class<?>[]{AssetCommandService.class}, (self, method, args) -> {
                    assertEquals("receipt", method.getName());
                    assertEquals(key, args[1]);
                    return CompletableFuture.completedFuture(replies.removeFirst());
                });
        assertEquals(Status.UNKNOWN, await(f.service.reconcile(editing, secondOperation, commands)).status());
        assertEquals(Status.UNKNOWN, await(f.service.reconcile(editing, lostOperation, commands)).status());
        assertEquals(Status.UNKNOWN, await(f.service.reconcile(editing, lostOperation, commands)).status());
        assertEquals(0, editing.drafts().formalSequence());
        var success = await(f.service.reconcile(editing, lostOperation, commands));
        assertEquals(Status.OK, success.status());
        assertEquals(6L, success.value().editing().revision());
        assertEquals(1, editing.drafts().formalSequence());
        assertEquals(1, f.structure.writes.size());
    }

    @Test
    void openPropagatesOrderFailureAndRejectsANonPageOrderKind() {
        Fixture f = new Fixture();
        f.structure.orderResult = PageResults.failed(Code.PERSISTENCE_ERROR, "order unavailable");

        Result<PageOrderEditing> failed = await(f.service.open(SESSION));
        assertEquals(Status.FAILED, failed.status());
        assertEquals(Code.PERSISTENCE_ERROR, failed.problem().code());

        f.structure.orderResult = PageResults.ok(new Order(OrderKind.SHOTS, 1L, List.of()));
        Result<PageOrderEditing> wrongKind = await(f.service.open(SESSION));
        assertEquals(Status.FAILED, wrongKind.status());
        assertEquals(Code.PERSISTENCE_ERROR, wrongKind.problem().code());
    }

    @Test
    void restoreOfAnUnknownDraftIsRejectedWithoutReadingStructure() {
        Fixture f = new Fixture();

        Result<PageOrderEditing> missing = await(f.service.restore(SESSION,
                new DraftId(UUID.randomUUID())));

        assertEquals(Status.FAILED, missing.status());
        assertEquals(Code.INVALID_ARGUMENT, missing.problem().code());
        assertEquals(0, f.structure.orderCalls);
    }

    @Test
    void reorderExceptionIsUnknownAndRetryingTheSameOperationCanComplete() {
        Fixture f = new Fixture();
        PageOrderEditing editing = await(f.service.move(
                await(f.service.open(SESSION)).value(), 0, 1)).value();
        OperationId operation = new OperationId(UUID.randomUUID());
        f.structure.throwOnReorder = true;

        Result<PageOrderSubmission> lost = await(f.service.submit(editing, operation));

        assertEquals(Status.UNKNOWN, lost.status());
        assertEquals(5L, editing.revision());
        assertEquals(0, editing.drafts().formalSequence());
        assertTrue(editing.staged());
        f.structure.throwOnReorder = false;
        assertEquals(Status.UNKNOWN, await(f.service.submit(editing, operation)).status());
        assertEquals(Status.UNKNOWN, await(f.service.submit(editing, new OperationId(UUID.randomUUID()))).status());
        assertEquals(1, f.structure.writes.size());
        var key = new OpKey(SESSION.project(), Action.ORDER_PAGES, operation);
        var commands = (AssetCommandService) Proxy.newProxyInstance(AssetCommandService.class.getClassLoader(),
                new Class<?>[]{AssetCommandService.class}, (self, method, args) -> {
                    assertEquals("receipt", method.getName());
                    assertEquals(key, args[1]);
                    return CompletableFuture.completedFuture(PageResults.ok(
                            new Lookup(key, PageResults.ok(receipt(operation, 6L)))));
                });
        Result<PageOrderSubmission> retried = await(f.service.reconcile(editing, operation, commands));
        assertEquals(1, f.structure.writes.size());

        assertEquals(Status.OK, retried.status());
        assertEquals(6L, retried.value().receipt().structureRevision());
        assertEquals(operation, f.structure.writes.getLast().id());
        assertEquals(1, f.structure.writes.getLast().submitted().sequence());
    }

    @Test
    void successRequiresANewStageBeforeAnotherOrderSubmission() {
        Fixture f = new Fixture();
        PageOrderEditing editing = await(f.service.move(
                await(f.service.open(SESSION)).value(), 0, 1)).value();
        OperationId first = new OperationId(UUID.randomUUID());
        f.structure.receipts.add(PageResults.ok(receipt(first, 6L)));
        PageOrderSubmission submitted = await(f.service.submit(editing, first)).value();
        PageOrderEditing next = submitted.editing();

        assertFalse(next.staged());
        assertFalse(next.drafts().dirty());
        Result<PageOrderSubmission> again = await(f.service.submit(next,
                new OperationId(UUID.randomUUID())));
        assertEquals(Status.FAILED, again.status());
        assertEquals(Code.STATE_CONFLICT, again.problem().code());
        assertEquals(1, f.structure.writes.size());

        PageOrderEditing restaged = await(f.service.move(next, 0, 1)).value();
        assertEquals(2, restaged.stagedSequence());
        assertEquals(2, f.drafts.puts.size());
        OperationId second = new OperationId(UUID.randomUUID());
        f.structure.receipts.add(PageResults.ok(receipt(second, 7L)));
        PageOrderSubmission accepted = await(f.service.submit(restaged, second)).value();
        assertEquals(7L, accepted.editing().revision());
        assertEquals(2, f.structure.writes.size());
    }

    @Test
    void alreadySubmittedSnapshotCannotBeWrittenAgainUnderAnotherKey() {
        Fixture f = new Fixture();
        var moved = await(f.service.move(await(f.service.open(SESSION)).value(), 0, 1)).value();
        var op = new OperationId(UUID.randomUUID());
        f.structure.receipts.add(PageResults.ok(receipt(op, 6L)));
        assertEquals(Status.OK, await(f.service.submit(moved, op)).status());
        var repeated = await(f.service.submit(moved, new OperationId(UUID.randomUUID())));
        assertEquals(Code.STATE_CONFLICT, repeated.problem().code());
        assertEquals(1, f.structure.writes.size());
    }

    @Test
    void latestDraftFindsThePageOrderByIdAndReturnsEmptyWhenNoDraftExists() {
        Fixture f = new Fixture();
        Result<Optional<DraftHead>> none = await(f.service.latestPageOrderDraft(SESSION));
        assertEquals(Status.OK, none.status());
        assertTrue(none.value().isEmpty());

        PageOrderEditing editing = await(f.service.move(
                await(f.service.open(SESSION)).value(), 0, 1)).value();
        Result<Optional<DraftHead>> latest = await(f.service.latestPageOrderDraft(SESSION));

        assertEquals(Status.OK, latest.status());
        assertTrue(latest.value().isPresent());
        assertEquals(editing.draftId(), latest.value().get().id());
        assertEquals(1, latest.value().get().sequence());
    }

    private static Receipt receipt(OperationId operation, long structureRevision) {
        return new Receipt(new OpKey(SESSION.project(), Action.ORDER_PAGES, operation), NOW,
                List.of(), structureRevision, List.of(), 0, true, UUID.randomUUID());
    }

    private static <T> Result<T> check(Code code, String message) {
        return new Result<>(Status.CHECK, null, new Problem(code, message, null,
                UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private static final class Fixture {
        final List<AssetId> members = List.of(new AssetId(UUID.randomUUID()),
                new AssetId(UUID.randomUUID()), new AssetId(UUID.randomUUID()));
        final Order order = new Order(OrderKind.PAGES, 5L, members);
        final StructureStub structure = new StructureStub(order);
        final DraftStub drafts = new DraftStub();
        final PageOrderService service = new PageOrderService(structure.proxy, drafts.proxy);
    }

    private static final class StructureStub {
        Result<Order> orderResult;
        final Deque<Result<Receipt>> receipts = new ArrayDeque<>();
        final List<Write> writes = new ArrayList<>();
        final List<PageOrder> pageOrders = new ArrayList<>();
        final StructureService proxy;
        int orderCalls;
        boolean throwOnReorder;

        StructureStub(Order initial) {
            this.orderResult = PageResults.ok(initial);
            this.proxy = (StructureService) Proxy.newProxyInstance(
                    StructureService.class.getClassLoader(),
                    new Class<?>[]{StructureService.class}, (self, method, args) -> {
                        if (method.getName().equals("order")) {
                            orderCalls++;
                            return CompletableFuture.completedFuture(orderResult);
                        }
                        if (method.getName().equals("reorderPages")) {
                            writes.add((Write) args[0]);
                            pageOrders.add((PageOrder) args[1]);
                            if (throwOnReorder) {
                                throw new IllegalStateException("injected reorder failure");
                            }
                            if (receipts.isEmpty()) {
                                throw new IllegalStateException("no scripted reorder receipt");
                            }
                            return CompletableFuture.completedFuture(receipts.removeFirst());
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
        }
    }

    private static final class DraftStub {
        final Map<DraftId, Draft> saved = new HashMap<>();
        final List<DraftMark> puts = new ArrayList<>();
        final List<Edit> edits = new ArrayList<>();
        final DraftService proxy = (DraftService) Proxy.newProxyInstance(
                DraftService.class.getClassLoader(), new Class<?>[]{DraftService.class},
                (self, method, args) -> {
                    if (method.getName().equals("put")) {
                        DraftMark mark = (DraftMark) args[1];
                        Edit edit = (Edit) args[2];
                        if (saved.containsKey(mark.draft())
                                && saved.get(mark.draft()).head().sequence() >= mark.sequence()) {
                            throw new IllegalStateException("sequence must increase");
                        }
                        puts.add(mark);
                        edits.add(edit);
                        DraftHead head = new DraftHead(mark.draft(), mark.sequence(), Kind.PAGE,
                                null, NOW);
                        Draft draft = new Draft(head, edit);
                        saved.put(mark.draft(), draft);
                        return CompletableFuture.completedFuture(PageResults.ok(head));
                    }
                    if (method.getName().equals("read")) {
                        DraftId id = (DraftId) args[1];
                        return CompletableFuture.completedFuture(PageResults.ok(
                                Optional.ofNullable(saved.get(id))));
                    }
                    if (method.getName().equals("list")) {
                        Window window = (Window) args[0];
                        List<DraftHead> heads = saved.values().stream()
                                .map(Draft::head).toList();
                        return CompletableFuture.completedFuture(PageResults.ok(
                                new Batch<>(window.query(), heads, null, 0L)));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}

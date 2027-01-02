package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.core.Results;
import org.panelweft.generation.page.*;
import org.panelweft.ui.ReceiptDelivery;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.core.Results.ok;
import static org.panelweft.generation.page.PageLayoutModel.stacked;

/** Exercise the real operation log, page versions, draft floor and acknowledgements across sessions. */
class PagePendingIntegrationTest {
    @TempDir Path root;
    private ProjectRuntime runtime;
    private Session session;
    private Faults faults;

    @BeforeEach void create() {
        runtime = ProjectRuntime.production(root.resolve("索引"));
        var project = new CreateProject(new ProjectId(randomUUID()), operation(), root.resolve("分镜"), "分镜", null);
        value(runtime.create(project));
        value(runtime.acknowledge(Optional.empty(), new OpKey(project.id(), Action.CREATE_PROJECT,
                project.operation()), Status.OK));
        open();
    }

    private void open() {
        session = value(runtime.open(null, null, root.resolve("分镜"))).session();
        await(runtime.scan());
        faults = new Faults(runtime);
        faults.loseReply = true;
    }

    private void restart() {
        Session old = session;
        value(runtime.close(old));
        runtime.close();
        runtime = ProjectRuntime.production(root.resolve("索引"));
        open();
        assertNotEquals(old, session);
        assertEquals(old.project(), session.project());
        assertEquals(Code.SESSION_INVALID, await(runtime.pending(Optional.of(old))).problem().code());
    }

    @AfterEach void stop() { runtime.close(); }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(15, TimeUnit.SECONDS).join();
    }

    private static <T> T value(CompletionStage<Result<T>> stage) {
        Result<T> result = await(stage);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private OperationId operation() { return new OperationId(randomUUID()); }
    private Query query() { return new Query(session, randomUUID()); }
    private Detail detail(Ref ref) { return value(runtime.queries().detail(query(), ref)); }
    private Order order() { return value(runtime.structures().order(query(), OrderKind.PAGES)); }
    private List<PendingOperation> pending() { return value(runtime.pending(Optional.of(session))); }
    private Optional<Draft> read(DraftId id) { return value(runtime.drafts().read(query(), id)); }

    private Ref seed(CompletionStage<Result<Receipt>> saved) {
        Receipt receipt = value(saved);
        value(runtime.acknowledge(Optional.of(session), receipt.key(), Status.OK));
        return receipt.versions().getFirst().saved();
    }

    private Ref frame(String name, int rgb) throws Exception {
        var image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, rgb);
        Path path = root.resolve(name + ".png");
        assertTrue(ImageIO.write(image, "png", path.toFile()));
        var ready = value(runtime.resources().prepare(session, path));
        return seed(runtime.commands().importImage(new Write(session, operation(), null, null, null),
                new ImportImage(randomUUID(), Kind.FRAME, ready.image().id(), ready.preparation(),
                        name, null, null, true)));
    }

    private Ref page(String name, Ref frame) {
        var mark = new DraftMark(new DraftId(randomUUID()), 1);
        var page = new PageEdit(null, name, stacked(frame, frame), order().revision(), null, null, null, null);
        return seed(runtime.commands().savePage(new Write(session, operation(), null, mark, null), page));
    }

    private PendingOperation recorded(OpKey expected, DraftMark mark, Status status) {
        assertEquals(1, faults.writes);
        assertEquals(expected, faults.key);
        assertEquals(mark, faults.submitted);
        var list = pending();
        assertEquals(1, list.size());
        var record = list.getFirst();
        assertEquals(expected, record.key());
        assertEquals(mark, record.submitted());
        assertEquals(status, record.status());
        return record;
    }

    private ReceiptDelivery delivery(OpKey key, ProjectService projects) {
        var scope = Optional.of(session);
        return new ReceiptDelivery(scope, key, projects, faults, Runnable::run, () -> scope.equals(runtime.session()));
    }

    /** Recreate the workbench's delivery from the new session and Core's pending record alone. */
    private Receipt recover(PendingOperation original) {
        // An earlier lookup completes only after the new session has displayed and acknowledged the result.
        var oldReply = await(runtime.commands().receipt(query(), original.key()));
        var gate = new CompletableFuture<Result<Lookup>>();
        faults.lookup = gate;
        var old = delivery(original.key(), runtime.projects());
        var inFlight = old.lookup();
        assertSame(inFlight, old.lookup());
        assertFalse(inFlight.toCompletableFuture().isDone());
        restart();
        var records = pending();
        assertEquals(List.of(original), records);
        var key = records.getFirst().key();
        var acknowledgements = new AtomicInteger();
        var projects = (ProjectService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ProjectService.class}, (proxy, method, args) -> {
                    assertEquals("acknowledge", method.getName());
                    assertEquals(Optional.of(session), args[0]);
                    assertEquals(key, args[1]);
                    assertEquals(Status.OK, args[2]);
                    if (acknowledgements.incrementAndGet() == 1) {
                        return CompletableFuture.completedFuture(Results.fail(Code.PERSISTENCE_ERROR));
                    }
                    return runtime.acknowledge(Optional.of(session), key, Status.OK);
                });
        var delivery = delivery(key, projects);
        var result = await(delivery.lookup()).orElseThrow();
        assertEquals(Status.OK, result.status());
        assertEquals(key, result.value().key());
        assertEquals(result, await(delivery.lookup()).orElseThrow());
        assertFalse(await(delivery.deliver(receipt -> assertEquals(result, receipt))));
        assertEquals(records, pending());
        assertTrue(await(delivery.deliver(receipt -> fail("同一回执重复应用"))));
        assertEquals(2, acknowledgements.get());
        assertTrue(pending().isEmpty());
        assertEquals(1, faults.lookups);
        assertEquals(key, faults.lastLookup);
        assertEquals(0, faults.writes);
        assertEquals(result, oldReply.value().outcome());
        gate.complete(oldReply);
        assertTrue(await(inFlight).isEmpty());
        assertFalse(await(old.deliver(ignored -> fail("旧会话重复应用了回执"))));
        return result.value();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void recoverOnlyTheOriginalSwapAndChangeJustTheTopSlot(boolean reopen) throws Exception {
        var original = frame("原图", 0x114477);
        var replacement = frame("新图", 0x774411);
        var page = page("双格", original);
        var swap = new Swap(page, detail(page).linkRevision(),
                List.of(new SlotChange(Position.TOP, original, replacement)), List.of(), null, "只换上格");
        var mark = new DraftMark(new DraftId(randomUUID()), 1);
        value(runtime.drafts().put(session, mark, swap));
        var service = new ReplacementService(runtime.queries(), runtime.dependencies(), faults);
        var editing = value(service.restore(session, runtime.drafts(), page, mark.draft()));
        var second = new ReplacementService(runtime.queries(), runtime.dependencies(), faults);
        var copy = value(second.restore(session, runtime.drafts(), page, mark.draft()));
        assertEquals(swap, editing.preview().swap());
        var id = operation();
        assertEquals(Status.UNKNOWN, await(service.commit(session, editing.drafts(), editing.preview(), id)).status());
        assertDiscardBlocked(copy.drafts());
        for (var retry : List.of(id, operation())) {
            assertEquals(Status.UNKNOWN,
                    await(service.commit(session, editing.drafts(), editing.preview(), retry)).status());
            assertEquals(Status.UNKNOWN, await(second.commit(session, copy.drafts(), copy.preview(), retry)).status());
        }
        assertEquals(0, editing.drafts().formalSequence());
        var record = recorded(new OpKey(session.project(), Action.REPLACE_SLOTS, id), mark, Status.OK);
        assertEquals(page.asset(), record.asset());

        faults.pendingLookup = true;
        for (int attempt = 0; attempt < 2; attempt++) {
            var result = await(service.reconcile(session, editing.drafts(), editing.preview(), id));
            assertEquals(Status.UNKNOWN, result.status());
            assertEquals(List.of(record), pending());
            assertEquals(0, editing.drafts().formalSequence());
        }
        faults.pendingLookup = false;
        var receipt = reopen ? recover(record)
                : value(service.reconcile(session, editing.drafts(), editing.preview(), id));
        var current = detail(page).info();
        assertEquals(record.key(), receipt.key());
        assertEquals(List.of(new Binding(mark.draft(), current.current(), 2)), receipt.versions());
        assertEquals(2, current.currentVersionNumber());
        assertEquals(stacked(original, original), detail(page).content());
        assertEquals(stacked(replacement, original), detail(current.current()).content());
        assertTrue(read(mark.draft()).isEmpty());
        assertEquals(reopen ? 0 : mark.sequence(), editing.drafts().formalSequence());
        assertEquals(0, copy.drafts().formalSequence());
        if (!reopen) {
            acknowledge(receipt);
            for (var retry : List.of(id, operation())) {
                assertEquals(Status.FAILED, await(second.commit(session, copy.drafts(), copy.preview(), retry)).status());
            }
            assertEquals(1, faults.writes);
        }
    }

    private void assertDiscardBlocked(PageDraftCoordinator drafts) {
        var result = await(drafts.discard(session));
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.STATE_CONFLICT, result.problem().code());
        assertFalse(drafts.discarded());
        assertTrue(drafts.dirty());
    }

    private PageOrderEditing moved(PageOrderService orders) throws Exception {
        var image = frame("原图", 0x224466);
        page("甲", image);
        page("乙", image);
        return value(orders.move(value(orders.open(session)), 0, 1));
    }

    private void acknowledge(Receipt receipt) {
        value(runtime.acknowledge(Optional.of(session), receipt.key(), Status.OK));
        assertTrue(pending().isEmpty());
        assertEquals(1, faults.writes);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void recoverOnlyTheOriginalReorderAndRetainNewerDraft(boolean reopen) throws Exception {
        var orders = new PageOrderService(faults, runtime.drafts());
        var editing = moved(orders);
        var mark = editing.drafts().submitMark();
        var second = new PageOrderService(faults, runtime.drafts());
        var copy = value(second.restore(session, mark.draft()));
        var id = operation();
        assertEquals(Status.UNKNOWN, await(orders.submit(editing, id)).status());
        assertDiscardBlocked(copy.drafts());
        for (var retry : List.of(id, operation())) {
            assertEquals(Status.UNKNOWN, await(orders.submit(editing, retry)).status());
            assertEquals(Status.UNKNOWN, await(second.submit(copy, retry)).status());
        }
        var record = recorded(new OpKey(session.project(), Action.ORDER_PAGES, id), mark, Status.OK);
        assertEquals(session.project().value(), record.subject());
        assertTrue(PendingPanel.BusinessRoute.owns(record.key().action()));
        var target = value(PendingPanel.BusinessRoute.resolve(session, record, null));
        assertEquals(EvidenceViews.at(org.panelweft.ui.View.PAGE, session, null), target);
        assertNull(await(RouteChecks.check(runtime, target)));
        assertEquals(List.of(record), pending());
        assertTrue(read(mark.draft()).isEmpty());
        var later = new PageOrder(editing.revision() + 1, editing.members());
        var newer = value(editing.drafts().store(session, later));
        assertEquals(mark.sequence() + 1, newer.sequence());

        var receipt = reopen ? recover(record) : value(orders.reconcile(editing, id, faults)).receipt();
        assertEquals(record.key(), receipt.key());
        assertTrue(receipt.changed());
        assertTrue(receipt.versions().isEmpty());
        assertEquals(editing.revision() + 1, receipt.structureRevision());
        assertEquals(new Order(OrderKind.PAGES, editing.revision() + 1, editing.local()), order());
        var draft = read(mark.draft()).orElseThrow();
        assertEquals(newer.sequence(), draft.head().sequence());
        assertEquals(later, draft.edit());
        assertEquals(reopen ? 0 : mark.sequence(), editing.drafts().formalSequence());
        assertTrue(editing.drafts().dirty());
        assertEquals(0, copy.drafts().formalSequence());
        if (!reopen) {
            acknowledge(receipt);
            for (var retry : List.of(id, operation())) {
                assertEquals(Status.FAILED, await(second.submit(copy, retry)).status());
            }
            assertEquals(1, faults.writes);
        }
    }

    @Test void lookupFailuresKeepOriginalOrderAndTerminalCheckAllowsExplicitRestaging() throws Exception {
        var orders = new PageOrderService(faults, runtime.drafts());
        var editing = moved(orders);
        var mark = editing.drafts().submitMark();
        var staged = read(mark.draft()).orElseThrow();
        page("丙", frame("另图", 0x338899)); // Real STRUCTURE_CONFLICT, with its reply lost.
        var changed = order();
        var id = operation();
        assertEquals(Status.UNKNOWN, await(orders.submit(editing, id)).status());
        var key = new OpKey(session.project(), Action.ORDER_PAGES, id);
        var record = recorded(key, mark, Status.CHECK);
        assertDiscardBlocked(editing.drafts());
        assertEquals(staged, read(mark.draft()).orElseThrow());
        var errors = List.of(CompletableFuture.completedFuture(ok(new Lookup(key, Results.fail(Code.PENDING)))),
                CompletableFuture.completedFuture(Results.<Lookup>fail(Code.PERSISTENCE_ERROR)),
                CompletableFuture.<Result<Lookup>>failedFuture(new IllegalStateException("查询中断")),
                CompletableFuture.completedFuture(Results.<Lookup>fail(Code.SESSION_INVALID)));
        for (var error : errors) {
            faults.lookup = error;
            assertEquals(Status.UNKNOWN, await(orders.reconcile(editing, id, faults)).status());
            assertEquals(Status.UNKNOWN, await(orders.submit(editing, operation())).status());
            assertEquals(List.of(record), pending());
            assertEquals(1, faults.writes);
            assertEquals(staged, read(mark.draft()).orElseThrow());
            assertTrue(editing.drafts().dirty());
            assertEquals(0, editing.drafts().formalSequence());
        }

        faults.lookup = null;
        var result = await(orders.reconcile(editing, id, faults));
        assertEquals(Status.CHECK, result.status());
        assertEquals(Code.STRUCTURE_CONFLICT, result.problem().code());
        value(runtime.acknowledge(Optional.of(session), key, Status.CHECK));
        assertTrue(pending().isEmpty());
        assertEquals(staged, read(mark.draft()).orElseThrow());
        assertEquals(changed, order());
        var current = orders.acceptCurrentOrder(value(orders.reload(editing))).value();
        var restaged = value(orders.move(current, 0, 1));
        assertEquals(1, faults.writes);
        faults.loseReply = false;
        var receipt = value(orders.submit(restaged, operation())).receipt();
        assertNotEquals(key, receipt.key());
        assertEquals(2, faults.writes);
        assertEquals(restaged.local(), order().members());
        assertEquals(changed.revision() + 1, order().revision());
    }

    /** Shared with PageWorkbenchProbe. Drop delivery only after the genuine Core write has completed. */
    static class Faults implements AssetCommandService, StructureService {
        private final AssetCommandService commands;
        private final StructureService structures;
        volatile boolean loseReply;
        volatile boolean pendingLookup;
        volatile CompletionStage<Result<Lookup>> lookup;
        volatile int writes;
        volatile int lookups;
        volatile DraftMark submitted;
        volatile OpKey key;
        volatile OpKey lastLookup;

        Faults(ProjectRuntime runtime) {
            commands = runtime.commands();
            structures = runtime.structures();
        }

        private synchronized void record(Write write, Action action) {
            submitted = write.submitted();
            key = new OpKey(write.session().project(), action, write.id());
            writes++;
        }

        private CompletionStage<Result<Receipt>> delivery(CompletionStage<Result<Receipt>> result) {
            if (!loseReply) return result;
            return result.thenApply(receipt -> { throw new IllegalStateException("丢失提交应答"); });
        }

        @Override public CompletionStage<Result<Receipt>> replaceSlots(Write write, Swap change) {
            record(write, Action.REPLACE_SLOTS);
            return delivery(commands.replaceSlots(write, change));
        }

        @Override public CompletionStage<Result<Receipt>> reorderPages(Write write, PageOrder order) {
            record(write, Action.ORDER_PAGES);
            return delivery(structures.reorderPages(write, order));
        }

        @Override public synchronized CompletionStage<Result<Lookup>> receipt(Query query, OpKey original) {
            lastLookup = original;
            lookups++;
            if (lookup != null) return lookup;
            if (pendingLookup) {
                return CompletableFuture.completedFuture(ok(new Lookup(original, Results.fail(Code.PENDING))));
            }
            return commands.receipt(query, original);
        }

        @Override public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) {
            return commands.save(write, edit);
        }
        @Override public CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) {
            return commands.importImage(write, image);
        }
        @Override public CompletionStage<Result<Receipt>> savePage(Write write, PageEdit page) {
            return commands.savePage(write, page);
        }
        @Override public CompletionStage<Result<List<ChapterEntry>>> chapters(Query query, Ref novel) {
            return structures.chapters(query, novel);
        }
        @Override public CompletionStage<Result<Receipt>> saveNovel(Write write, NovelEdit edit) {
            return structures.saveNovel(write, edit);
        }
        @Override public CompletionStage<Result<Order>> order(Query query, OrderKind kind) {
            return structures.order(query, kind);
        }
        @Override public CompletionStage<Result<Receipt>> saveShots(Write write, ShotOrder order) {
            return structures.saveShots(write, order);
        }
    }
}

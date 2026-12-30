package org.panelweft.generation.page;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.panelweft.api.Access;
import org.panelweft.api.Ability;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Binding;
import org.panelweft.api.Batch;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.ImageContent;
import org.panelweft.api.Kind;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.Order;
import org.panelweft.api.OrderKind;
import org.panelweft.api.Origin;
import org.panelweft.api.PageEdit;
import org.panelweft.api.PageLayout;
import org.panelweft.api.PageOrder;
import org.panelweft.api.Position;
import org.panelweft.api.Problem;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Summary;
import org.panelweft.api.Unit;
import org.panelweft.api.Window;
import org.panelweft.api.VersionId;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Write;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;

class PageEditServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");
    private static final Session SESSION = new Session(new ProjectId(UUID.randomUUID()),
            new SessionId(UUID.randomUUID()));

    @Test
    void newPageLoadsTheCurrentPagesOrderRevision() {
        var queries = new QueryStub();
        var structures = new StructureStub(new Order(OrderKind.PAGES, 5, List.of()));
        var commands = new CommandStub();
        var drafts = new DraftStub();
        var service = service(queries, structures, commands, drafts);

        var result = await(service.open(newLocation()));

        assertEquals(Status.OK, result.status());
        PageEditing editing = result.value();
        assertNull(editing.base());
        assertEquals(5L, editing.orderRevision());
        assertNull(editing.linkRevision());
        assertEquals("", editing.name());
        assertEquals(PageLayoutModel.single(null), editing.layout());
        assertEquals(0, editing.drafts().localSequence());
        assertFalse(editing.drafts().dirty());
        assertEquals(1, structures.orderCalls.get());
        assertEquals(0, commands.savePageCalls.get());
    }

    @Test
    void existingPageBindsExactPageVersionAndLinkRevision() {
        Ref page = pageRef();
        Ref frame = frameRef();
        PageLayout layout = PageLayoutModel.single(frame);
        var queries = new QueryStub();
        queries.details.put(page, PageResults.ok(pageDetail(page, layout, "车站夜色", 4)));
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), new CommandStub(), new DraftStub());

        var result = await(service.open(existingLocation(page, null)));

        assertEquals(Status.OK, result.status());
        PageEditing editing = result.value();
        assertEquals(page, editing.base());
        assertNull(editing.orderRevision());
        assertEquals(4L, editing.linkRevision());
        assertEquals("车站夜色", editing.name());
        assertEquals(layout, editing.layout());
    }

    @Test
    void resumingAPageDraftKeepsIdentitySequenceAndDirtyState() {
        Ref page = pageRef();
        Ref frame = frameRef();
        DraftId draftId = new DraftId(UUID.randomUUID());
        var head = new DraftHead(draftId, 3, Kind.PAGE, page, NOW);
        var edit = new PageEdit(page, "旧页名", PageLayoutModel.single(frame), null, null, 4L,
                null, null);
        var queries = new QueryStub();
        var drafts = new DraftStub();
        drafts.reads.put(draftId, PageResults.ok(Optional.of(new Draft(head, edit))));
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), new CommandStub(), drafts);

        var result = await(service.open(existingLocation(page, draftId)));

        assertEquals(Status.OK, result.status());
        PageEditing editing = result.value();
        assertEquals(draftId, editing.drafts().draftId());
        assertEquals(3, editing.drafts().localSequence());
        assertEquals(3, editing.drafts().savedSequence());
        assertEquals(0, editing.drafts().formalSequence());
        assertTrue(editing.drafts().dirty());
        assertEquals("旧页名", editing.name());
        assertEquals(4L, editing.linkRevision());
        var next = await(editing.drafts().store(SESSION, new PageOrder(5, List.of())));
        assertEquals(Status.OK, next.status());
        assertEquals(4, drafts.marks.getLast().sequence());
    }

    @Test
    void savingANewPageSendsOrderRevisionDraftMarkAndOnlyAdvancesAfterOk() {
        Ref frame = frameRef();
        var queries = new QueryStub();
        queries.details.put(frame, PageResults.ok(frameDetail(frame, Access.AVAILABLE, true)));
        var commands = new CommandStub();
        OperationId operation = new OperationId(UUID.randomUUID());
        commands.response = PageResults.ok(receipt(operation));
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5, List.of())),
                commands, new DraftStub());
        PageEditing opened = await(service.open(newLocation())).value();
        PageEditing editing = opened.withName(" 第一页 ").withLayout(
                PageLayoutModel.single(frame), null);
        var stored = await(editing.drafts().store(SESSION, new PageOrder(5, List.of())));
        assertEquals(Status.OK, stored.status());
        assertEquals(1, editing.drafts().localSequence());
        assertTrue(editing.drafts().dirty());

        var result = await(service.save(editing, operation, null));

        assertEquals(Status.OK, result.status());
        PageSaveOutcome outcome = result.value();
        assertEquals(1, outcome.submitted().sequence());
        assertEquals(editing.drafts().draftId(), outcome.submitted().draft());
        assertEquals(1, editing.drafts().formalSequence());
        assertFalse(editing.drafts().dirty());
        assertEquals(1, commands.savePageCalls.get());
        Write write = commands.lastWrite;
        assertEquals(SESSION, write.session());
        assertEquals(operation, write.id());
        assertEquals(outcome.submitted(), write.submitted());
        assertNull(write.confirmed());
        assertNull(write.step());
        PageEdit pageEdit = commands.lastPageEdit;
        assertNull(pageEdit.base());
        assertEquals("第一页", pageEdit.name());
        assertEquals(5L, pageEdit.orderRevision());
        assertNull(pageEdit.linkRevision());
        assertNull(pageEdit.keepFrom());
        assertEquals(PageLayoutModel.single(frame), pageEdit.layout());
    }

    @Test
    void savingAnExistingPageUsesBaseAndLinkRevision() {
        Ref page = pageRef();
        Ref frame = frameRef();
        PageLayout layout = PageLayoutModel.single(frame);
        var queries = new QueryStub();
        queries.details.put(page, PageResults.ok(pageDetail(page, layout, "车站夜色", 4)));
        queries.details.put(frame, PageResults.ok(frameDetail(frame, Access.AVAILABLE, true)));
        var commands = new CommandStub();
        OperationId operation = new OperationId(UUID.randomUUID());
        commands.response = PageResults.ok(receipt(operation));
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), commands, new DraftStub());
        PageEditing editing = await(service.open(existingLocation(page, null))).value();

        var result = await(service.save(editing, operation, null));

        assertEquals(Status.OK, result.status());
        PageEdit pageEdit = commands.lastPageEdit;
        assertEquals(page, pageEdit.base());
        assertNull(pageEdit.orderRevision());
        assertEquals(4L, pageEdit.linkRevision());
        assertEquals("车站夜色", pageEdit.name());
        assertEquals(layout, pageEdit.layout());
    }

    @Test
    void checkResultDoesNotAdvanceTheFormalDraftLowerBound() {
        Ref page = pageRef();
        Ref frame = frameRef();
        var queries = new QueryStub();
        queries.details.put(page, PageResults.ok(pageDetail(page,
                PageLayoutModel.single(frame), "车站夜色", 4)));
        queries.details.put(frame, PageResults.ok(frameDetail(frame, Access.AVAILABLE, true)));
        var commands = new CommandStub();
        OperationId operation = new OperationId(UUID.randomUUID());
        commands.response = new Result<>(Status.CHECK, null, new Problem(Code.VERSION_CONFLICT,
                "页面已变化", null, UUID.randomUUID(), List.of(), List.of(), List.of(),
                List.of(), null));
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), commands, new DraftStub());
        PageEditing editing = await(service.open(existingLocation(page, null))).value();
        assertEquals(Status.OK, await(editing.drafts().store(SESSION,
                new PageOrder(5, List.of()))).status());

        var result = await(service.save(editing, operation, null));

        assertEquals(Status.CHECK, result.status());
        assertEquals(Code.VERSION_CONFLICT, result.problem().code());
        assertEquals(0, editing.drafts().formalSequence());
        assertTrue(editing.drafts().dirty());
    }

    @Test
    void blankNameEmptySlotAndUnreadableFrameNeverReachSavePage() {
        Ref readable = frameRef();
        Ref broken = frameRef();
        var queries = new QueryStub();
        queries.details.put(readable, PageResults.ok(frameDetail(readable, Access.AVAILABLE, true)));
        queries.details.put(broken, PageResults.ok(frameDetail(broken, Access.MISSING, true)));
        var commands = new CommandStub();
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), commands, new DraftStub());
        PageEditing base = await(service.open(newLocation())).value();

        var blank = await(service.save(base.withLayout(
                PageLayoutModel.single(readable), null), new OperationId(UUID.randomUUID()), null));
        assertEquals(Status.FAILED, blank.status());
        assertEquals(Code.INVALID_ARGUMENT, blank.problem().code());

        var incomplete = await(service.save(base.withName("第一页").withLayout(
                PageLayoutModel.stacked(readable, null), null),
                new OperationId(UUID.randomUUID()), null));
        assertEquals(Status.FAILED, incomplete.status());
        assertEquals(Code.INVALID_ARGUMENT, incomplete.problem().code());

        var unreadable = await(service.save(base.withName("第一页").withLayout(
                PageLayoutModel.single(broken), null),
                new OperationId(UUID.randomUUID()), null));
        assertEquals(Status.FAILED, unreadable.status());
        assertEquals(Code.RESOURCE_UNREADABLE, unreadable.problem().code());
        assertEquals(0, commands.savePageCalls.get());
    }

    @Test
    void reopeningAnExistingPageResumesTheLatestPageDraftFromTheCoreList() {
        Ref page = pageRef();
        Ref frame = frameRef();
        DraftId olderId = new DraftId(UUID.randomUUID());
        DraftId newerId = new DraftId(UUID.randomUUID());
        DraftHead older = new DraftHead(olderId, 2, Kind.PAGE, page, NOW);
        DraftHead newer = new DraftHead(newerId, 5, Kind.PAGE, page, NOW.plusSeconds(10));
        var drafts = new DraftStub();
        drafts.listHeads.add(older);
        drafts.listHeads.add(newer);
        drafts.reads.put(newerId, PageResults.ok(Optional.of(new Draft(newer,
                new PageEdit(page, "恢复页", PageLayoutModel.single(frame), null, null, 4L,
                        null, null)))));
        var queries = new QueryStub();
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), new CommandStub(), drafts);

        var result = await(service.open(existingLocation(page, null)));

        assertEquals(Status.OK, result.status());
        PageEditing editing = result.value();
        assertEquals(newerId, editing.drafts().draftId());
        assertEquals(5, editing.drafts().localSequence());
        assertEquals("恢复页", editing.name());
        assertEquals(page, editing.base());
        assertEquals(4L, editing.linkRevision());
        assertTrue(editing.drafts().dirty());
        assertEquals(1, drafts.listCalls.get());
        assertEquals(0, queries.detailCalls.get());
    }

    @Test
    void aDraftListFailureBlocksOpeningInsteadOfCreatingANewDraft() {
        Ref page = pageRef();
        var drafts = new DraftStub();
        drafts.listResponse = PageResults.failed(Code.PERSISTENCE_ERROR, "draft list unavailable");
        var queries = new QueryStub();
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), new CommandStub(), drafts);

        var result = await(service.open(existingLocation(page, null)));

        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.PERSISTENCE_ERROR, result.problem().code());
        assertEquals(0, queries.detailCalls.get());
    }

    @Test
    void lostSaveResponseCanBeReconciledByOriginalKeyWithoutResubmitting() {
        var queries = new QueryStub();
        var commands = new CommandStub();
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), commands, new DraftStub());
        PageEditing editing = await(service.open(newLocation())).value()
                .withName("第一页");
        assertEquals(Status.OK, await(editing.drafts().store(SESSION,
                new PageOrder(5, List.of()))).status());
        DraftMark submitted = editing.drafts().submitMark();
        OperationId operation = new OperationId(UUID.randomUUID());
        OpKey key = new OpKey(SESSION.project(), Action.SAVE_PAGE, operation);
        commands.receiptResponse = PageResults.ok(new Lookup(key,
                PageResults.ok(receipt(operation))));

        var result = await(service.reconcileSaved(editing, operation, submitted));

        assertEquals(Status.OK, result.status());
        assertEquals(submitted, result.value().submitted());
        assertEquals(1, editing.drafts().formalSequence());
        assertFalse(editing.drafts().dirty());
        assertEquals(1, commands.receiptCalls.get());
        assertEquals(key, commands.lastReceiptKey);
        assertEquals(0, commands.savePageCalls.get());
    }

    @Test
    void reconciliationKeepsTheFormalDraftDirtyForUnknownOrFailedQueries() {
        var commands = new CommandStub();
        var service = service(new QueryStub(), new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), commands, new DraftStub());
        PageEditing editing = await(service.open(newLocation())).value().withName("第一页");
        assertEquals(Status.OK, await(editing.drafts().store(SESSION,
                new PageOrder(5, List.of()))).status());
        OperationId operation = new OperationId(UUID.randomUUID());
        OpKey key = new OpKey(SESSION.project(), Action.SAVE_PAGE, operation);
        commands.receiptResponse = PageResults.ok(new Lookup(key,
                PageResults.<Receipt>unknown("still pending")));

        var unknown = await(service.reconcileSaved(editing, operation,
                editing.drafts().submitMark()));

        assertEquals(Status.UNKNOWN, unknown.status());
        assertEquals(0, editing.drafts().formalSequence());
        assertTrue(editing.drafts().dirty());

        commands.receiptResponse = PageResults.<Lookup>failed(Code.PERSISTENCE_ERROR,
                "query failed");
        var failed = await(service.reconcileSaved(editing, operation,
                editing.drafts().submitMark()));

        assertEquals(Status.UNKNOWN, failed.status());
        assertEquals(0, editing.drafts().formalSequence());
        assertTrue(editing.drafts().dirty());
        assertEquals(2, commands.receiptCalls.get());
        assertEquals(0, commands.savePageCalls.get());
    }

    @Test
    void savedPageRebindsTheEditorToTheReturnedBinding() {
        Ref savedRef = pageRef();
        Ref frame = frameRef();
        PageLayout savedLayout = PageLayoutModel.single(frame);
        var queries = new QueryStub();
        queries.details.put(frame, PageResults.ok(frameDetail(frame, Access.AVAILABLE, true)));
        queries.details.put(savedRef,
                PageResults.ok(pageDetail(savedRef, savedLayout, "第一页", 9L)));
        var commands = new CommandStub();
        OperationId operation = new OperationId(UUID.randomUUID());
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), commands, new DraftStub());
        PageEditing opened = await(service.open(newLocation())).value();
        PageEditing editing = opened.withName("第一页").withLayout(savedLayout, null);
        commands.response = PageResults.ok(receipt(operation, savedRef,
                editing.drafts().draftId()));
        PageSaveOutcome saved = await(service.save(editing, operation, null)).value();

        var rebound = await(service.rebaseAfterSave(editing, saved));

        assertEquals(Status.OK, rebound.status());
        PageEditing next = rebound.value();
        assertEquals(savedRef, next.base());
        assertNull(next.orderRevision());
        assertEquals(9L, next.linkRevision());
        assertEquals("第一页", next.name());
        assertEquals(savedLayout, next.layout());
        assertEquals(editing.drafts().draftId(), next.drafts().draftId());
    }

    @Test
    void rebaseAfterSaveKeepsEditsMadeWhileSavingAndLeavesThemDirty() {
        Ref savedRef = pageRef();
        Ref frame = frameRef();
        PageLayout savedLayout = PageLayoutModel.single(frame);
        var queries = new QueryStub();
        queries.details.put(frame, PageResults.ok(frameDetail(frame, Access.AVAILABLE, true)));
        queries.details.put(savedRef,
                PageResults.ok(pageDetail(savedRef, savedLayout, "第一页", 9L)));
        var commands = new CommandStub();
        OperationId operation = new OperationId(UUID.randomUUID());
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), commands, new DraftStub());
        PageEditing opened = await(service.open(newLocation())).value();
        PageEditing savedSnapshot = opened.withName("第一页").withLayout(savedLayout, null);
        commands.response = PageResults.ok(receipt(operation, savedRef,
                savedSnapshot.drafts().draftId()));
        PageSaveOutcome saved = await(service.save(savedSnapshot, operation, null)).value();
        PageEditing current = savedSnapshot.withName("第二页").withLayout(
                PageLayoutModel.stacked(frame, frame), Position.BOTTOM);
        assertEquals(Status.OK, await(current.drafts().store(SESSION,
                new PageOrder(5, List.of()))).status());
        assertTrue(current.drafts().dirty());

        var rebound = await(service.rebaseAfterSave(current, saved));

        assertEquals(Status.OK, rebound.status());
        PageEditing next = rebound.value();
        assertEquals(savedRef, next.base());
        assertEquals(9L, next.linkRevision());
        assertEquals("第二页", next.name());
        assertEquals(PageLayoutModel.stacked(frame, frame), next.layout());
        assertEquals(Position.BOTTOM, next.keepFrom());
        assertTrue(next.drafts().dirty());
        assertEquals(1, next.drafts().localSequence());
        assertEquals(0, next.drafts().formalSequence());
    }

    private PageEditService service(QueryStub queries, StructureStub structures,
                                    CommandStub commands, DraftStub drafts) {
        return new PageEditService(queries.proxy, structures.proxy, commands.proxy, drafts.proxy);
    }

    private static Receipt receipt(OperationId operation) {
        return new Receipt(new OpKey(SESSION.project(), Action.SAVE_PAGE, operation), NOW,
                List.of(), 5L, List.of(), 1, true, UUID.randomUUID());
    }

    private static Receipt receipt(OperationId operation, Ref saved, DraftId draft) {
        return new Receipt(new OpKey(SESSION.project(), Action.SAVE_PAGE, operation), NOW,
                List.of(new Binding(draft, saved, 1L)), 5L, List.of(), 1, true,
                UUID.randomUUID());
    }

    private static Detail pageDetail(Ref page, PageLayout layout, String name, long linkRevision) {
        VersionInfo info = new VersionInfo(page, 1, page, 1, true, Origin.MANUAL, NOW,
                null, null, null, Access.AVAILABLE, new Ability(true, true, true));
        return new Detail(info, Kind.PAGE, name, layout, List.of(), List.of(), List.of(),
                null, linkRevision);
    }

    private static Detail frameDetail(Ref frame, Access access, boolean readable) {
        VersionInfo info = new VersionInfo(frame, 1, frame, 1, true, Origin.MANUAL, NOW,
                null, null, null, access, new Ability(readable, true, true));
        return new Detail(info, Kind.FRAME, "frame",
                new ImageContent(new ResourceId(UUID.randomUUID())), List.of(), List.of(),
                List.of(), null, 0);
    }

    private static Ref pageRef() {
        return new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
    }

    private static Ref frameRef() {
        return new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
    }

    private static Location newLocation() {
        return new Location(View.PAGE, SESSION, null, null, null, null, null, null, null,
                null, null, null);
    }

    private static Location existingLocation(Ref page, DraftId draft) {
        return new Location(View.PAGE, SESSION, page.asset(), page, null, draft, null, null,
                null, null, null, null);
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private static final class QueryStub {
        final Map<Ref, Result<Detail>> details = new HashMap<>();
        final AtomicInteger detailCalls = new AtomicInteger();
        final AssetQueryService proxy = (AssetQueryService) Proxy.newProxyInstance(
                AssetQueryService.class.getClassLoader(),
                new Class<?>[]{AssetQueryService.class}, (self, method, args) -> {
                    if (method.getName().equals("detail")) {
                        detailCalls.incrementAndGet();
                        return CompletableFuture.completedFuture(details.getOrDefault((Ref) args[1],
                                PageResults.failed(Code.VERSION_MISSING, "缺少页面测试数据")));
                    }
                    if (method.getName().equals("summary")) {
                        return CompletableFuture.completedFuture(
                                PageResults.failed(Code.VERSION_MISSING, "未配置摘要"));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class StructureStub {
        final AtomicInteger orderCalls = new AtomicInteger();
        final Order order;
        final StructureService proxy;

        StructureStub(Order order) {
            this.order = order;
            this.proxy = (StructureService) Proxy.newProxyInstance(
                    StructureService.class.getClassLoader(),
                    new Class<?>[]{StructureService.class}, (self, method, args) -> {
                        if (method.getName().equals("order")) {
                            orderCalls.incrementAndGet();
                            return CompletableFuture.completedFuture(PageResults.ok(order));
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
        }
    }

    private static final class CommandStub {
        final AtomicInteger savePageCalls = new AtomicInteger();
        final AtomicInteger receiptCalls = new AtomicInteger();
        volatile Write lastWrite;
        volatile PageEdit lastPageEdit;
        volatile OpKey lastReceiptKey;
        volatile Result<Receipt> response;
        volatile Result<Lookup> receiptResponse;
        final AssetCommandService proxy = (AssetCommandService) Proxy.newProxyInstance(
                AssetCommandService.class.getClassLoader(),
                new Class<?>[]{AssetCommandService.class}, (self, method, args) -> {
                    if (method.getName().equals("savePage")) {
                        savePageCalls.incrementAndGet();
                        lastWrite = (Write) args[0];
                        lastPageEdit = (PageEdit) args[1];
                        if (response == null) {
                            throw new IllegalStateException("no scripted savePage response");
                        }
                        return CompletableFuture.completedFuture(response);
                    }
                    if (method.getName().equals("receipt")) {
                        receiptCalls.incrementAndGet();
                        lastReceiptKey = (OpKey) args[1];
                        if (receiptResponse == null) {
                            throw new IllegalStateException("no scripted receipt response");
                        }
                        return CompletableFuture.completedFuture(receiptResponse);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class DraftStub {
        final Map<DraftId, Result<Optional<Draft>>> reads = new HashMap<>();
        final List<DraftMark> marks = new ArrayList<>();
        final List<DraftHead> listHeads = new ArrayList<>();
        final AtomicInteger listCalls = new AtomicInteger();
        volatile Result<Batch<DraftHead>> listResponse;
        final DraftService proxy = (DraftService) Proxy.newProxyInstance(
                DraftService.class.getClassLoader(),
                new Class<?>[]{DraftService.class}, (self, method, args) -> {
                    if (method.getName().equals("read")) {
                        return CompletableFuture.completedFuture(reads.getOrDefault((DraftId) args[1],
                                PageResults.ok(Optional.empty())));
                    }
                    if (method.getName().equals("put")) {
                        DraftMark mark = (DraftMark) args[1];
                        marks.add(mark);
                        return CompletableFuture.completedFuture(PageResults.ok(new DraftHead(
                                mark.draft(), mark.sequence(), Kind.PAGE, null, NOW)));
                    }
                    if (method.getName().equals("list")) {
                        listCalls.incrementAndGet();
                        if (listResponse != null) {
                            return CompletableFuture.completedFuture(listResponse);
                        }
                        Window window = (Window) args[0];
                        return CompletableFuture.completedFuture(PageResults.ok(
                                new Batch<>(window.query(), listHeads, null, 0L)));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}

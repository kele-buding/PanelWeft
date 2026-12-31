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
        queries.details.put(page, PageResults.ok(pageDetail(page, edit.layout(), "原页", 4)));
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
        var next = await(editing.drafts().store(SESSION, service.pageEdit(editing)));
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
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5, List.of())),
                commands, new DraftStub());
        PageEditing opened = await(service.open(newLocation())).value();
        PageEditing editing = opened.withName(" 第一页 ").withLayout(
                PageLayoutModel.single(frame), null);
        commands.response = PageResults.ok(receipt(operation, pageRef(), editing.drafts().draftId()));
        var stored = await(editing.drafts().store(SESSION, service.pageEdit(editing)));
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
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), commands, new DraftStub());
        PageEditing editing = await(service.open(currentLocation(page))).value();

        commands.response = PageResults.ok(receipt(operation, page, editing.drafts().draftId()));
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
        PageEditing editing = await(service.open(currentLocation(page))).value();
        assertEquals(Status.OK, await(editing.drafts().store(SESSION,
                service.pageEdit(editing))).status());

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
        queries.details.put(page, PageResults.ok(pageDetail(page, PageLayoutModel.single(frameRef()), "原页", 4)));
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), new CommandStub(), drafts);

        var result = await(service.open(currentLocation(page)));

        assertEquals(Status.OK, result.status());
        PageEditing editing = result.value();
        assertEquals(newerId, editing.drafts().draftId());
        assertEquals(5, editing.drafts().localSequence());
        assertEquals("恢复页", editing.name());
        assertEquals(page, editing.base());
        assertEquals(4L, editing.linkRevision());
        assertTrue(editing.drafts().dirty());
        assertEquals(1, drafts.listCalls.get());
        assertEquals(1, queries.detailCalls.get());
    }

    @Test
    void aDraftListFailureBlocksOpeningInsteadOfCreatingANewDraft() {
        Ref page = pageRef();
        var drafts = new DraftStub();
        drafts.listResponse = PageResults.failed(Code.PERSISTENCE_ERROR, "draft list unavailable");
        var queries = new QueryStub();
        queries.details.put(page, PageResults.ok(pageDetail(page, PageLayoutModel.single(frameRef()), "原页", 4)));
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), new CommandStub(), drafts);

        var result = await(service.open(currentLocation(page)));

        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.PERSISTENCE_ERROR, result.problem().code());
        assertEquals(0, queries.detailCalls.get());
    }

    @Test
    void lostSaveResponseCanBeReconciledByOriginalKeyWithoutResubmitting() {
        var queries = new QueryStub();
        var frame = frameRef();
        queries.details.put(frame, PageResults.ok(frameDetail(frame, Access.AVAILABLE, true)));
        var commands = new CommandStub();
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), commands, new DraftStub());
        var editing = await(service.open(newLocation())).value().withName("第一页")
                .withLayout(PageLayoutModel.single(frame), null);
        DraftMark submitted = editing.drafts().beginEdit();
        OperationId operation = new OperationId(UUID.randomUUID());
        OpKey key = new OpKey(SESSION.project(), Action.SAVE_PAGE, operation);
        commands.response = PageResults.unknown("响应丢失");
        assertEquals(Status.UNKNOWN, await(service.save(editing, operation, null)).status());
        commands.receiptResponse = PageResults.ok(new Lookup(key,
                PageResults.ok(receipt(operation, pageRef(), submitted.draft()))));
        var result = await(service.reconcileSaved(editing, operation, submitted));
        assertEquals(Status.OK, result.status());
        assertEquals(submitted, result.value().submitted());
        assertEquals(1, editing.drafts().formalSequence());
        assertFalse(editing.drafts().dirty());
        assertEquals(1, commands.receiptCalls.get());
        assertEquals(key, commands.lastReceiptKey);
        // Lost detail must not allow another creation, even if the original key was found.
        assertEquals(Status.FAILED, await(service.rebaseAfterSave(editing, result.value())).status());
        var next = editing.drafts().beginEdit();
        assertEquals(Status.FAILED, await(service.save(editing, new OperationId(UUID.randomUUID()), null)).status());
        assertEquals(Status.FAILED, await(service.reconcileSaved(editing, operation, next)).status());
        assertEquals(1, commands.savePageCalls.get());
    }

    @Test
    void reconciliationKeepsTheFormalDraftDirtyForUnknownOrFailedQueries() {
        var commands = new CommandStub();
        var queries = new QueryStub();
        var frame = frameRef();
        queries.details.put(frame, PageResults.ok(frameDetail(frame, Access.AVAILABLE, true)));
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5,
                List.of())), commands, new DraftStub());
        var editing = await(service.open(newLocation())).value().withName("第一页")
                .withLayout(PageLayoutModel.single(frame), null);
        var mark = editing.drafts().beginEdit();
        OperationId operation = new OperationId(UUID.randomUUID());
        OpKey key = new OpKey(SESSION.project(), Action.SAVE_PAGE, operation);
        commands.response = PageResults.unknown("响应丢失");
        assertEquals(Status.UNKNOWN, await(service.save(editing, operation, null)).status());
        commands.receiptResponse = PageResults.ok(new Lookup(key, PageResults.unknown("still pending")));
        assertEquals(Status.UNKNOWN, await(service.reconcileSaved(editing, operation, mark)).status());
        commands.receiptResponse = PageResults.failed(Code.PERSISTENCE_ERROR, "query failed");
        assertEquals(Status.UNKNOWN, await(service.reconcileSaved(editing, operation, mark)).status());
        commands.receiptResponse = PageResults.ok(new Lookup(key,
                PageResults.ok(receipt(operation, pageRef(), new DraftId(UUID.randomUUID())))));
        assertEquals(Status.UNKNOWN, await(service.reconcileSaved(editing, operation, mark)).status());
        assertEquals(0, editing.drafts().formalSequence());
        assertTrue(editing.drafts().dirty());
        assertEquals(3, commands.receiptCalls.get());
        assertEquals(1, commands.savePageCalls.get());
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
                service.pageEdit(current))).status());
        assertTrue(current.drafts().dirty());

        var rebound = await(service.rebaseAfterSave(current, saved));

        assertEquals(Status.OK, rebound.status());
        PageEditing next = rebound.value();
        assertEquals(savedRef, next.base());
        assertEquals(9L, next.linkRevision());
        assertEquals("第二页", next.name());
        assertEquals(PageLayoutModel.stacked(frame, frame), next.layout());
        assertNull(next.keepFrom());
        assertTrue(next.drafts().dirty());
        assertEquals(1, next.drafts().localSequence());
        assertEquals(0, next.drafts().formalSequence());
    }

    @Test
    void expansionAndNewPageUsePlacementOnlyAndDoNotSendKeepFrom() {
        var queries = new QueryStub();
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5, List.of())),
                new CommandStub(), new DraftStub());
        var frame = frameRef();
        var editing = await(service.open(newLocation())).value().withName("新页")
                .withLayout(PageLayoutModel.single(frame), null);
        for (var position : List.of(Position.TOP, Position.BOTTOM)) {
            var layout = PageLayoutModel.switchLayout(editing.layout(), org.panelweft.api.Layout.STACKED,
                    position, frameRef());
            var changed = editing.withLayout(layout, position);
            assertNull(service.pageEdit(changed).keepFrom());
            assertNull(changed.keepFrom());
        }
    }

    @Test
    void validationWriteReceiptAndBindingMayEachFinishAfterNewInput() {
        var frame = frameRef();
        var page = pageRef();
        var queries = new QueryStub();
        var frameRead = new CompletableFuture<Result<Detail>>();
        var pageRead = new CompletableFuture<Result<Detail>>();
        queries.delays.put(frame, frameRead);
        queries.delays.put(page, pageRead);
        var commands = new CommandStub();
        commands.saveDelay = new CompletableFuture<>();
        commands.lookupDelay = new CompletableFuture<>();
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5, List.of())),
                commands, new DraftStub());
        var initial = await(service.open(newLocation())).value().withName("八")
                .withLayout(PageLayoutModel.single(frame), null);
        for (int i = 0; i < 8; i++) initial.drafts().beginEdit();
        var mark = initial.drafts().submitMark();
        var op = new OperationId(UUID.randomUUID());
        var step = UUID.randomUUID();
        var saving = service.save(initial, op, step);
        assertFalse(saving.toCompletableFuture().isDone());
        var ninth = initial.withName("九");
        ninth.drafts().beginEdit();
        frameRead.complete(PageResults.ok(frameDetail(frame, Access.AVAILABLE, true)));
        assertEquals(new Write(SESSION, op, null, mark, step), commands.lastWrite);
        assertEquals("八", commands.lastPageEdit.name());
        assertFalse(saving.toCompletableFuture().isDone());
        var tenth = ninth.withLayout(PageLayoutModel.stacked(null, frame), Position.BOTTOM);
        tenth.drafts().beginEdit();
        commands.saveDelay.complete(PageResults.unknown("回复丢失"));
        assertEquals(Status.UNKNOWN, await(saving).status());
        var lookup = service.reconcileSaved(initial, op, mark);
        assertFalse(lookup.toCompletableFuture().isDone());
        var eleventh = tenth.withLayout(PageLayoutModel.stacked(frameRef(), frame), null);
        eleventh.drafts().beginEdit();
        var receipt = receipt(op, page, mark.draft());
        commands.lookupDelay.complete(PageResults.ok(new Lookup(receipt.key(), PageResults.ok(receipt))));
        var outcome = await(lookup).value();
        assertEquals(mark, outcome.submitted());
        assertEquals(8, eleventh.drafts().formalSequence());
        var binding = service.rebaseAfterSave(eleventh, outcome);
        assertFalse(binding.toCompletableFuture().isDone());
        var latest = eleventh.withName("十二");
        latest.drafts().beginEdit();
        pageRead.complete(PageResults.ok(pageDetail(page, initial.layout(), "八", 17)));
        var bound = await(binding).value();
        assertEquals(eleventh.layout(), bound.layout());
        assertEquals(page, bound.base());
        assertEquals(17L, bound.linkRevision());
        assertNull(bound.keepFrom());
        assertEquals(12, bound.drafts().localSequence());
        assertTrue(bound.drafts().dirty());
        assertEquals(1, commands.savePageCalls.get());
        assertEquals(1, commands.receiptCalls.get());
    }

    @Test
    void exactVersionCannotBeReplacedByCurrentDraftOrWritten() {
        var old = pageRef();
        var now = new Ref(old.asset(), new VersionId(UUID.randomUUID()));
        var draft = new DraftHead(new DraftId(UUID.randomUUID()), 9, Kind.PAGE, now, NOW);
        var drafts = new DraftStub();
        drafts.listHeads.add(draft);
        drafts.reads.put(draft.id(), PageResults.ok(Optional.of(new Draft(draft, new PageEdit(now,
                "三的草稿", PageLayoutModel.single(null), null, null, 0L, null, null)))));
        var original = PageLayoutModel.single(frameRef());
        var info = new VersionInfo(old, 1, now, 3, false, Origin.MANUAL, NOW,
                null, null, null, Access.AVAILABLE, new Ability(true, false, true));
        var queries = new QueryStub();
        queries.details.put(old, PageResults.ok(new Detail(info, Kind.PAGE, "一", original,
                List.of(), List.of(), List.of(), null, 0)));
        var commands = new CommandStub();
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5, List.of())),
                commands, drafts);
        var result = await(service.open(existingLocation(old, null)));
        var view = result.value();
        assertEquals(old, view.base());
        assertEquals("一", view.name());
        assertEquals(original, view.layout());
        assertEquals(0, drafts.listCalls.get());
        assertThrows(IllegalStateException.class, () -> view.withName("不允许"));
        assertThrows(IllegalStateException.class, () -> view.withLayout(original, null));
        assertThrows(IllegalStateException.class, () -> view.drafts().beginEdit());
        assertEquals(Status.FAILED, await(service.save(view, new OperationId(UUID.randomUUID()), null)).status());
        assertEquals(0, commands.savePageCalls.get());
        assertEquals(0, drafts.marks.size());
        queries.details.put(old, PageResults.ok(pageDetail(now, original, "三", 0)));
        assertEquals(Status.FAILED, await(service.open(existingLocation(old, null))).status());
    }

    @Test
    void reductionConfirmedWhileStackedCreationIsPendingAppliesOnlyToTheNewBasis() {
        var top = frameRef();
        var bottom = frameRef();
        var page = pageRef();
        var queries = new QueryStub();
        queries.details.put(top, PageResults.ok(frameDetail(top, Access.AVAILABLE, true)));
        queries.details.put(bottom, PageResults.ok(frameDetail(bottom, Access.AVAILABLE, true)));
        var stacked = PageLayoutModel.stacked(top, bottom);
        queries.details.put(page, PageResults.ok(pageDetail(page, stacked, "双格", 3L)));
        var commands = new CommandStub();
        commands.saveDelay = new CompletableFuture<>();
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 5, List.of())),
                commands, new DraftStub());
        var form = await(service.open(newLocation())).value().withName("双格").withLayout(stacked, null);
        var submitted = form.drafts().beginEdit();
        var key = new OperationId(UUID.randomUUID());
        var saving = service.save(form, key, null);
        assertFalse(saving.toCompletableFuture().isDone());
        var next = form.withLayout(PageLayoutModel.single(bottom), Position.BOTTOM).withName("仅下格");
        next.drafts().beginEdit();
        assertNull(service.pageEdit(next).keepFrom());
        commands.saveDelay.complete(PageResults.ok(receipt(key, page, submitted.draft())));
        var bound = await(service.rebaseAfterSave(next, await(saving).value())).value();
        assertEquals(Position.BOTTOM, service.pageEdit(bound).keepFrom());
        assertTrue(bound.preservesArtwork());
        var second = new OperationId(UUID.randomUUID());
        commands.saveDelay = null;
        commands.response = PageResults.ok(receipt(second, page, submitted.draft()));
        assertEquals(Status.OK, await(service.save(bound, second, null)).status());
        assertEquals(Position.BOTTOM, commands.lastPageEdit.keepFrom());
        assertEquals("仅下格", commands.lastPageEdit.name());
    }

    @Test
    void restoredZeroSequenceIsDirtyAndAnUnknownReadNeverRequiresAWriteReceipt() {
        var frame = frameRef();
        var drafts = new DraftStub();
        var id = new DraftId(UUID.randomUUID());
        var original = new PageEdit(null, "第一页", PageLayoutModel.single(frame), 1L, null, null, "笔记", null);
        drafts.reads.put(id, PageResults.ok(Optional.of(new Draft(
                new DraftHead(id, 0, Kind.PAGE, null, NOW), original))));
        var queries = new QueryStub();
        queries.details.put(frame, PageResults.unknown("查询未完成"));
        var commands = new CommandStub();
        var service = service(queries, new StructureStub(new Order(OrderKind.PAGES, 1, List.of())), commands, drafts);
        var target = new Location(View.PAGE, SESSION, null, null, null, id, null, null, null, null, null, null);
        var restored = await(service.open(target)).value();
        assertEquals(original, service.pageEdit(restored));
        assertEquals(0, restored.drafts().localSequence());
        assertTrue(restored.drafts().dirty());
        assertEquals(Status.FAILED, await(service.save(restored, new OperationId(UUID.randomUUID()), null)).status());
        assertEquals(0, commands.savePageCalls.get());
        assertNull(restored.drafts().lastAttempt());
    }

    @Test
    void openedPageDraftCannotBeStagedAsOrderOrUnderAnotherSession() {
        var drafts = new DraftStub();
        var service = service(new QueryStub(), new StructureStub(new Order(OrderKind.PAGES, 5, List.of())),
                new CommandStub(), drafts);
        var page = await(service.open(newLocation())).value().withName("新稿");
        var another = new Session(SESSION.project(), new SessionId(UUID.randomUUID()));
        var mark = page.drafts().beginEdit();
        assertEquals(Status.FAILED, await(page.drafts().store(another, mark, service.pageEdit(page))).status());
        assertEquals(Status.FAILED, await(page.drafts().store(SESSION, mark,
                new org.panelweft.api.PageOrder(5, List.of()))).status());
        assertTrue(drafts.marks.isEmpty());
        assertEquals(1, page.drafts().localSequence());
        assertEquals(Status.OK, await(page.drafts().store(SESSION, mark, service.pageEdit(page))).status());
    }

    private static <T> Result<T> orderChanged() {
        return new Result<>(Status.CHECK, null, new Problem(Code.STRUCTURE_CONFLICT, "页序已变化",
                null, UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }

    @Test
    void onlyAConfirmedNewPageSaveConflictAllowsOrderReview() {
        var frame = frameRef();
        var page = pageRef();
        var queries = new QueryStub();
        var commands = new CommandStub();
        var structures = new StructureStub(new Order(OrderKind.PAGES, 5, List.of()));
        var service = service(queries, structures, commands, new DraftStub());
        var form = await(service.open(newLocation())).value().withName("新页")
                .withLayout(PageLayoutModel.single(frame), null);
        var mark = form.drafts().beginEdit();
        queries.details.put(frame, orderChanged());
        assertEquals(Status.CHECK, await(service.save(form, new OperationId(UUID.randomUUID()), null)).status());
        assertEquals(Status.FAILED, await(service.reviewOrder(form)).status());
        assertEquals(0, commands.savePageCalls.get());

        queries.details.put(frame, PageResults.ok(frameDetail(frame, Access.AVAILABLE, true)));
        queries.details.put(page, PageResults.ok(pageDetail(page, form.layout(), "原页", 2)));
        var existing = await(service.open(currentLocation(page))).value();
        existing.drafts().beginEdit();
        commands.response = orderChanged();
        assertEquals(Status.CHECK, await(service.save(existing, new OperationId(UUID.randomUUID()), null)).status());
        assertEquals(Status.FAILED, await(service.reviewOrder(existing)).status());
        commands.response = PageResults.failed(Code.PERSISTENCE_ERROR, "保存失败");
        assertEquals(Status.FAILED, await(service.save(form, new OperationId(UUID.randomUUID()), null)).status());
        assertEquals(Status.FAILED, await(service.reviewOrder(form)).status());

        var operation = new OperationId(UUID.randomUUID());
        commands.response = PageResults.unknown("回执丢失");
        assertEquals(Status.UNKNOWN, await(service.save(form, operation, null)).status());
        assertEquals(Status.FAILED, await(service.reviewOrder(form)).status());
        assertEquals(Status.FAILED, await(service.save(form, new OperationId(UUID.randomUUID()), null)).status());
        assertEquals(1, structures.orderCalls.get());
        var key = new OpKey(SESSION.project(), Action.SAVE_PAGE, operation);
        commands.receiptResponse = PageResults.ok(new Lookup(key, orderChanged()));
        assertEquals(Status.CHECK, await(service.reconcileSaved(form, operation, mark)).status());
        assertEquals(Status.FAILED, await(service.save(form, new OperationId(UUID.randomUUID()), null)).status());
        structures.orderDelay = CompletableFuture.completedFuture(PageResults.ok(new Order(OrderKind.PAGES, 6,
                List.of(page.asset()))));
        assertEquals(Status.OK, await(service.reviewOrder(form)).status());
        assertEquals(3, commands.savePageCalls.get());
        assertEquals(mark, form.drafts().submitMark());
    }

    @Test
    void delayedOrderReviewUsesLatestEditsAndUndoRedoKeepTheConfirmedRevision() {
        var first = frameRef();
        var second = frameRef();
        var queries = new QueryStub();
        queries.details.put(first, PageResults.ok(frameDetail(first, Access.AVAILABLE, true)));
        queries.details.put(second, PageResults.ok(frameDetail(second, Access.AVAILABLE, true)));
        var drafts = new DraftStub();
        var commands = new CommandStub();
        commands.response = orderChanged();
        var structures = new StructureStub(new Order(OrderKind.PAGES, 5, List.of()));
        var service = service(queries, structures, commands, drafts);
        var original = await(service.open(newLocation())).value().withName("原稿")
                .withLayout(PageLayoutModel.stacked(first, second), null);
        var draft = original.drafts();
        var firstMark = draft.beginEdit();
        var latePut = drafts.putDelay = new CompletableFuture<>();
        var autosave = draft.store(SESSION, firstMark, service.pageEdit(original));
        drafts.putDelay = null;
        assertEquals(Status.CHECK, await(service.save(original, new OperationId(UUID.randomUUID()), null)).status());
        structures.orderDelay = new CompletableFuture<>();
        var reviewing = service.reviewOrder(original);
        assertFalse(reviewing.toCompletableFuture().isDone());
        var history = new PageEditHistory();
        history.remember(original);
        var latest = original.withName("改稿").withLayout(PageLayoutModel.single(second), Position.BOTTOM);
        draft.beginEdit();
        structures.orderDelay.complete(PageResults.ok(new Order(OrderKind.PAGES, 6, List.of(pageRef().asset()))));
        var review = await(reviewing).value();
        assertEquals(2, draft.localSequence());
        var confirmed = await(service.confirmOrder(latest, review)).value();
        assertEquals(6, confirmed.orderRevision());
        assertEquals(Position.BOTTOM, confirmed.reductionChoice());
        assertEquals(new DraftMark(firstMark.draft(), 3), drafts.marks.getLast());
        assertEquals(service.pageEdit(confirmed), drafts.lastEdit);
        latePut.complete(PageResults.ok(new DraftHead(firstMark.draft(), 1, Kind.PAGE, null, NOW)));
        assertEquals(Status.OK, await(autosave).status());
        assertEquals(3, draft.latestHead().sequence());
        assertEquals(1, commands.savePageCalls.get());
        var undone = history.undo(confirmed).orElseThrow();
        draft.beginEdit();
        assertEquals(6, undone.orderRevision());
        assertEquals(original.layout(), undone.layout());
        var redone = history.redo(undone).orElseThrow();
        draft.beginEdit();
        assertEquals(confirmed, redone);
        var operation = new OperationId(UUID.randomUUID());
        commands.response = PageResults.ok(receipt(operation, pageRef(), firstMark.draft()));
        assertEquals(Status.OK, await(service.save(redone, operation, null)).status());
        assertEquals(new PageEdit(null, "改稿", PageLayoutModel.single(second), 6L, null,
                null, null, null), commands.lastPageEdit);
    }

    @Test
    void failedOrAbandonedOrderReviewRetainsTheDraftAndCanBeRetried() {
        var frame = frameRef();
        var queries = new QueryStub();
        queries.details.put(frame, PageResults.ok(frameDetail(frame, Access.AVAILABLE, true)));
        var commands = new CommandStub();
        commands.response = orderChanged();
        var drafts = new DraftStub();
        var structures = new StructureStub(new Order(OrderKind.PAGES, 5, List.of()));
        var service = service(queries, structures, commands, drafts);
        var form = await(service.open(newLocation())).value().withName("新页")
                .withLayout(PageLayoutModel.single(frame), null);
        var draft = form.drafts();
        var original = await(draft.store(SESSION, service.pageEdit(form))).value();
        assertEquals(Status.CHECK, await(service.save(form, new OperationId(UUID.randomUUID()), null)).status());
        structures.orderDelay = CompletableFuture.failedFuture(new IllegalStateException("断开"));
        assertEquals(Code.PERSISTENCE_ERROR, await(service.reviewOrder(form)).problem().code());
        var order = PageResults.ok(new Order(OrderKind.PAGES, 6, List.of(pageRef().asset())));
        structures.orderDelay = CompletableFuture.completedFuture(order);
        var review = await(service.reviewOrder(form)).value();
        assertEquals(1, draft.localSequence());
        assertEquals(1, drafts.marks.size());

        drafts.putDelay = new CompletableFuture<>();
        var updating = service.confirmOrder(form, review);
        assertEquals(Status.FAILED, await(service.confirmOrder(form, review)).status());
        assertEquals(Status.FAILED, await(draft.store(SESSION, draft.submitMark(), service.pageEdit(form))).status());
        assertEquals(2, drafts.marks.size());
        var latest = form.withName("后续修改");
        draft.beginEdit();
        drafts.putDelay.complete(PageResults.failed(Code.PERSISTENCE_ERROR, "写入失败"));
        assertEquals(Code.PERSISTENCE_ERROR, await(updating).problem().code());
        assertEquals(5, latest.orderRevision());
        assertEquals(original, draft.latestHead());
        assertEquals(Status.FAILED, await(service.save(latest, new OperationId(UUID.randomUUID()), null)).status());
        drafts.putDelay = null;
        var retry = await(service.reviewOrder(latest)).value();
        structures.orderDelay = new CompletableFuture<>();
        var lateReview = service.reviewOrder(latest);
        var recovered = await(service.confirmOrder(latest, retry)).value();
        structures.orderDelay.complete(order);
        assertEquals(Code.STALE_QUERY, await(lateReview).problem().code());
        assertEquals("后续修改", recovered.name());
        assertEquals(6, recovered.orderRevision());
        assertEquals(4, draft.latestHead().sequence());
        assertEquals(1, commands.savePageCalls.get());
    }

    private PageEditService service(QueryStub queries, StructureStub structures,
                                    CommandStub commands, DraftStub drafts) {
        return new PageEditService(queries.proxy, structures.proxy, commands.proxy, drafts.proxy);
    }

    private static Location currentLocation(Ref page) {
        return new Location(View.PAGE, SESSION, page.asset(), null, null, null, null, null,
                null, null, null, null);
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
        final Map<Ref, CompletableFuture<Result<Detail>>> delays = new HashMap<>();
        final Map<Ref, Result<Detail>> details = new HashMap<>();
        final AtomicInteger detailCalls = new AtomicInteger();
        final AssetQueryService proxy = (AssetQueryService) Proxy.newProxyInstance(
                AssetQueryService.class.getClassLoader(),
                new Class<?>[]{AssetQueryService.class}, (self, method, args) -> {
                    if (method.getName().equals("detail")) {
                        detailCalls.incrementAndGet();
                        if (delays.containsKey(args[1])) return delays.get(args[1]);
                        return CompletableFuture.completedFuture(details.getOrDefault((Ref) args[1],
                                PageResults.failed(Code.VERSION_MISSING, "缺少页面测试数据")));
                    }
                    if (method.getName().equals("summary")) {
                        var original = details.values().stream().filter(r -> r.status() == Status.OK)
                                .map(Result::value).filter(d -> d.info().ref().asset().equals(args[1]))
                                .findFirst().orElseThrow();
                        var info = original.info();
                        return CompletableFuture.completedFuture(PageResults.ok(new Summary(
                                info.ref().asset(), original.kind(), original.name(), true, info.current(),
                                info.currentVersionNumber(), info.currentVersionNumber(), info.content(),
                                info.ability(), java.util.Set.of())));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class StructureStub {
        CompletableFuture<Result<Order>> orderDelay;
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
                            if (orderDelay != null) return orderDelay;
                            return CompletableFuture.completedFuture(PageResults.ok(order));
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
        }
    }

    private static final class CommandStub {
        final AtomicInteger savePageCalls = new AtomicInteger();
        final AtomicInteger receiptCalls = new AtomicInteger();
        CompletableFuture<Result<Receipt>> saveDelay;
        CompletableFuture<Result<Lookup>> lookupDelay;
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
                        if (saveDelay != null) return saveDelay;
                        if (response == null) {
                            throw new IllegalStateException("no scripted savePage response");
                        }
                        return CompletableFuture.completedFuture(response);
                    }
                    if (method.getName().equals("receipt")) {
                        receiptCalls.incrementAndGet();
                        lastReceiptKey = (OpKey) args[1];
                        if (lookupDelay != null) return lookupDelay;
                        if (receiptResponse == null) {
                            throw new IllegalStateException("no scripted receipt response");
                        }
                        return CompletableFuture.completedFuture(receiptResponse);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class DraftStub {
        CompletableFuture<Result<DraftHead>> putDelay;
        Edit lastEdit;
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
                        lastEdit = (Edit) args[2];
                        if (putDelay != null) return putDelay;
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

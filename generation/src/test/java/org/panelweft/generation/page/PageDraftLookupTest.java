package org.panelweft.generation.page;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;

class PageDraftLookupTest {
    private final Session session = new Session(new ProjectId(UUID.randomUUID()), new SessionId(UUID.randomUUID()));
    private final Ref page = ref();
    private final Ref frame = ref();
    private final Ref next = new Ref(frame.asset(), new VersionId(UUID.randomUUID()));
    private final PageLayout layout = PageLayoutModel.stacked(frame, frame);
    private final List<DraftHead> heads = new ArrayList<>();
    private final Map<DraftId, Draft> saved = new HashMap<>();
    private final List<Window> windows = new ArrayList<>();
    private final List<DraftId> reads = new ArrayList<>();
    private final List<Window> versions = new ArrayList<>();
    private final Ability available = new Ability(true, true, true);
    private final Issue issue = new Issue(UUID.randomUUID(), 3, IssueKind.CHANGED, IssueState.OPEN,
            page, frame, next, null, List.of("BOTTOM"), List.of());
    private Detail detail = detail(page, page, 7, layout);
    private List<Issue> issues = List.of(issue);
    private Code secondPageFailure;
    private boolean staleVersions;

    @Test
    void openingCurrentPageSkipsNewerSwapAndFindsLayoutOnTheNextBatch() {
        DraftHead first = put(page, swap(frame, List.of()));
        DraftHead second = put(page, edit());
        var editor = new PageEditService(queries, structures, commands, drafts);
        var result = await(editor.open(new Location(View.PAGE, session, page.asset(), null, null,
                null, null, null, null, null, null, null)));
        assertEquals(Status.OK, result.status());
        assertEquals(second.id(), result.value().drafts().draftId());
        assertEquals(second.sequence(), result.value().drafts().localSequence());
        assertEquals(List.of(first.id(), second.id()), reads);
        assertContinuation(windows, 1, 11L);
    }

    @Test
    void findsNewestPageOrderAfterOneHundredOthersWithoutReadingBoundPageBodies() {
        for (int i = 0; i < 100; i++) put(page, edit());
        DraftHead fresh = put(null, new PageEdit(null, "新草稿", layout, 7L, null, null, null, null));
        DraftHead order = put(null, new PageOrder(7, List.of(page.asset())));
        put(null, new PageOrder(5, List.of(page.asset())));
        var result = await(orders.latestPageOrderDraft(session));
        assertEquals(Status.OK, result.status());
        assertEquals(Optional.of(order), result.value());
        assertEquals(List.of(fresh.id(), order.id()), reads);
        assertContinuation(windows, 100, 11L);
    }

    @Test
    void laterPageErrorIsNotAnEmptyDraftList() {
        put(page, edit());
        put(null, new PageOrder(7, List.of(page.asset())));
        secondPageFailure = Code.PERSISTENCE_ERROR;
        var result = await(orders.latestPageOrderDraft(session));
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.PERSISTENCE_ERROR, result.problem().code());
    }

    @Test
    void changedDraftSequenceBetweenListAndReadInvalidatesDiscovery() {
        PageOrder order = new PageOrder(7, List.of(page.asset()));
        DraftHead listed = put(null, order);
        saved.put(listed.id(), new Draft(new DraftHead(listed.id(), 99, Kind.PAGE, null,
                listed.savedAt()), order));
        var result = await(orders.latestPageOrderDraft(session));
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.STALE_QUERY, result.problem().code());
    }

    @Test
    void repeatedFrameUsesOneRevisionAwareVersionSearchAndRetainsLastHistoricalRef() {
        var result = await(replacements.loadHints(session, page));
        assertEquals(Status.OK, result.status());
        var options = result.value().at(Position.TOP).orElseThrow().versions();
        assertEquals(101, options.size());
        assertEquals(frame, options.getLast().ref());
        assertEquals(options, result.value().at(Position.BOTTOM).orElseThrow().versions());
        assertContinuation(versions, 100, 32L);
        assertEquals(2, versions.size());
    }

    @Test
    void continuousVersionChangesStopAfterOneCompleteRetryWithoutPartialOptions() {
        staleVersions = true;
        var result = await(replacements.loadHints(session, page));
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.STALE_QUERY, result.problem().code());
        assertEquals(4, versions.size());
        assertNotEquals(versions.getFirst().query(), versions.get(2).query());
        assertEquals(0, versions.get(2).offset());
    }

    @Test
    void historicalPageCannotBeUsedForWritableSwapHints() {
        detail = detail(page, new Ref(page.asset(), new VersionId(UUID.randomUUID())), 7, layout);
        assertNotEquals(Status.OK, await(replacements.loadHints(session, page)).status());
        assertTrue(versions.isEmpty());
    }

    @Test
    void explicitRecoveryChecksSubtypeDraftIdentityAssetAndBase() {
        DraftHead pageHead = put(page, edit());
        DraftHead swapHead = put(page, swap(frame, List.of()));
        DraftHead order = put(null, new PageOrder(7, List.of(page.asset())));
        var query = new Query(session, UUID.randomUUID());
        assertEquals(Code.STATE_CONFLICT, await(orders.restore(session, pageHead.id())).problem().code());
        assertEquals(Code.STATE_CONFLICT, await(replacements.restore(session, drafts, page, order.id()))
                .problem().code());
        assertEquals(Code.STATE_CONFLICT, await(PageDraftLookup.read(drafts, query, swapHead.id(),
                page.asset(), PageEdit.class)).problem().code());
        assertEquals(Code.STATE_CONFLICT, await(PageDraftLookup.read(drafts, query, pageHead.id(),
                ref().asset(), PageEdit.class)).problem().code());
        saved.put(pageHead.id(), saved.get(swapHead.id()));
        assertEquals(Code.STATE_CONFLICT, await(PageDraftLookup.read(drafts, query, pageHead.id(),
                page.asset(), Swap.class)).problem().code());
        saved.put(pageHead.id(), new Draft(pageHead, new PageEdit(ref(), "错页", layout,
                null, null, 7L, null, null)));
        assertEquals(Code.STATE_CONFLICT, await(PageDraftLookup.read(drafts, query, pageHead.id(),
                page.asset(), PageEdit.class)).problem().code());
    }

    @Test
    void olderSwapRestoresOriginalMarkOnlyAfterCheckingFreshPageFramesAndIssue() {
        put(page, edit());
        var decision = new Decision(issue.id(), issue.revision(), page, frame, next, Choice.KEEP, "保留下格");
        var swap = swap(frame, List.of(decision));
        var head = put(page, swap);
        assertEquals(Optional.of(head), await(replacements.latestSwapDraft(session, drafts, page)).value());
        var recovered = await(replacements.restore(session, drafts, page, head.id())).value();
        assertEquals(swap, recovered.preview().swap());
        assertEquals(new DraftMark(head.id(), 8), recovered.preview().submitted());
        assertEquals(8, recovered.drafts().localSequence());
        assertTrue(recovered.drafts().dirty());
        detail = detail(page, page, 8, layout);
        assertConflict(head);
        detail = detail(page, page, 7, PageLayoutModel.stacked(next, frame));
        assertConflict(head);
        detail = detail(page, page, 7, layout);
        issues = List.of(new Issue(issue.id(), issue.revision(), IssueKind.CHANGED, IssueState.KEPT,
                page, frame, next, null, issue.positions(), List.of()));
        assertConflict(head);
        issues = List.of(new Issue(issue.id(), 4, IssueKind.CHANGED, IssueState.OPEN,
                page, frame, next, null, issue.positions(), List.of()));
        assertConflict(head);
        issues = List.of();
        assertConflict(head);
        assertEquals(swap, saved.get(head.id()).edit());
    }

    @Test
    void restoredSwapCannotBeStagedOrCommittedByAnotherSession() {
        var head = put(page, swap(frame, List.of()));
        var recovered = await(replacements.restore(session, drafts, page, head.id())).value();
        var other = new Session(session.project(), new SessionId(UUID.randomUUID()));
        var preview = recovered.preview();
        var attempted = await(replacements.preview(other, recovered.drafts(), preview.hints(),
                preview.swap().selected(), List.of(), null, null));
        assertEquals(Code.SESSION_INVALID, attempted.problem().code());
        var commit = await(replacements.commit(other, recovered.drafts(), preview,
                new OperationId(UUID.randomUUID())));
        assertEquals(Code.SESSION_INVALID, commit.problem().code());
        assertEquals(head.sequence(), recovered.drafts().localSequence());
        assertEquals(0L, recovered.drafts().formalSequence());
    }

    private void assertConflict(DraftHead head) {
        assertEquals(Code.STATE_CONFLICT, await(replacements.restore(session, drafts, page, head.id()))
                .problem().code());
    }

    @Test
    void searchRestartsAtFirstBatchAndDropsPreviousRevisionBeforeReturningFrame101() {
        var requests = new ArrayList<Window>();
        var fresh = new ArrayList<Summary>();
        for (int n = 0; n < 101; n++) {
            var frameRef = ref();
            fresh.add(new Summary(frameRef.asset(), Kind.FRAME, "画格" + n, true, frameRef, 1, 1,
                    Access.AVAILABLE, available, Set.of()));
        }
        var search = port(AssetQueryService.class, (method, args) -> {
            assertEquals("search", method);
            assertEquals(new Filter(Kind.FRAME, "画格", Purpose.LAYOUT, false), args[1]);
            Window w = (Window) args[0];
            requests.add(w);
            return switch (requests.size()) {
                case 1 -> PageResults.ok(new Batch<>(w.query(), List.of(fresh.getLast()), 1, 55L));
                case 2 -> PageResults.failed(Code.STALE_QUERY, "画格已更新");
                case 3 -> PageResults.ok(new Batch<>(w.query(), fresh.subList(0, 100), 100, 56L));
                case 4 -> PageResults.ok(new Batch<>(w.query(), List.of(fresh.getLast()), null, 56L));
                default -> throw new AssertionError("Unexpected extra read");
            };
        });
        assertEquals(fresh, await(FrameQueries.search(search, session, "画格")).value());
        assertContinuation(requests, 1, 55L);
        assertContinuation(requests.subList(2, 4), 100, 56L);
        assertNotEquals(requests.getFirst().query(), requests.get(2).query());
    }

    @Test
    void noUnboundedRetryOrWrongSessionResults() {
        var wrong = new Query(new Session(new ProjectId(UUID.randomUUID()), new SessionId(UUID.randomUUID())),
                UUID.randomUUID());
        var foreign = port(AssetQueryService.class, (method, args) ->
                PageResults.ok(new Batch<>(wrong, List.of(), null, 2)));
        assertEquals(Code.SESSION_INVALID, await(FrameQueries.search(foreign, session, null)).problem().code());
        var repeating = port(AssetQueryService.class, (method, args) -> {
            Window w = (Window) args[0];
            windows.add(w);
            return PageResults.ok(new Batch<>(w.query(), List.of(info(frame, 1, next, 2)), 1, 2));
        });
        assertEquals(Code.PERSISTENCE_ERROR, await(FrameQueries.versions(repeating, session, frame.asset()))
                .problem().code());
        assertEquals(2, windows.size());
    }

    private static void assertContinuation(List<Window> requests, int next, long revision) {
        Window first = requests.getFirst();
        Window follow = requests.get(1);
        assertNull(first.revision());
        assertEquals(0, first.offset());
        assertEquals(first.query(), follow.query());
        assertEquals(next, follow.offset());
        assertEquals(revision, follow.revision());
    }

    private PageEdit edit() {
        return new PageEdit(page, "草稿", layout, null, null, 7L, null, null);
    }

    private Swap swap(Ref original, List<Decision> decisions) {
        return new Swap(page, 7, List.of(new SlotChange(Position.TOP, original, next)), decisions, null, null);
    }

    private DraftHead put(Ref base, Edit edit) {
        DraftHead head = new DraftHead(new DraftId(UUID.randomUUID()), 8, Kind.PAGE, base,
                Instant.EPOCH.minusSeconds(heads.size()));
        heads.add(head);
        saved.put(head.id(), new Draft(head, edit));
        return head;
    }

    private final DraftService drafts = port(DraftService.class, (method, args) -> switch (method) {
        case "list" -> {
            Window w = (Window) args[0];
            windows.add(w);
            if (w.offset() != 0 && secondPageFailure != null) yield PageResults.failed(secondPageFailure, "分页失败");
            int end = Math.min(heads.size(), w.offset() + Math.min(w.limit(), heads.size() > 100 ? 100 : 1));
            yield PageResults.ok(new Batch<>(w.query(), heads.subList(w.offset(), end),
                    end < heads.size() ? end : null, 11));
        }
        case "read" -> {
            assertEquals(session, ((Query) args[0]).session());
            reads.add((DraftId) args[1]);
            yield PageResults.ok(Optional.ofNullable(saved.get((DraftId) args[1])));
        }
        default -> throw new AssertionError(method);
    });

    private final AssetQueryService queries = port(AssetQueryService.class, (method, args) -> switch (method) {
        case "detail" -> PageResults.ok(detail);
        case "summary" -> PageResults.ok(new Summary(page.asset(), Kind.PAGE, "页", true, page,
                1, 1, Access.AVAILABLE, available, Set.of()));
        case "versions" -> {
            Window w = (Window) args[0];
            assertEquals(Purpose.LAYOUT, args[2]);
            versions.add(w);
            if (w.offset() > 0 && staleVersions) yield PageResults.failed(Code.STALE_QUERY, "修订变化");
            List<VersionInfo> items = new ArrayList<>();
            for (int i = w.offset(); i < Math.min(101, w.limit() + w.offset()); i++) {
                Ref actual = i == 0 ? next : i == 100 ? frame : new Ref(frame.asset(), new VersionId(UUID.randomUUID()));
                items.add(info(actual, 101 - i, next, 101));
            }
            yield PageResults.ok(new Batch<>(w.query(), items, w.offset() == 0 ? 100 : null, 32));
        }
        default -> throw new AssertionError(method);
    });

    private final DependencyService dependencies = port(DependencyService.class, (method, args) -> {
        assertEquals("impacts", method);
        return PageResults.ok(new Batch<>(((Window) args[0]).query(), List.of(new Impact(page, issues)), null, 5));
    });
    private final StructureService structures = port(StructureService.class, (method, args) -> {
        assertEquals("order", method);
        return PageResults.ok(new Order(OrderKind.PAGES, 7, List.of(page.asset())));
    });
    private final AssetCommandService commands = port(AssetCommandService.class, (method, args) -> {
        throw new AssertionError(method);
    });
    private final PageOrderService orders = new PageOrderService(structures, drafts);
    private final ReplacementService replacements = new ReplacementService(queries, dependencies, commands);

    private Detail detail(Ref ref, Ref current, long revision, PageLayout layout) {
        return new Detail(info(ref, 1, current, ref.equals(current) ? 1 : 2), Kind.PAGE, "页",
                layout, List.of(), List.of(), List.of(), null, revision);
    }

    private VersionInfo info(Ref ref, int number, Ref current, int currentNumber) {
        return new VersionInfo(ref, number, current, currentNumber, true, Origin.MANUAL, Instant.EPOCH,
                null, null, null, Access.AVAILABLE, available);
    }

    private static Ref ref() {
        return new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    @FunctionalInterface
    private interface Handler {
        Result<?> call(String method, Object[] args);
    }

    private static <T> T port(Class<T> type, Handler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (self, method, args) -> CompletableFuture.completedFuture(handler.call(method.getName(), args))));
    }
}

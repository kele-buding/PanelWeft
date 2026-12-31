package org.panelweft.generation.page;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.panelweft.api.Batch;
import org.panelweft.api.Binding;
import org.panelweft.api.Choice;
import org.panelweft.api.Code;
import org.panelweft.api.Decision;
import org.panelweft.api.DependencyService;
import org.panelweft.api.Detail;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Impact;
import org.panelweft.api.Issue;
import org.panelweft.api.IssueKind;
import org.panelweft.api.IssueState;
import org.panelweft.api.Kind;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.Origin;
import org.panelweft.api.Position;
import org.panelweft.api.Problem;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.SlotChange;
import org.panelweft.api.Status;
import org.panelweft.api.Swap;
import org.panelweft.api.VersionId;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Window;
import org.panelweft.api.Write;

import static org.junit.jupiter.api.Assertions.*;

class ReplacementServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-30T00:00:00Z");
    private static final Session SESSION = new Session(new ProjectId(UUID.randomUUID()),
            new SessionId(UUID.randomUUID()));

    @Test
    void loadHintsUsesOnlyCorePositionsAndReadsSharedFrameVersionsOnce() {
        Fixture f = fixture();
        var queries = new QueryStub();
        queries.detail = PageResults.ok(f.detail);
        queries.versions.put(f.oldFrame.asset(), PageResults.ok(f.versionBatch()));
        var dependencies = new DependencyStub();
        dependencies.impacts = PageResults.ok(f.impactBatch());
        var service = new ReplacementService(queries.proxy, dependencies.proxy,
                new CommandStub().proxy);

        var result = await(service.loadHints(SESSION, f.page));

        assertEquals(Status.OK, result.status());
        ReplacementHints hints = result.value();
        assertEquals(f.page, hints.page());
        assertEquals(7L, hints.linkRevision());
        assertEquals(f.detail.content(), hints.layout());
        assertEquals(3, hints.issues().size());
        assertEquals(1, queries.detailCalls);
        assertEquals(1, queries.versionCalls);
        assertEquals(1, dependencies.impactsCalls);

        ReplacementHints.PositionHint top = hints.at(Position.TOP).orElseThrow();
        ReplacementHints.PositionHint bottom = hints.at(Position.BOTTOM).orElseThrow();
        assertEquals(f.oldFrame, top.actual());
        assertEquals(f.oldFrame, bottom.actual());
        assertEquals(List.of(f.oldVersion, f.newVersion), top.versions());
        assertEquals(List.of(f.topIssue), top.causes());
        assertEquals(List.of(f.bottomIssue), bottom.causes());
        assertTrue(hints.at(Position.FULL).isEmpty());
        assertTrue(hints.issues().contains(f.sideIssue));
        assertFalse(top.causes().contains(f.sideIssue));
    }

    @Test
    void loadHintsDoesNotTurnFailedImpactsOrVersionsIntoAnEmptyList() {
        Fixture f = fixture();
        var queries = new QueryStub();
        queries.detail = PageResults.ok(f.detail);
        var dependencies = new DependencyStub();
        dependencies.impacts = PageResults.failed(Code.PERSISTENCE_ERROR, "impacts unavailable");
        var service = new ReplacementService(queries.proxy, dependencies.proxy,
                new CommandStub().proxy);
        assertEquals(Status.FAILED, await(service.loadHints(SESSION, f.page)).status());

        dependencies.impacts = PageResults.ok(f.impactBatch());
        queries.versions.put(f.oldFrame.asset(),
                PageResults.failed(Code.PERSISTENCE_ERROR, "versions unavailable"));
        var failed = await(service.loadHints(SESSION, f.page));
        assertEquals(Status.FAILED, failed.status());
        assertEquals(Code.PERSISTENCE_ERROR, failed.problem().code());
    }

    @Test
    void buildSwapAcceptsOnlyTheSelectedPositionWithItsActualFrameAndUsableNewVersion() {
        Fixture f = fixture();
        ReplacementService service = service();
        ReplacementHints hints = hints(f);

        var result = service.buildSwap(hints, f.topSelection(), List.of(), "来源", "说明");

        assertEquals(Status.OK, result.status());
        Swap swap = result.value();
        assertEquals(f.page, swap.page());
        assertEquals(7L, swap.linkRevision());
        assertEquals(1, swap.selected().size());
        assertEquals(f.topSelection().getFirst(), swap.selected().getFirst());
        assertTrue(swap.otherDecisions().isEmpty());
        assertEquals("来源", swap.sourceNote());
        assertEquals("说明", swap.changeNote());

        assertFailed(service.buildSwap(hints, List.of(), List.of(), null, null));
        assertFailed(service.buildSwap(hints,
                List.of(f.topSelection().getFirst(), f.topSelection().getFirst()),
                List.of(), null, null));
        assertFailed(service.buildSwap(hints,
                List.of(new SlotChange(Position.TOP, f.newFrame, f.newFrame)),
                List.of(), null, null));
        assertFailed(service.buildSwap(hints,
                List.of(new SlotChange(Position.TOP, f.oldFrame, f.oldFrame)),
                List.of(), null, null));
        assertFailed(service.buildSwap(hints,
                List.of(new SlotChange(Position.TOP, f.oldFrame, f.unknownRef)),
                List.of(), null, null));
        assertFailed(service.buildSwap(hints,
                List.of(new SlotChange(Position.FULL, f.oldFrame, f.newFrame)),
                List.of(), null, null));
    }

    @Test
    void otherDecisionMustCopyTheOriginalIssueTermsAndCarryAReason() {
        Fixture f = fixture();
        ReplacementService service = service();
        ReplacementHints hints = hints(f);

        var built = service.issueDecision(hints, f.bottomIssue.id(), f.bottomIssue.revision(),
                Choice.KEEP, "保留旧图");

        assertEquals(Status.OK, built.status());
        Decision decision = built.value();
        assertEquals(f.bottomIssue.id(), decision.issue());
        assertEquals(f.bottomIssue.revision(), decision.revision());
        assertEquals(f.bottomIssue.output(), decision.output());
        assertEquals(f.bottomIssue.actual(), decision.actual());
        assertEquals(f.bottomIssue.target(), decision.target());
        assertEquals(Choice.KEEP, decision.choice());
        assertEquals("保留旧图", decision.reason());

        var accepted = service.buildSwap(hints, f.topSelection(), List.of(decision), null, null);
        assertEquals(Status.OK, accepted.status());
        assertEquals(List.of(decision), accepted.value().otherDecisions());
        assertTrue(service.buildSwap(hints, f.topSelection(), List.of(), null, null)
                .value().otherDecisions().isEmpty());

        assertEquals(Status.FAILED, service.issueDecision(hints, f.bottomIssue.id(),
                f.bottomIssue.revision() + 1, Choice.KEEP, "过期").status());
        assertEquals(Status.FAILED, service.issueDecision(hints, f.bottomIssue.id(),
                f.bottomIssue.revision(), Choice.KEEP, "  ").status());
        assertEquals(Status.FAILED, service.issueDecision(hints, UUID.randomUUID(), 1,
                Choice.KEEP, "未知").status());
        Decision forged = new Decision(f.topIssue.id(), f.bottomIssue.revision(),
                f.bottomIssue.output(), f.bottomIssue.actual(), f.bottomIssue.target(),
                Choice.KEEP, "伪造");
        assertFailed(service.buildSwap(hints, f.topSelection(), List.of(forged), null, null));
        assertEquals(Status.FAILED, service.issueDecision(hints, f.sideIssue.id(),
                f.sideIssue.revision(), Choice.KEEP, "无目标").status());
    }

    @Test
    void previewStoresTheSwapAtTheFrozenSequenceAndCommitUsesTheSameMark() {
        Fixture f = fixture();
        ReplacementHints hints = hints(f);
        var drafts = new DraftStub();
        var coordinator = new PageDraftCoordinator(drafts.proxy, new DraftId(UUID.randomUUID()));
        var commands = new CommandStub();
        var service = new ReplacementService(new QueryStub().proxy,
                new DependencyStub().proxy, commands.proxy);

        var previewResult = await(service.preview(SESSION, coordinator, hints,
                f.topSelection(), List.of(), "来源", "说明"));

        assertEquals(Status.OK, previewResult.status());
        ReplacementDraft preview = previewResult.value();
        assertEquals(1, preview.submitted().sequence());
        assertEquals(1, coordinator.localSequence());
        assertTrue(coordinator.dirty());
        assertEquals(1, drafts.marks.size());
        assertEquals(preview.submitted(), drafts.marks.getFirst());
        assertEquals(preview.swap(), drafts.edits.getFirst());
        assertEquals(0, commands.replaceCalls.get());

        OperationId operation = new OperationId(UUID.randomUUID());
        UUID step = UUID.randomUUID();
        commands.replaceResponse = PageResults.ok(receipt(operation, preview));
        var committed = await(service.commit(SESSION, coordinator, preview, operation, step));

        assertEquals(Status.OK, committed.status());
        assertEquals(1, commands.replaceCalls.get());
        assertEquals(preview.swap(), commands.lastSwap);
        assertEquals(preview.submitted(), commands.lastWrite.submitted());
        assertEquals(step, commands.lastWrite.step());
        assertEquals(1, coordinator.formalSequence());
        assertFalse(coordinator.dirty());
    }

    @Test
    void aNewEditAfterPreviewRejectsStaleCommitWithoutCallingReplaceSlots() {
        Fixture f = fixture();
        ReplacementHints hints = hints(f);
        var drafts = new DraftStub();
        var coordinator = new PageDraftCoordinator(drafts.proxy, new DraftId(UUID.randomUUID()));
        var commands = new CommandStub();
        var service = new ReplacementService(new QueryStub().proxy,
                new DependencyStub().proxy, commands.proxy);
        ReplacementDraft preview = await(service.preview(SESSION, coordinator, hints,
                f.topSelection(), List.of(), null, null)).value();
        coordinator.beginEdit();

        var result = await(service.commit(SESSION, coordinator, preview,
                new OperationId(UUID.randomUUID()), null));

        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.STATE_CONFLICT, result.problem().code());
        assertEquals(0, commands.replaceCalls.get());
        assertEquals(0, coordinator.formalSequence());
    }

    @Test
    void checkResultKeepsTheDraftAndHandsDifferencesBackWithoutAdvancing() {
        Fixture f = fixture();
        ReplacementHints hints = hints(f);
        var drafts = new DraftStub();
        var coordinator = new PageDraftCoordinator(drafts.proxy, new DraftId(UUID.randomUUID()));
        var commands = new CommandStub();
        var service = new ReplacementService(new QueryStub().proxy,
                new DependencyStub().proxy, commands.proxy);
        ReplacementDraft preview = await(service.preview(SESSION, coordinator, hints,
                f.topSelection(), List.of(), null, null)).value();
        OperationId operation = new OperationId(UUID.randomUUID());
        commands.replaceResponse = new Result<>(Status.CHECK, null, new Problem(
                Code.VERSION_CONFLICT, "页面基准已变化", null, UUID.randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null));

        var result = await(service.commit(SESSION, coordinator, preview, operation, null));

        assertEquals(Status.CHECK, result.status());
        assertEquals(Code.VERSION_CONFLICT, result.problem().code());
        assertEquals(1, commands.replaceCalls.get());
        assertEquals(0, coordinator.formalSequence());
        assertTrue(coordinator.dirty());
        assertEquals(f.oldFrame, hints.at(Position.TOP).orElseThrow().actual());
    }

    @Test
    void unknownResultIsReconciledByTheOriginalReplaceSlotsReceiptWithoutResubmitting() {
        Fixture f = fixture();
        ReplacementHints hints = hints(f);
        var drafts = new DraftStub();
        var coordinator = new PageDraftCoordinator(drafts.proxy, new DraftId(UUID.randomUUID()));
        var commands = new CommandStub();
        var service = new ReplacementService(new QueryStub().proxy,
                new DependencyStub().proxy, commands.proxy);
        ReplacementDraft preview = await(service.preview(SESSION, coordinator, hints,
                f.topSelection(), List.of(), null, null)).value();
        OperationId operation = new OperationId(UUID.randomUUID());
        commands.replaceResponse = PageResults.unknown("replace result lost");

        var commitResult = await(service.commit(SESSION, coordinator, preview, operation, null));

        assertEquals(Status.UNKNOWN, commitResult.status());
        assertEquals(1, commands.replaceCalls.get());
        assertEquals(0, coordinator.formalSequence());
        assertTrue(coordinator.dirty());
        OpKey key = new OpKey(SESSION.project(), Action.REPLACE_SLOTS, operation);
        commands.receiptResponse = PageResults.ok(new Lookup(key,
                PageResults.ok(receipt(operation, preview))));

        var verified = commands.receiptResponse;
        commands.receiptResponse = PageResults.ok(new Lookup(key, PageResults.ok(new Receipt(key, NOW,
                List.of(new Binding(preview.submitted().draft(), f.page, 1)), null, List.of(), 0, false, UUID.randomUUID()))));
        assertEquals(Status.UNKNOWN, await(service.reconcile(SESSION, coordinator, preview, operation)).status());
        assertEquals(0, coordinator.formalSequence());
        assertEquals(1, commands.receiptCalls.get());
        commands.receiptResponse = verified;
        var reconciled = await(service.reconcile(SESSION, coordinator, preview, operation));

        assertEquals(Status.OK, reconciled.status());
        assertEquals(2, commands.receiptCalls.get());
        assertEquals(key, commands.lastReceiptKey);
        assertEquals(1, commands.replaceCalls.get());
        assertEquals(1, coordinator.formalSequence());
        assertFalse(coordinator.dirty());

        var another = new PageDraftCoordinator(drafts.proxy, new DraftId(UUID.randomUUID()));
        var secondPreview = await(service.preview(SESSION, another, hints,
                f.topSelection(), List.of(), null, null)).value();
        OperationId second = new OperationId(UUID.randomUUID());
        assertEquals(Status.UNKNOWN, await(service.commit(SESSION, another, secondPreview, second)).status());
        assertEquals(Status.UNKNOWN, await(service.commit(SESSION, another, secondPreview,
                new OperationId(UUID.randomUUID()))).status());
        assertEquals(2, commands.replaceCalls.get());
        commands.receiptResponse = PageResults.failed(Code.PERSISTENCE_ERROR, "receipt down");
        var unresolved = await(service.reconcile(SESSION, another, secondPreview, second));
        assertEquals(Status.UNKNOWN, unresolved.status());
        assertEquals(0, another.formalSequence());
        assertTrue(another.dirty());
    }

    private static Fixture fixture() {
        Ref page = ref();
        AssetId frameAsset = new AssetId(UUID.randomUUID());
        Ref oldFrame = new Ref(frameAsset, new VersionId(UUID.randomUUID()));
        Ref newFrame = new Ref(frameAsset, new VersionId(UUID.randomUUID()));
        Ref unknownRef = new Ref(new AssetId(UUID.randomUUID()),
                new VersionId(UUID.randomUUID()));
        VersionInfo oldVersion = new VersionInfo(oldFrame, 1, newFrame, 2, true,
                Origin.MANUAL, NOW, null, null, null, Access.AVAILABLE,
                new Ability(true, true, true));
        VersionInfo newVersion = new VersionInfo(newFrame, 2, newFrame, 2, false,
                Origin.MANUAL, NOW, null, null, null, Access.AVAILABLE,
                new Ability(true, true, true));
        VersionInfo pageInfo = new VersionInfo(page, 1, page, 1, true, Origin.MANUAL, NOW,
                null, null, null, Access.AVAILABLE, new Ability(true, true, true));
        Detail detail = new Detail(pageInfo, Kind.PAGE, "乙页",
                PageLayoutModel.stacked(oldFrame, oldFrame), List.of(), List.of(), List.of(),
                null, 7L);
        Issue top = new Issue(UUID.randomUUID(), 3L, IssueKind.CHANGED, IssueState.OPEN,
                page, oldFrame, newFrame, null, List.of("TOP"), List.of());
        Issue bottom = new Issue(UUID.randomUUID(), 4L, IssueKind.CHANGED,
                IssueState.DEFERRED, page, oldFrame, newFrame, null, List.of("BOTTOM"),
                List.of());
        Issue side = new Issue(UUID.randomUUID(), 5L, IssueKind.DISABLED, IssueState.OPEN,
                page, oldFrame, null, null, List.of("SIDE"), List.of());
        return new Fixture(page, oldFrame, newFrame, unknownRef, detail, oldVersion,
                newVersion, top, bottom, side);
    }

    private static ReplacementHints hints(Fixture f) {
        return IssueHintAssembler.assemble(f.detail,
                List.of(new Impact(f.page, List.of(f.topIssue, f.bottomIssue, f.sideIssue))),
                Map.of(f.oldFrame.asset(), List.of(f.oldVersion, f.newVersion)));
    }

    private static ReplacementService service() {
        return new ReplacementService(new QueryStub().proxy, new DependencyStub().proxy,
                new CommandStub().proxy);
    }

    private static Ref ref() {
        return new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
    }

    private static Receipt receipt(OperationId operation, ReplacementDraft preview) {
        Ref saved = new Ref(preview.swap().page().asset(), new VersionId(UUID.randomUUID()));
        return new Receipt(new OpKey(SESSION.project(), Action.REPLACE_SLOTS, operation), NOW,
                List.of(new Binding(preview.submitted().draft(), saved, 2)), null, List.of(), 1, true, UUID.randomUUID());
    }

    private static void assertFailed(Result<?> result) {
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.INVALID_ARGUMENT, result.problem().code());
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private record Fixture(Ref page, Ref oldFrame, Ref newFrame, Ref unknownRef, Detail detail,
                           VersionInfo oldVersion, VersionInfo newVersion, Issue topIssue,
                           Issue bottomIssue, Issue sideIssue) {
        Batch<Impact> impactBatch() {
            return new Batch<>(new Query(SESSION, UUID.randomUUID()),
                    List.of(new Impact(page, List.of(topIssue, bottomIssue, sideIssue))),
                    null, 0L);
        }

        Batch<VersionInfo> versionBatch() {
            return new Batch<>(new Query(SESSION, UUID.randomUUID()),
                    List.of(oldVersion, newVersion), null, 0L);
        }

        List<SlotChange> topSelection() {
            return List.of(new SlotChange(Position.TOP, oldFrame, newFrame));
        }
    }

    private static <T> Result<Batch<T>> reply(Window request, Result<Batch<T>> result) {
        if (result.status() != Status.OK) return result;
        var batch = result.value();
        return PageResults.ok(new Batch<>(request.query(), batch.items(), batch.nextOffset(), batch.revision()));
    }

    private static final class QueryStub {
        Result<Detail> detail;
        final Map<AssetId, Result<Batch<VersionInfo>>> versions = new HashMap<>();
        int detailCalls;
        int versionCalls;
        final AssetQueryService proxy = (AssetQueryService) Proxy.newProxyInstance(
                AssetQueryService.class.getClassLoader(),
                new Class<?>[]{AssetQueryService.class}, (self, method, args) -> {
                    if (method.getName().equals("detail")) {
                        detailCalls++;
                        return CompletableFuture.completedFuture(detail);
                    }
                    if (method.getName().equals("versions")) {
                        versionCalls++;
                        Result<Batch<VersionInfo>> result = versions.get((AssetId) args[1]);
                        return CompletableFuture.completedFuture(result != null ? reply((Window) args[0], result)
                                : PageResults.failed(Code.PERSISTENCE_ERROR, "no fake versions"));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class DependencyStub {
        Result<Batch<Impact>> impacts;
        int impactsCalls;
        final DependencyService proxy = (DependencyService) Proxy.newProxyInstance(
                DependencyService.class.getClassLoader(),
                new Class<?>[]{DependencyService.class}, (self, method, args) -> {
                    if (method.getName().equals("impacts")) {
                        impactsCalls++;
                        return CompletableFuture.completedFuture(reply((Window) args[0], impacts));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class CommandStub {
        final AtomicInteger replaceCalls = new AtomicInteger();
        final AtomicInteger receiptCalls = new AtomicInteger();
        Write lastWrite;
        Swap lastSwap;
        OpKey lastReceiptKey;
        Result<Receipt> replaceResponse;
        Result<Lookup> receiptResponse;
        final AssetCommandService proxy = (AssetCommandService) Proxy.newProxyInstance(
                AssetCommandService.class.getClassLoader(),
                new Class<?>[]{AssetCommandService.class}, (self, method, args) -> {
                    if (method.getName().equals("replaceSlots")) {
                        replaceCalls.incrementAndGet();
                        lastWrite = (Write) args[0];
                        lastSwap = (Swap) args[1];
                        if (replaceResponse == null) {
                            throw new IllegalStateException("no scripted replaceSlots response");
                        }
                        return CompletableFuture.completedFuture(replaceResponse);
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
        final List<DraftMark> marks = new ArrayList<>();
        final List<Edit> edits = new ArrayList<>();
        final DraftService proxy = (DraftService) Proxy.newProxyInstance(
                DraftService.class.getClassLoader(), new Class<?>[]{DraftService.class},
                (self, method, args) -> {
                    if (method.getName().equals("put")) {
                        DraftMark mark = (DraftMark) args[1];
                        marks.add(mark);
                        edits.add((Edit) args[2]);
                        return CompletableFuture.completedFuture(PageResults.ok(
                                new DraftHead(mark.draft(), mark.sequence(), Kind.PAGE, null, NOW)));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}

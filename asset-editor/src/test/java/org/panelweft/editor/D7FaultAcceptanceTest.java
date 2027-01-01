package org.panelweft.editor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.panelweft.api.Action;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Code;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.Kind;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.Order;
import org.panelweft.api.OrderKind;
import org.panelweft.api.PageOrder;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.ShotOrder;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.TextContent;
import org.panelweft.api.Write;
import org.panelweft.api.NovelEdit;
import org.panelweft.api.ChapterEntry;
import org.panelweft.editor.model.DraftRebase;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.DraftCoordinator;
import org.panelweft.editor.service.ShotEditorController;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.ProjectFlowDouble;
import org.panelweft.editor.support.ScriptSaveFlowDouble;
import org.panelweft.editor.support.StructuredDraftDouble;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A-S3-07 / A-DD-T34/T37 / V05 fault injection: nested shot rebinding after a save
 * whose response is delayed, preserving input 9 and same-sequence conflict protection.
 */
@Timeout(15)
class D7FaultAcceptanceTest {
    private final ScriptSaveFlowDouble flows = new ScriptSaveFlowDouble(null, null);
    private final StructuredDraftDouble drafts = new StructuredDraftDouble();
    private final ProjectFlowDouble projects = new ProjectFlowDouble();
    private final ManualUiScheduler ui = new ManualUiScheduler();
    private final Session session = new org.panelweft.testing.InMemoryContractFixture().reset();

    private static AssetEdit edit(String name, String text) {
        return new AssetEdit(Kind.CHARACTER, null, null, name, new TextContent(text, "", ""),
                List.of(), null, null, null);
    }

    @Test
    void delayedShotSaveRebindsNewMemberAndKeepsInputNine() {
        var gate = new GatedStructures(flows);
        var draftId = new DraftId(UUID.randomUUID());
        var controller = ShotEditorController.newOrderDraft(session, draftId, flows, gate, flows,
                drafts, projects, ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        var row = controller.state().selectedRow();
        var local = row.local();
        assertEquals(Status.OK, controller.onNameChanged(local, "候车").status());
        assertEquals(Status.OK, controller.onDescriptionChanged(local, "输入8").status());
        gate.holdNextShots();

        var saved = controller.save().toCompletableFuture();
        assertTrue(controller.saving());
        assertEquals(1, gate.heldWrites().size());
        var opId = gate.heldWrites().getFirst().id();
        long frozenSequence = controller.sequence();
        assertTrue(frozenSequence > 0, "输入8已暂存");

        // Input 9 while the formal save is in flight; a second click must not submit again.
        assertEquals(Status.OK, controller.onDialogueChanged(local, "输入9").status());
        assertTrue(controller.dirty());
        var duplicate = controller.save().toCompletableFuture().join();
        assertEquals(Status.FAILED, duplicate.status());
        assertEquals(Code.STATE_CONFLICT, duplicate.problem().code());
        assertEquals(1, gate.heldWrites().size(), "在途保存不分配第二个操作号");

        gate.releaseShots();
        var result = saved.join();
        assertEquals(Status.OK, result.status(), String.valueOf(result.problem()));
        assertEquals(result.value().key(), new OpKey(session.project(), Action.SAVE_SHOTS, opId));

        var bound = controller.state().row(local);
        assertNotNull(bound);
        assertFalse(bound.isNew(), "新分镜已改绑正式资产身份");
        assertNotNull(bound.assetId());
        assertNotNull(bound.base());
        assertEquals(result.value().versions().getFirst().saved(), bound.base());
        assertEquals("输入9", bound.dialogue(), "保存期间输入 9 不丢");
        assertTrue(bound.dirty(), "输入 9 仍标未保存");
        assertTrue(controller.dirty());
        assertEquals(SaveStatus.DIRTY, controller.saveStatus());
        assertEquals(frozenSequence + 1, controller.sequence(), "输入 9 在新的正式基准上保留序号");
        assertNotNull(drafts.stored(orderDraftIdOf(controller)), "输入 9 已按新身份暂存");
        var stored = drafts.stored(orderDraftIdOf(controller));
        assertInstanceOf(ShotOrder.class, stored.edit());
        ShotOrder staged = (ShotOrder) stored.edit();
        var stagedMember = staged.members().getFirst();
        assertEquals(bound.base(), stagedMember.base());
        assertNotNull(stagedMember.edit(), "改绑后的编排草稿携带输入 9 正文");
        assertEquals("输入9", ((TextContent) stagedMember.edit().content()).dialogue());

        // Saving input 9 again uses a fresh operation and adds the next formal version.
        var second = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, second.status(), String.valueOf(second.problem()));
        assertEquals(2, flows.versionCount(bound.assetId()));
        assertEquals("输入9", ((TextContent) flows.contentOf(flows.current(bound.assetId()))).dialogue());
        assertFalse(controller.dirty());
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
        controller.close();
    }

    private DraftId orderDraftIdOf(ShotEditorController controller) {
        return controller.orderDraftId();
    }

    @Test
    void sameSequenceDifferentContentIsRejectedAndNeverOverwritten() {
        var draftId = new DraftId(UUID.randomUUID());
        var coordinator = new DraftCoordinator(session, draftId, drafts, ui, () -> true, null);
        AssetEdit first = edit("小安", "一");
        AssetEdit second = edit("小安", "二");
        AssetEdit foreign = edit("小安", "外部同序异内容");
        coordinator.markNewEdit(first);
        coordinator.markNewEdit(second);
        drafts.forceStore(new Draft(new DraftHead(draftId, 2, Kind.CHARACTER, null, Instant.now()), foreign));

        var outcome = coordinator.rebindAfterSave(new DraftMark(draftId, 1), second).toCompletableFuture().join();
        assertEquals(DraftRebase.CONFLICT, outcome, "无法证明同序内容一致时必须冲突");
        assertTrue(coordinator.conflict());
        assertEquals(second, coordinator.latestSnapshot(), "本地新输入保留");
        assertEquals(foreign, drafts.stored(draftId).edit(), "同序异内容绝不覆盖");
        assertTrue(drafts.putMarks.stream().noneMatch(m -> m.sequence() == 2 && m.draft().equals(draftId)),
                "冲突时没有把本地内容写回同序标记");
    }

    @Test
    void coreAutoRebasedSameSequenceDraftIsRestagedWithCurrentLinkRevision() {
        var draftId = new DraftId(UUID.randomUUID());
        var coordinator = new DraftCoordinator(session, draftId, drafts, ui, () -> true, null);
        var asset = new org.panelweft.api.AssetId(UUID.randomUUID());
        Ref oldBase = new Ref(asset, new org.panelweft.api.VersionId(UUID.randomUUID()));
        Ref saved = new Ref(asset, new org.panelweft.api.VersionId(UUID.randomUUID()));
        AssetEdit oldEdit = new AssetEdit(Kind.CHARACTER, oldBase, 4L, "小安",
                new TextContent("输入9", "", ""), List.of(), null, null, null);
        AssetEdit coreRebased = new AssetEdit(Kind.CHARACTER, saved, 0L, "小安",
                new TextContent("输入9", "", ""), List.of(), null, null, null);
        AssetEdit rebound = new AssetEdit(Kind.CHARACTER, saved, 7L, "小安",
                new TextContent("输入9", "", ""), List.of(), null, null, null);
        coordinator.markNewEdit(oldEdit);
        coordinator.markNewEdit(coreRebased);
        drafts.forceStore(new Draft(new DraftHead(draftId, 2, Kind.CHARACTER, saved, Instant.now()),
                coreRebased));

        var outcome = coordinator.rebindAfterSave(new DraftMark(draftId, 1), rebound)
                .toCompletableFuture().join();
        assertEquals(DraftRebase.REBASED, outcome, "Core 自动改绑的同序同内容稿应改用新序号补齐修订号");
        assertEquals(3, coordinator.sequence());
        assertEquals(rebound, drafts.stored(draftId).edit());
        assertEquals(7L, ((AssetEdit) drafts.stored(draftId).edit()).baseLinkRevision());
        assertFalse(coordinator.conflict());
    }

    @Test
    void delayedExistingShotContentSaveKeepsNewerDialogueAndRebindsContentDraft() {
        Ref shot = flows.seed(Kind.SHOT, "进站", new TextContent("闸机", "刷卡", "一"), List.of());
        flows.setShotOrder(List.of(shot));
        var gate = new GatedStructures(flows);
        var controller = ShotEditorController.open(session, shot, flows, gate, flows, drafts,
                projects, ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        var row = controller.state().selectedRow();
        var local = row.local();
        controller.selectRow(local);
        controller.loadShotDetail(local).toCompletableFuture().join();
        assertEquals(Status.OK, controller.onDialogueChanged(local, "输入8").status());
        long frozenSequence = controller.sequence();
        gate.holdNextShots();
        var saved = controller.save().toCompletableFuture();
        assertTrue(controller.saving());
        assertEquals(1, gate.heldWrites().size());
        assertEquals(Status.OK, controller.onDialogueChanged(local, "输入9").status());
        assertEquals(Status.FAILED, controller.save().toCompletableFuture().join().status());
        gate.releaseShots();
        var result = saved.join();
        assertEquals(Status.OK, result.status(), String.valueOf(result.problem()));
        var bound = controller.state().row(local);
        assertNotNull(bound);
        assertNotNull(bound.base());
        assertNotEquals(shot, bound.base());
        assertEquals("输入9", bound.dialogue());
        assertTrue(bound.dirty(), "保存期间输入 9 保持脏");
        assertTrue(controller.dirty());
        assertEquals(SaveStatus.DIRTY, controller.saveStatus());
        assertEquals(frozenSequence + 1, controller.sequence());
        var stored = drafts.stored(local);
        assertNotNull(stored, "内容草稿按新址暂存");
        AssetEdit staged = assertInstanceOf(AssetEdit.class, stored.edit());
        assertEquals(bound.base(), staged.base());
        assertEquals("输入9", ((TextContent) staged.content()).dialogue());

        var second = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, second.status(), String.valueOf(second.problem()));
        assertEquals(3, flows.versionCount(shot.asset()), "首存输入8为V2，输入9另存为V3");
        assertEquals("输入9", ((TextContent) flows.contentOf(flows.current(shot.asset()))).dialogue());
        assertFalse(controller.dirty());
        controller.close();
    }

    @Test
    void newShotWithoutBindingKeepsOriginalOperationAndLeaveProtection() {
        var gate = new GatedStructures(flows);
        try (var editor = ShotEditorController.newOrderDraft(session, new DraftId(UUID.randomUUID()),
                flows, gate, flows, drafts, projects, ui, () -> true, null)) {
            editor.loading().toCompletableFuture().join();
            var local = editor.state().selectedLocal();
            gate.holdNextShots();
            var saving = editor.save().toCompletableFuture();
            Write sent = gate.heldWrites().getFirst();
            var key = new OpKey(session.project(), Action.SAVE_SHOTS, sent.id());
            gate.answers.getFirst().complete(new Result<>(Status.OK, new Receipt(key, Instant.now(),
                    List.of(), 2L, List.of(), 0, true, UUID.randomUUID()), null));
            assertEquals(Status.UNKNOWN, saving.join().status());
            assertTrue(editor.state().row(local).isNew());
            assertTrue(editor.dirty());
            assertTrue(editor.leaveBlocked());
            assertEquals(key, editor.saves().pendingUnknown(editor.draftId()).key());
            assertEquals(Status.UNKNOWN, editor.save().toCompletableFuture().join().status());
            assertTrue(flows.writes.isEmpty());
        }
    }

    @Test
    void receiptReadIsIndependentOfSelectionAndContinuedTyping() {
        Ref a = flows.seed(Kind.SHOT, "甲", new TextContent("一", "", ""), List.of());
        Ref b = flows.seed(Kind.SHOT, "乙", new TextContent("二", "", ""), List.of());
        flows.setShotOrder(List.of(a, b));
        try (var editor = ShotEditorController.open(session, a, flows, flows, flows, drafts,
                projects, ui, () -> true, null)) {
            editor.loading().toCompletableFuture().join();
            var first = editor.state().selectedLocal();
            var second = editor.state().rows().getLast().local();
            editor.onDialogueChanged(first, "冻结");
            var pending = flows.holdDetail();
            var saving = editor.save().toCompletableFuture();
            assertFalse(saving.isDone());
            var saved = flows.current(a.asset());
            assertNotEquals(a, saved);
            editor.onDialogueChanged(first, "回读期间");
            editor.selectRow(second);
            editor.onDialogueChanged(second, "新增输入");
            pending.complete(flows.detail(new Query(session, UUID.randomUUID()), saved).toCompletableFuture().join());
            assertEquals(Status.OK, saving.join().status());
            assertEquals(second, editor.state().selectedLocal());
            assertEquals("回读期间", editor.state().row(first).dialogue());
            assertEquals(saved, editor.state().row(first).base());
            assertEquals("新增输入", editor.state().selectedRow().dialogue());
            assertTrue(editor.state().rows().stream().allMatch(r -> r.dirty()));
            assertEquals(Status.OK, editor.save().toCompletableFuture().join().status());
            assertFalse(editor.dirty());
            assertEquals("回读期间", ((TextContent) flows.contentOf(flows.current(a.asset()))).dialogue());
            assertEquals("新增输入", ((TextContent) flows.contentOf(flows.current(b.asset()))).dialogue());
        }
    }

    /** Structure double that holds the saveShots response without touching the delegate until release. */
    private static final class GatedStructures implements StructureService {
        private final ScriptSaveFlowDouble delegate;
        private boolean holdNext;
        private final List<Write> heldWrites = new java.util.ArrayList<>();
        private final List<ShotOrder> heldOrders = new java.util.ArrayList<>();
        private final List<CompletableFuture<Result<Receipt>>> answers = new java.util.ArrayList<>();

        GatedStructures(ScriptSaveFlowDouble delegate) { this.delegate = delegate; }
        void holdNextShots() { holdNext = true; }
        List<Write> heldWrites() { return List.copyOf(heldWrites); }

        void releaseShots() {
            for (int i = 0; i < answers.size(); i++) {
                var answer = answers.get(i);
                if (answer.isDone()) continue;
                var write = heldWrites.get(i);
                var order = heldOrders.get(i);
                delegate.saveShots(write, order).whenComplete((result, error) -> {
                    if (error != null) answer.completeExceptionally(error);
                    else answer.complete(result);
                });
            }
        }

        @Override public CompletionStage<Result<Receipt>> saveShots(Write write, ShotOrder order) {
            if (holdNext) {
                holdNext = false;
                heldWrites.add(write);
                heldOrders.add(order);
                var answer = new CompletableFuture<Result<Receipt>>();
                answers.add(answer);
                return answer;
            }
            return delegate.saveShots(write, order);
        }

        @Override public CompletionStage<Result<List<ChapterEntry>>> chapters(Query query, Ref novel) {
            return delegate.chapters(query, novel);
        }
        @Override public CompletionStage<Result<Receipt>> saveNovel(Write write, NovelEdit edit) {
            return delegate.saveNovel(write, edit);
        }
        @Override public CompletionStage<Result<Order>> order(Query query, OrderKind kind) {
            return delegate.order(query, kind);
        }
        @Override public CompletionStage<Result<Receipt>> reorderPages(Write write, PageOrder order) {
            return delegate.reorderPages(write, order);
        }
    }
}

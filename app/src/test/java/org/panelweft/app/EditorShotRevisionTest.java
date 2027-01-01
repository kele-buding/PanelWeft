package org.panelweft.app;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.model.ShotRow;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.ShotEditorController;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

/** A33. Real project, Core and SQLite. Only the UI delivery queue and debounce clock are controlled. */
@Timeout(30)
class EditorShotRevisionTest {
    @TempDir Path home;
    private final TestUi ui = new TestUi();
    private ProjectRuntime runtime;
    private Session session;
    private ShotEditorController editor;
    private Ref script, first, second, third;

    @BeforeEach void start() {
        runtime = new ProjectRuntime(home.resolve("state"), List.of());
        var request = SampleProject.request(home.resolve("分镜项目"));
        ok(runtime.create(request));
        ok(runtime.acknowledge(Optional.empty(), new OpKey(request.id(), Action.CREATE_PROJECT,
                request.operation()), Status.OK));
        session = ok(runtime.open(null, request.id(), request.directory())).session();
        script = create(Kind.SCRIPT, "退潮前后");
        var links = List.of(link(script, Use.SCRIPT, "剧本"), link(create(Kind.SCENE, "灯塔湾"), Use.SCENE, "远景"),
                link(create(Kind.CHARACTER, "林遥"), Use.CHARACTER, "邮差"));
        var versions = external(List.of(fresh("远眺", links), fresh("投递", links), fresh("回声", links)),
                List.of()).versions();
        first = versions.get(0).saved();
        second = versions.get(1).saved();
        third = versions.get(2).saved();
        open(first);
    }

    @AfterEach void close() {
        if (editor != null) editor.close();
        if (runtime != null) runtime.close();
    }

    private void open(Ref ref) {
        editor = ShotEditorController.open(session, ref, runtime.queries(), runtime.structures(),
                runtime.commands(), runtime.drafts(), runtime.projects(), ui, () -> true, null);
        ui.await(editor.loading());
        assertTrue(editor.loaded(), () -> String.valueOf(editor.loadProblem()));
        assertTrue(selected().detailLoaded());
        assertEquals(ref, selected().base());
    }

    private Query query() { return new Query(session, randomUUID()); }
    private Order order() { return ok(runtime.structures().order(query(), OrderKind.SHOTS)); }
    private Detail detail(Ref ref) { return ok(runtime.queries().detail(query(), ref)); }
    private Ref current(Ref ref) { return ok(runtime.queries().summary(query(), ref.asset())).current(); }
    private ShotRow selected() { return editor.state().selectedRow(); }
    private static DraftId id() { return new DraftId(randomUUID()); }
    private Write edit() { return new Write(session, new OperationId(randomUUID()), null, new DraftMark(id(), 1), null); }
    private static Link link(Ref ref, Use use, String position) {
        return new Link(ref, use, position, position + "备注", null, null);
    }

    private static <T> T ok(Result<T> result) {
        assertEquals(Status.OK, result.status(), () -> String.valueOf(result.problem()));
        return result.value();
    }

    private static <T> T ok(CompletionStage<Result<T>> stage) {
        return ok(stage.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join());
    }

    private Receipt commit(CompletionStage<Result<Receipt>> stage) {
        var receipt = ok(stage);
        ok(runtime.acknowledge(Optional.of(session), receipt.key(), Status.OK));
        return receipt;
    }

    private Ref create(Kind kind, String name) {
        return commit(runtime.commands().save(edit(), new AssetEdit(kind, null, null, name,
                new TextContent(name, "", ""), List.of(), null, null, null))).versions().getFirst().saved();
    }

    private static ShotMember existing(Ref ref) { return new ShotMember(id(), ref, null, null); }
    private static ShotMember fresh(String name, List<Link> links) {
        return new ShotMember(id(), null, null, new AssetEdit(Kind.SHOT, null, null, name,
                new TextContent(name + "画面", name + "动作", name + "对白"), links, null, null, null));
    }

    private Receipt external(List<ShotMember> rows, List<Removal> removed) {
        return commit(runtime.structures().saveShots(edit(), new ShotOrder(order().revision(), rows, removed, null)));
    }

    private List<Link> replacementLinks() {
        return List.of(link(create(Kind.SCRIPT, "潮落之后"), Use.SCRIPT, "第二场"),
                link(create(Kind.PROP, "铜铃"), Use.PROP, "手持道具"));
    }

    private Detail upgrade() {
        var data = new AssetEdit(Kind.SHOT, first, 0L, "远眺新版",
                new TextContent("海面石路", "举起铜铃", "听见了吗"), replacementLinks(), null, null, null);
        external(List.of(new ShotMember(id(), first, null, data), existing(second), existing(third)), List.of());
        var latest = detail(current(first));
        assertEquals(2, latest.info().versionNumber());
        assertEquals(data.inputs(), latest.effective());
        return latest;
    }

    private void dialogue(String text) { ok(editor.onDialogueChanged(selected().local(), text)); }

    private Receipt finish(CompletionStage<Result<Receipt>> stage) {
        var receipt = ok(ui.await(stage));
        ok(ui.await(editor.saves().awaitDelivery(receipt.key())));
        assertFalse(editor.leaveBlocked());
        return receipt;
    }

    private Receipt save(List<AssetId> expected) {
        var before = order();
        var saving = editor.save();
        var attempt = editor.saves().inFlight();
        assertNotNull(attempt);
        var submitted = assertInstanceOf(ShotOrder.class, attempt.snapshot());
        assertNull(submitted.filterScript());
        assertEquals(before.revision(), submitted.revision());
        assertEquals(expected, submitted.members().stream().map(m -> m.base().asset()).toList());
        var receipt = finish(saving);
        assertFalse(editor.dirty());
        assertEquals(SaveStatus.SAVED, editor.saveStatus());
        assertEquals(new Order(OrderKind.SHOTS, receipt.structureRevision(), expected), order());
        assertEquals(order(), editor.baseOrder());
        return receipt;
    }

    private void saveDialogueOnly(Detail baseline) {
        assertEquals(baseline.info().ref(), selected().base());
        assertTrue(selected().detailLoaded());
        assertEquals(baseline.name(), selected().name());
        assertEquals(baseline.content(), selected().content());
        assertEquals(baseline.effective(), selected().links());
        assertEquals(baseline.linkRevision(), selected().baseLinkRevision());
        dialogue("只修改对白");
        var receipt = save(order().members());
        assertEquals(1, receipt.versions().size());
        var saved = detail(current(first));
        assertEquals(receipt.versions().getFirst().saved(), saved.info().ref());
        assertEquals(baseline.info().versionNumber() + 1, saved.info().versionNumber());
        assertEquals(baseline.name(), saved.name());
        var previous = (TextContent) baseline.content();
        assertEquals(new TextContent(previous.text(), previous.action(), "只修改对白"), saved.content());
        assertEquals(baseline.effective(), saved.effective());
    }

    enum Reread { RETURN, RETRY, CONFLICT }

    @ParameterizedTest @EnumSource(Reread.class)
    void onlyDialogueChangesInV3AfterRereadingV2(Reread route) {
        if (route != Reread.CONFLICT) ok(ui.await(editor.setFilterScript(script)));
        var v2 = upgrade();
        var formal = order();
        if (route == Reread.CONFLICT) {
            // A clean V1 row can also be stale when the user's change targets another row.
            editor.selectRow(editor.state().rows().get(1).local());
            ui.until(() -> selected().detailLoaded());
            revertDialogue();
            var failed = ui.await(editor.save());
            assertEquals(Status.CHECK, failed.status());
            assertEquals(Code.STRUCTURE_CONFLICT, failed.problem().code());
            ui.until(() -> !editor.leaveBlocked());
            editor.selectRow(editor.state().rows().getFirst().local());
            ok(ui.await(editor.reloadOrderAfterConflict()));
        } else {
            if (route == Reread.RETRY) {
                var match = ok(ui.await(editor.retryFilter()));
                assertEquals(List.of(second.asset(), third.asset()), match.matches());
                assertEquals(v2.info().ref(), editor.state().rows().getFirst().base());
            }
            ok(ui.await(editor.returnToFullOrder()));
        }
        assertEquals(formal, order());
        saveDialogueOnly(v2);
    }

    private Detail correctLinks() {
        var links = replacementLinks();
        commit(runtime.dependencies().correct(new Write(session, new OperationId(randomUUID()), null, null, null),
                first, 0, links, "核正分镜来源"));
        var corrected = detail(first);
        assertEquals(first, current(first));
        assertEquals(1, corrected.linkRevision());
        assertEquals(links, corrected.effective());
        return corrected;
    }

    @Test void sameVersionCorrectionUpdatesInputsAndLinkRevisionTogether() {
        ok(ui.await(editor.setFilterScript(script)));
        var corrected = correctLinks();
        ok(ui.await(editor.returnToFullOrder()));
        saveDialogueOnly(corrected);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void externalChangeKeepsDirtyRowOnItsOriginalBase(boolean correction) {
        dialogue("本地输入");
        var local = selected().edit();
        var formal = correction ? correctLinks() : upgrade();
        var conflict = ui.await(editor.reloadOrderAfterConflict());
        assertNotEquals(Status.OK, conflict.status());
        assertNotNull(conflict.problem());
        assertFalse(editor.canSave());
        assertTrue(editor.dirty());
        assertEquals(local, selected().edit());
        assertEquals(formal, detail(current(first)));
    }

    @Test void restoredBodyWithCorrectedReferencesKeepsOriginalBasisAndBlocksSave() {
        dialogue("保留本地草稿");
        var original = selected().edit();
        var id = selected().contentDraftId();
        ok(ui.await(editor.keepCurrent()));
        editor.close();
        var corrected = correctLinks();
        editor = ShotEditorController.openDraft(session, id, runtime.queries(), runtime.structures(),
                runtime.commands(), runtime.drafts(), runtime.projects(), ui, () -> true, null);
        ui.await(editor.loading());
        assertEquals(original, selected().edit());
        assertTrue(editor.dirty());
        assertFalse(editor.canSave());
        assertEquals(Code.VERSION_CONFLICT, editor.orderProblem().code());
        assertNotEquals(Status.OK, ui.await(editor.save()).status());
        assertEquals(corrected, detail(current(first)));
    }

    enum LayoutChange { MOVE, INSERT, REMOVE_SELECTED, LOCAL_TEXT }

    @ParameterizedTest @EnumSource(LayoutChange.class)
    void bodySaveKeepsExternalMembershipAndPositions(LayoutChange change) {
        if (change == LayoutChange.LOCAL_TEXT) dialogue("保留本地对白");
        ok(ui.await(editor.setFilterScript(script)));
        List<AssetId> expected;
        switch (change) {
            case INSERT -> {
                Ref inserted = external(List.of(existing(first), fresh("中插", List.of()), existing(second),
                        existing(third)), List.of()).versions().getFirst().saved();
                expected = List.of(first.asset(), inserted.asset(), second.asset(), third.asset());
            }
            case REMOVE_SELECTED -> {
                var usage = ok(runtime.dependencies().usage(query(), first.asset()));
                assertTrue(usage.users().isEmpty());
                external(List.of(existing(second), existing(third)), List.of(new Removal(first.asset(), usage.revision())));
                expected = List.of(second.asset(), third.asset());
            }
            default -> {
                external(List.of(existing(third), existing(first), existing(second)), List.of());
                expected = List.of(third.asset(), first.asset(), second.asset());
            }
        }
        var latest = order();
        assertEquals(expected, latest.members());
        if (change == LayoutChange.INSERT) {
            ok(ui.await(editor.retryFilter()));
            assertEquals(expected, editor.state().rows().stream().map(ShotRow::assetId).toList());
            assertEquals(3, editor.state().visibleRows().size());
            assertEquals(latest, order());
        }
        ok(ui.await(editor.returnToFullOrder()));
        assertEquals(latest, order());
        assertEquals(latest, editor.baseOrder());
        Ref target = change == LayoutChange.REMOVE_SELECTED ? second : first;
        assertEquals(target, selected().base());
        assertTrue(selected().detailLoaded());
        if (change == LayoutChange.LOCAL_TEXT) assertEquals("保留本地对白", selected().dialogue());
        else dialogue("保留本地对白");
        save(expected);
        assertEquals("保留本地对白", ((TextContent) detail(current(target)).content()).dialogue());
    }

    @Test void stagedBodiesFollowExternalOrderWithoutReusingTheOldSnapshot() {
        dialogue("本地甲");
        editor.selectRow(editor.state().rows().get(1).local());
        ui.until(() -> selected().detailLoaded());
        dialogue("本地乙");
        var staged = stagedOrder();
        var previous = editor.sequence();
        ok(ui.await(editor.setFilterScript(script)));
        external(List.of(existing(third), existing(first), existing(second)), List.of());
        var latest = order();
        ok(ui.await(editor.retryFilter()));
        ok(ui.await(editor.returnToFullOrder()));
        assertEquals(latest, order());
        assertEquals(staged, stored(editor.orderDraftId()).edit());
        assertEquals(second, selected().base());
        assertEquals(2, save(latest.members()).versions().size());
        assertTrue(editor.orderDrafts().sequence() > previous);
        assertEquals("本地甲", ((TextContent) detail(current(first)).content()).dialogue());
        assertEquals("本地乙", ((TextContent) detail(current(second)).content()).dialogue());
    }

    @Test void competingReordersKeepOriginalRevisionAndBlockSubmission() {
        var base = order();
        ok(editor.moveDown(selected().local()));
        external(List.of(existing(third), existing(first), existing(second)), List.of());
        var authoritative = order();
        var refused = ui.await(editor.reloadOrderAfterConflict());
        assertNotNull(refused.problem());
        assertEquals(Code.STRUCTURE_CONFLICT, refused.problem().code());
        assertEquals(base.revision(), editor.state().orderRevision());
        assertEquals(List.of(second.asset(), first.asset(), third.asset()),
                editor.state().rows().stream().map(ShotRow::assetId).toList());
        assertTrue(editor.dirty());
        assertFalse(editor.canSave());
        assertNotEquals(Status.OK, ui.await(editor.save()).status());
        assertEquals(authoritative, order());
    }

    private Draft stored(DraftId id) { return ok(runtime.drafts().read(query(), id)).orElseThrow(); }

    private ShotOrder stagedOrder() {
        ui.until(() -> !editor.orderDrafts().putInFlight());
        ui.fireTimers();
        long sequence = editor.sequence();
        ui.until(() -> editor.orderDrafts().lastAckedSequence() == sequence);
        var stored = stored(editor.orderDraftId());
        assertEquals(sequence, stored.head().sequence());
        assertEquals(editor.orderDrafts().latestSnapshot(), stored.edit());
        return assertInstanceOf(ShotOrder.class, stored.edit());
    }

    private List<AssetId> moved() { return List.of(second.asset(), first.asset(), third.asset()); }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void stagedMoveAndOneBodyEditSurviveRestartInEitherOrder(boolean textFirst) {
        if (textFirst) {
            dialogue("潮水已退");
            ok(ui.await(editor.keepCurrent()));
            assertEquals(selected().edit(), stored(selected().contentDraftId()).edit());
        }
        ok(editor.moveDown(selected().local()));
        var top = editor.orderDraftId();
        assertEquals(top, editor.draftId());
        var staged = stagedOrder();
        if (!textFirst) {
            assertNull(staged.members().get(1).edit());
            long previous = editor.sequence();
            dialogue("潮水已退");
            assertTrue(editor.sequence() > previous);
            assertEquals(staged, stored(top).edit(), "已落库的旧序号内容不可变");
        }
        var snapshot = assertInstanceOf(ShotOrder.class, editor.orderDrafts().latestSnapshot());
        assertEquals(selected().edit(), snapshot.members().get(1).edit());
        save(moved());
        editor.close();
        runtime.close();
        runtime = new ProjectRuntime(home.resolve("state"), List.of());
        session = ok(runtime.open(null, session.project(), home.resolve("分镜项目"))).session();
        runtime.scan().toCompletableFuture().join();
        assertTrue(ok(runtime.drafts().read(query(), top)).isEmpty());
        assertEquals(moved(), order().members());
        var ref = current(first);
        assertEquals("潮水已退", ((TextContent) detail(ref).content()).dialogue());
        open(ref);
        assertEquals("潮水已退", selected().dialogue());
        assertFalse(editor.dirty());
    }

    @Test void restoredBodyDraftCanBeReorderedWithoutReusingItsKeyForTheOrder() {
        dialogue("恢复后的输入");
        ok(ui.await(editor.keepCurrent()));
        var body = selected().contentDraftId();
        var original = stored(body);
        editor.close();
        editor = ShotEditorController.openDraft(session, body, runtime.queries(), runtime.structures(),
                runtime.commands(), runtime.drafts(), runtime.projects(), ui, () -> true, null);
        ui.await(editor.loading());
        assertTrue(editor.loaded(), () -> String.valueOf(editor.loadProblem()));
        assertEquals(body, editor.draftId());
        assertEquals(original.head().sequence(), editor.sequence());
        assertEquals(original.edit(), selected().edit());
        ok(editor.moveDown(selected().local()));
        assertNotEquals(body, editor.draftId());
        assertEquals(editor.orderDraftId(), editor.draftId());
        ok(ui.await(editor.keepCurrent()));
        assertEquals(selected().edit(), stored(body).edit());
        assertEquals(selected().edit(), stagedOrder().members().get(1).edit());
        save(moved());
        assertEquals("恢复后的输入", ((TextContent) detail(current(first)).content()).dialogue());
    }

    @Test void editingDuringAutosaveAdvancesBothSnapshotsAndSavesMultipleRows() {
        ok(editor.moveDown(selected().local()));
        ui.fireTimers();
        assertTrue(editor.orderDrafts().putInFlight());
        dialogue("第一条");
        var staged = stagedOrder();
        assertEquals(selected().edit(), staged.members().get(1).edit());
        assertEquals(selected().edit(), stored(selected().contentDraftId()).edit());
        editor.selectRow(editor.state().rows().getFirst().local());
        ui.until(() -> selected().detailLoaded());
        dialogue("第二条");
        var both = stagedOrder();
        assertEquals(selected().edit(), both.members().getFirst().edit());
        assertEquals(staged.members().get(1), both.members().get(1));
        assertEquals(2, save(moved()).versions().size());
        assertEquals("第一条", ((TextContent) detail(current(first)).content()).dialogue());
        assertEquals("第二条", ((TextContent) detail(current(second)).content()).dialogue());
    }

    private void revertDialogue() {
        var original = selected().dialogue();
        dialogue("撤回此输入");
        dialogue(original);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void revertedMemberNeedsNoBindingEvenInMixedSave(boolean mixed) {
        revertDialogue();
        var before = order();
        if (mixed) {
            editor.selectRow(editor.state().rows().get(1).local());
            ui.until(() -> selected().detailLoaded());
            dialogue("真实修改");
        }
        ok(ui.await(editor.keepCurrent()));
        var receipt = save(before.members());
        assertEquals(mixed ? 1 : 0, receipt.versions().size());
        assertEquals(first, current(first));
        assertEquals(1, ok(runtime.queries().summary(query(), first.asset())).versionCount());
        assertTrue(editor.state().rows().stream().noneMatch(ShotRow::dirty));
        if (mixed) assertEquals("真实修改", ((TextContent) detail(current(second)).content()).dialogue());
        else assertEquals(before, order());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void laterInputSurvivesReceiptWithOrWithoutBinding(boolean noChange) {
        if (noChange) revertDialogue();
        else {
            ok(editor.moveDown(selected().local()));
            dialogue("已提交");
        }
        ok(ui.await(editor.keepCurrent()));
        var saving = editor.save();
        var attempt = editor.saves().inFlight();
        assertNotNull(attempt);
        assertEquals(noChange ? selected().contentDraftId() : editor.orderDraftId(), attempt.submitted().draft());
        dialogue("等待回执期间");
        assertTrue(editor.sequence() > attempt.submitted().sequence());
        var receipt = finish(saving);
        assertEquals(noChange ? 0 : 1, receipt.versions().size());
        assertEquals(noChange ? "远眺对白" : "已提交", ((TextContent) detail(current(first)).content()).dialogue());
        assertEquals(current(first), selected().base());
        assertEquals("等待回执期间", selected().dialogue());
        assertTrue(editor.dirty());
        assertTrue(selected().dirty());
        assertEquals(SaveStatus.DIRTY, editor.saveStatus());
        ok(ui.await(editor.keepCurrent()));
        assertEquals(selected().edit(), stored(selected().contentDraftId()).edit());
        if (!noChange) assertEquals(selected().edit(), stagedOrder().members().get(1).edit());
        save(order().members());
        assertEquals("等待回执期间", ((TextContent) detail(current(first)).content()).dialogue());
    }

    @Test void retypingTheSameTextAfterSubmissionKeepsNewerSequenceDirty() {
        revertDialogue();
        var saving = editor.save();
        long frozen = editor.saves().inFlight().submitted().sequence();
        revertDialogue();
        assertTrue(finish(saving).versions().isEmpty());
        assertEquals(first, current(first));
        assertTrue(editor.dirty());
        assertTrue(selected().dirty());
        assertTrue(editor.sequence() > frozen);
        ok(ui.await(editor.keepCurrent()));
        assertEquals(editor.sequence(), stored(selected().contentDraftId()).head().sequence());
        assertTrue(save(order().members()).versions().isEmpty());
    }

    @Test void cancelMoveDuringReceiptRestoresTheJustCommittedOrder() {
        ok(editor.moveDown(selected().local()));
        var pending = editor.save();
        ok(editor.moveDown(selected().local()));
        finish(pending);
        assertEquals(moved(), order().members());
        assertTrue(editor.dirty());
        ok(editor.cancelReorder());
        assertEquals(moved(), editor.state().rows().stream().map(ShotRow::assetId).toList());
        dialogue("确认新顺序");
        save(moved());
        assertEquals("确认新顺序", ((TextContent) detail(current(first)).content()).dialogue());
    }

    @Test void restoringOrderNeverRevivesRevertedIndependentDialogue() {
        String original = selected().dialogue();
        dialogue("已撤回的旧对白");
        ok(ui.await(editor.keepCurrent()));
        var body = selected().contentDraftId();
        var earlier = stored(body);
        dialogue(original);
        ok(editor.moveDown(selected().local()));
        assertTrue(save(moved()).versions().isEmpty());
        ok(editor.moveUp(selected().local()));
        var orderDraft = editor.orderDraftId();
        stagedOrder();
        assertEquals(earlier, stored(body));
        editor.close();
        editor = ShotEditorController.openDraft(session, orderDraft, runtime.queries(), runtime.structures(),
                runtime.commands(), runtime.drafts(), runtime.projects(), ui, () -> true, null);
        ui.await(editor.loading());
        assertEquals(first, selected().base());
        assertEquals(original, selected().dialogue());
        assertFalse(selected().dirty());
        assertTrue(save(List.of(first.asset(), second.asset(), third.asset())).versions().isEmpty());
        assertEquals(first, current(first));
        assertEquals(original, ((TextContent) detail(first).content()).dialogue());
    }

    private static final class TestUi implements UiScheduler {
        private final LinkedBlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();
        private final List<Runnable> timers = new ArrayList<>();

        @Override public void run(Runnable task) { callbacks.add(task); }
        @Override public ScheduledHandle schedule(Runnable task, long delayMillis) {
            timers.add(task);
            return () -> timers.remove(task);
        }

        void fireTimers() {
            var due = List.copyOf(timers);
            timers.clear();
            due.forEach(Runnable::run);
        }

        void until(BooleanSupplier done) {
            while (!done.getAsBoolean()) {
                try {
                    var task = callbacks.poll(10, TimeUnit.SECONDS);
                    assertNotNull(task, "未收到预期的 Core 回调");
                    task.run();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    fail(e);
                }
            }
        }

        <T> T await(CompletionStage<T> stage) {
            var future = stage.toCompletableFuture();
            future.whenComplete((value, error) -> run(() -> { }));
            until(future::isDone);
            return future.join();
        }
    }
}

package org.panelweft.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.AssetId;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.Link;
import org.panelweft.api.Problem;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.TextContent;
import org.panelweft.api.Use;
import org.panelweft.api.ImportImage;
import org.panelweft.api.OperationId;
import org.panelweft.api.Write;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.ReferenceSlot;
import org.panelweft.editor.model.SaveAttempt;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.editor.support.DelayedDetailQueries;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.ExceptionalSaveCommands;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.QueuedUiScheduler;
import org.panelweft.editor.support.ToggleFailDrafts;
import org.panelweft.editor.support.ToggleFailProjects;
import org.panelweft.editor.support.ToggleFailQueries;
import org.panelweft.editor.ui.SettingsEditorPane;
import org.panelweft.editor.ui.EditorText;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;

import static org.junit.jupiter.api.Assertions.*;

/** Regression tests for the 2026-12-28 PR #18 review (settings/save/draft/threading). */
class SettingsReviewTest {
    @TempDir java.nio.file.Path tempDir;

    private java.nio.file.Path png(String name) throws Exception {
        java.nio.file.Path path = tempDir.resolve(name);
        var image = new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xFF3366);
        javax.imageio.ImageIO.write(image, "png", path.toFile());
        return path;
    }

    private Ref importImage(InMemoryContractFixture fixture, org.panelweft.api.Session session,
                            java.nio.file.Path file, String name) {
        var prepared = fixture.resources().prepare(session, file).toCompletableFuture().join().value();
        var write = new Write(session, new OperationId(UUID.randomUUID()), null, null, null);
        var image = new ImportImage(UUID.randomUUID(), org.panelweft.api.Kind.IMAGE, prepared.image().id(),
                prepared.preparation(), name, null, null, false);
        var saved = fixture.commands().importImage(write, image).toCompletableFuture().join();
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        return saved.value().versions().getFirst().saved();
    }

    private static final org.panelweft.api.Filter CHARACTERS = org.panelweft.editor.service.AssetBrowserController
            .filter(org.panelweft.api.Kind.CHARACTER, null, org.panelweft.api.Purpose.MANAGE, false);

    private static org.panelweft.api.Summary linYao(InMemoryContractFixture fixture,
                                                     org.panelweft.api.Session session) {
        return fixture.queries().search(
                new org.panelweft.api.Window(new Query(session, UUID.randomUUID()), 0, 10, null), CHARACTERS)
                .toCompletableFuture().join().value().items().getFirst();
    }

    private static SettingsEditorController open(InMemoryContractFixture fixture,
                                                 org.panelweft.api.Session session,
                                                 AssetId asset, org.panelweft.api.Ref exact,
                                                 org.panelweft.api.AssetQueryService queries,
                                                 org.panelweft.api.DraftService drafts,
                                                 org.panelweft.api.AssetCommandService commands,
                                                 org.panelweft.api.ProjectService projects,
                                                 org.panelweft.editor.runtime.UiScheduler ui,
                                                 Runnable listener) {
        var controller = SettingsEditorController.open(session, asset, exact, queries, drafts,
                commands, projects, ui, () -> true, listener);
        controller.loading().toCompletableFuture().join();
        return controller;
    }

    // [2] Same asset, two different drafts: only the owning draft may recover the receipt.
    @Test
    void pendingReceiptNeverLeaksToAnotherDraftOfTheSameAsset() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = linYao(fixture, session);
        var ui = new ManualUiScheduler();
        var a = open(fixture, session, original.id(), null, fixture.queries(), fixture.drafts(),
                fixture.commands(), fixture.projects(), ui, null);
        var aDraft = a.draftId();
        a.onDescriptionChanged("A稿");
        ui.fireAll();
        fixture.next("AssetCommandService.save", Injection.LOST_REPLY);
        assertEquals(Status.UNKNOWN, a.save().toCompletableFuture().join().status());
        assertEquals(3, fixture.inspect(session.project()).versions());
        var pending = fixture.projects().pending(java.util.Optional.of(session))
                .toCompletableFuture().join().value().getFirst();
        assertEquals(aDraft, pending.submitted().draft());

        var b = open(fixture, session, original.id(), null, fixture.queries(), fixture.drafts(),
                fixture.commands(), fixture.projects(), ui, null);
        assertNotEquals(aDraft, b.draftId());
        b.onDescriptionChanged("B稿");
        assertTrue(b.dirty());
        assertFalse(b.ownsPending(pending), "同资产不同草稿不得领取原回执");
        var refused = b.recover(pending).toCompletableFuture().join();
        assertEquals(Status.FAILED, refused.status());
        assertEquals(Code.INVALID_ARGUMENT, refused.problem().code());
        assertTrue(b.dirty(), "B 的脏标保持不变");
        assertTrue(b.canSave(), "B 仍可独立保存");
        assertEquals("B稿", b.state().description());
        var afterA = fixture.queries().summary(new Query(session, UUID.randomUUID()), original.id())
                .toCompletableFuture().join().value().current();
        assertEquals(afterA, b.base(), "B 基于当前正式版打开，与 A 的回执无关");
        assertFalse(b.hasPendingUnknown());

        // A still owns and can verify its original key exactly once.
        var lookup = a.verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.OK, lookup.status());
        assertEquals(Status.OK, lookup.value().outcome().status());
        assertFalse(a.hasPendingUnknown());
        assertEquals(2, a.state().versionNumber());
        assertEquals(3, fixture.inspect(session.project()).versions(), "核对不得重复建版");
        var again = a.verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.FAILED, again.status());
        assertEquals(Code.STATE_CONFLICT, again.problem().code());
        assertEquals(3, fixture.inspect(session.project()).versions());
    }

    // [6][7] UNKNOWN period edits (cleared name + new description) survive verification and rebase.
    @Test
    void unknownEditsKeepClearedNameAndRebindNewerDraftUnderNewSequence() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = EditorTestKit.newSettings(fixture, session, org.panelweft.api.Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.commands(), ui, () -> true, null);
        controller.onNameChanged("小安");
        controller.onDescriptionChanged("旧描述");
        ui.fireAll(); // seq 2 staged
        fixture.next("AssetCommandService.save", Injection.LOST_REPLY);
        assertEquals(Status.UNKNOWN, controller.save().toCompletableFuture().join().status());
        assertTrue(controller.hasPendingUnknown());
        assertEquals(3, fixture.inspect(session.project()).versions());

        controller.onNameChanged("");
        controller.onDescriptionChanged("新描述");
        ui.fireAll(); // seq 4 staged with old (null) base
        assertTrue(controller.fieldsEditable(), "待核对期间仍允许编辑表单");
        assertFalse(controller.canSave(), "待核对期间阻止再次正式保存");
        var verify = controller.verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.OK, verify.status());
        assertEquals(Status.OK, verify.value().outcome().status());

        assertFalse(controller.hasPendingUnknown());
        assertEquals("", controller.state().name(), "用户清空的名称不得被旧提交回填");
        assertEquals("新描述", controller.state().description());
        assertNotNull(controller.base());
        assertNotNull(controller.state().baseLinkRevision(), "base 与 linkRevision 必须成对");
        assertEquals(1, controller.state().versionNumber());
        assertTrue(controller.dirty(), "较新输入仍是未保存");
        assertFalse(controller.draftConflict());
        var stored = fixture.drafts().read(new Query(session, UUID.randomUUID()), controller.draftId())
                .toCompletableFuture().join().value().orElseThrow();
        assertTrue(stored.head().sequence() > 4, "改绑后的较新输入使用有效新序号");
        assertEquals(controller.base(), stored.head().base());
        assertEquals("", ((AssetEdit) stored.edit()).name());
        assertEquals("新描述", ((TextContent) ((AssetEdit) stored.edit()).content()).text());
        assertEquals(3, fixture.inspect(session.project()).versions(), "核对只应用不增版");

        var blocked = controller.save().toCompletableFuture().join();
        assertEquals(Status.FAILED, blocked.status());
        assertEquals(Code.INVALID_ARGUMENT, blocked.problem().code());
        assertEquals("name", blocked.problem().location());
        controller.onNameChanged("小安改");
        var saved = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status(), "改绑后可继续正常保存");
        assertEquals(4, fixture.inspect(session.project()).versions());
        assertEquals(2, controller.state().versionNumber());
    }

    // [5][14] Key apply failure keeps original key, no ACK; retry applies once; duplicate verify no second apply.
    @Test
    void criticalApplyFailureKeepsPendingAndRetriesWithoutNewWrite() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var queries = new ToggleFailQueries(fixture.queries());
        var projects = new ToggleFailProjects(fixture.projects());
        var controller = SettingsEditorController.newDraft(session, org.panelweft.api.Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), queries, fixture.drafts(), fixture.commands(), projects,
                ui, () -> true, null);
        controller.onNameChanged("小安");
        controller.onDescriptionChanged("圆形");
        queries.failNextDetail = true; // detail read after a committed first save fails
        var failedApply = controller.save().toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, failedApply.status());
        assertTrue(controller.hasPendingUnknown(), "关键绑定失败必须保留原键");
        assertNull(controller.base(), "失败的详情读取不得半写 base");
        assertNull(controller.state().baseLinkRevision());
        assertEquals(3, fixture.inspect(session.project()).versions(), "服务端实际已提交一版");
        assertEquals(0, projects.ackCalls, "应用未完成不得确认交付");
        assertEquals(1, fixture.projects().pending(java.util.Optional.of(session))
                .toCompletableFuture().join().value().size());
        assertFalse(controller.canSave());

        var retried = controller.verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.OK, retried.status());
        assertEquals(Status.OK, retried.value().outcome().status());
        assertFalse(controller.hasPendingUnknown());
        assertNotNull(controller.base());
        assertNotNull(controller.state().baseLinkRevision(), "base 与 linkRevision 成对");
        assertEquals(1, controller.state().versionNumber());
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
        assertEquals(1, projects.ackCalls, "应用完成后只确认一次");
        assertTrue(fixture.projects().pending(java.util.Optional.of(session))
                .toCompletableFuture().join().value().isEmpty());
        assertEquals(3, fixture.inspect(session.project()).versions());

        controller.onDescriptionChanged("菱形");
        var next = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, next.status(), "恢复后后续输入可正常保存");
        assertEquals(4, fixture.inspect(session.project()).versions());
    }

    // [5] Summary-only failure degrades the count but still applies and acknowledges the binding.
    @Test
    void summaryOnlyFailureStillAppliesBinding() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var queries = new ToggleFailQueries(fixture.queries());
        var projects = new ToggleFailProjects(fixture.projects());
        var controller = SettingsEditorController.newDraft(session, org.panelweft.api.Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), queries, fixture.drafts(), fixture.commands(), projects,
                ui, () -> true, null);
        controller.onNameChanged("小安");
        queries.failNextSummary = true;
        var saved = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status());
        assertFalse(controller.hasPendingUnknown());
        assertNotNull(controller.base());
        assertNotNull(controller.state().baseLinkRevision());
        assertEquals(1, projects.ackCalls);
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
    }

    // [8][14] A write future that completes exceptionally after committing is UNKNOWN, not FAILED;
    // concurrent verification while applying must not start a second application.
    @Test
    void writeFutureExceptionBecomesUnknownAndConcurrentVerifyAppliesOnce() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var commands = new ExceptionalSaveCommands(fixture.commands());
        var controller = SettingsEditorController.newDraft(session, org.panelweft.api.Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.queries(), fixture.drafts(), commands,
                fixture.projects(), ui, () -> true, null);
        controller.onNameChanged("小安");
        commands.failNextSave = true;
        var result = controller.save().toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, result.status(), "等待中断不能判定为确定失败");
        assertTrue(controller.hasPendingUnknown());
        assertFalse(controller.canSave());
        assertEquals(1, commands.saveCalls);
        assertEquals(3, fixture.inspect(session.project()).versions(), "写入实际已提交");

        var blocked = controller.save().toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, blocked.status());
        assertEquals(1, commands.saveCalls, "未核对前不得换号重提");

        // Concurrent verify: two calls while detail read is held share one application.
        var delayed = new DelayedDetailQueries(fixture.queries());
        var concurrent = SettingsEditorController.newDraft(session, org.panelweft.api.Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), delayed, fixture.drafts(), fixture.commands(),
                fixture.projects(), ui, () -> true, null);
        concurrent.onNameChanged("小北");
        fixture.next("AssetCommandService.save", Injection.LOST_REPLY);
        assertEquals(Status.UNKNOWN, concurrent.save().toCompletableFuture().join().status());
        delayed.holdNextDetail();
        var first = concurrent.verifyUnknown();
        assertEquals(1, delayed.heldCount());
        var second = concurrent.verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.OK, second.status(), "应用进行中的重复核对复用原查询结果");
        assertEquals(Status.OK, second.value().outcome().status());
        assertEquals(1, delayed.heldCount(), "不得发起第二组详情读取");
        delayed.releaseNext();
        assertEquals(Status.OK, first.toCompletableFuture().join().status());
        assertEquals(1, concurrent.state().versionNumber());
        assertFalse(concurrent.hasPendingUnknown());
        assertEquals(4, fixture.inspect(session.project()).versions(), "只新增一版");

        var resolved = controller.verifyUnknown().toCompletableFuture().join();
        assertEquals(Status.OK, resolved.status());
        assertFalse(controller.hasPendingUnknown());
        assertEquals(1, controller.state().versionNumber());
    }

    // [13] Acknowledgement failure stays retryable and never re-applies or writes a new version.
    @Test
    void ackFailureIsRetryableWithoutReapplying() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var projects = new ToggleFailProjects(fixture.projects());
        var controller = SettingsEditorController.newDraft(session, org.panelweft.api.Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.queries(), fixture.drafts(), fixture.commands(),
                projects, ui, () -> true, null);
        controller.onNameChanged("小安");
        projects.failNextAcks = 1;
        var saved = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, saved.status());
        assertTrue(controller.hasPendingAck());
        assertEquals(1, projects.ackCalls);
        assertEquals(1, fixture.projects().pending(java.util.Optional.of(session))
                .toCompletableFuture().join().value().size());
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
        assertFalse(controller.dirty());
        assertEquals(1, controller.state().versionNumber());

        var retried = controller.retryAcknowledge().toCompletableFuture().join();
        assertEquals(Status.OK, retried.status());
        assertFalse(controller.hasPendingAck());
        assertEquals(2, projects.ackCalls);
        assertEquals(3, fixture.inspect(session.project()).versions(), "重试只确认交付，不再建版");
        assertTrue(fixture.projects().pending(java.util.Optional.of(session))
                .toCompletableFuture().join().value().isEmpty());
        assertEquals(1, controller.state().versionNumber());
        var noop = controller.retryAcknowledge().toCompletableFuture().join();
        assertEquals(Status.OK, noop.status());
        assertEquals(2, projects.ackCalls);
    }

    // [3] Reload must check discard result and freeze the confirmed snapshot; newer edits abort reload.
    @Test
    void reloadHonorsDiscardFailureAndAbortsWhenNewInputArrives() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = linYao(fixture, session);
        var v1 = original.current();
        var ui = new ManualUiScheduler();
        var drafts = new ToggleFailDrafts(fixture.drafts());
        var controller = open(fixture, session, original.id(), null, fixture.queries(), drafts,
                fixture.commands(), fixture.projects(), ui, null);
        var v2 = EditorTestKit.reviseText(fixture, session, v1, org.panelweft.api.Kind.CHARACTER,
                "林遥", "菱形", 0);
        controller.onDescriptionChanged("本地改");
        assertEquals(Status.CHECK, controller.save().toCompletableFuture().join().status());
        drafts.failNextDiscard = true;
        var failed = controller.reloadFrom(v2).toCompletableFuture().join();
        assertEquals(Status.FAILED, failed.status());
        assertEquals("本地改", controller.state().description(), "放弃失败不得替换表单");
        assertTrue(controller.dirty());
        assertNotNull(controller.pendingCheck());
        assertEquals(3, fixture.inspect(session.project()).versions());

        // Hold the detail read, type a new description, then release: the reload is stale.
        var delayed = new DelayedDetailQueries(fixture.queries());
        var drafts2 = new ToggleFailDrafts(fixture.drafts());
        var controller2 = open(fixture, session, original.id(), null, delayed, drafts2,
                fixture.commands(), fixture.projects(), ui, null);
        var v3 = EditorTestKit.reviseText(fixture, session, v2, org.panelweft.api.Kind.CHARACTER,
                "林遥", "三角", 0);
        controller2.onDescriptionChanged("本地二改");
        assertEquals(Status.CHECK, controller2.save().toCompletableFuture().join().status());
        delayed.holdNextDetail();
        var pendingReload = controller2.reloadFrom(v3);
        assertEquals(1, delayed.heldCount());
        controller2.onDescriptionChanged("重载中又改");
        delayed.releaseNext();
        var aborted = pendingReload.toCompletableFuture().join();
        assertEquals(Status.FAILED, aborted.status());
        assertEquals(Code.STATE_CONFLICT, aborted.problem().code());
        assertEquals("重载中又改", controller2.state().description());
        assertTrue(controller2.dirty());
        assertEquals(4, fixture.inspect(session.project()).versions());
        assertEquals(0, drafts2.discardCalls, "输入已变化时不得发起放弃");

        // Two reloads in reverse completion order: only the current request may apply.
        delayed.holdNextDetail();
        var first = controller2.reloadFrom(v3);
        delayed.holdNextDetail();
        var second = controller2.reloadFrom(v3);
        assertEquals(2, delayed.heldCount());
        delayed.releaseLast();
        assertEquals(Status.OK, second.toCompletableFuture().join().status());
        assertEquals("三角", controller2.state().description());
        assertFalse(controller2.dirty());
        delayed.releaseNext();
        assertEquals(Status.FAILED, first.toCompletableFuture().join().status());
        assertEquals("三角", controller2.state().description(), "迟到的旧重载不得覆盖");
    }

    // [4] UI callbacks run through UiScheduler; a late worker completion before drain never touches state.
    @Test
    void backgroundCompletionOnlyUpdatesStateOnUiQueue() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new QueuedUiScheduler();
        var delayed = new DelayedDetailQueries(fixture.queries());
        var asyncThread = new AtomicReference<Thread>();
        var listenerThread = new AtomicReference<Thread>();
        var listenerCalls = new java.util.concurrent.atomic.AtomicInteger();
        var controller = SettingsEditorController.newDraft(session, org.panelweft.api.Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), delayed, fixture.drafts(), fixture.commands(),
                fixture.projects(), ui, () -> true, () -> {
                    listenerCalls.incrementAndGet();
                    listenerThread.set(Thread.currentThread());
                });
        controller.onNameChanged("小安");
        delayed.holdNextDetail();
        var save = controller.save();
        ui.drain(); // save result applied on UI thread, detail read is still held
        assertTrue(controller.saving() || controller.saveStatus() == SaveStatus.AWAITING_VERIFY
                || controller.base() == null);
        assertEquals(0, listenerCalls.get() - listenerCalls.get(), 0);
        int before = listenerCalls.get();
        String nameBefore = controller.state().name();
        QueuedUiScheduler.awaitBackground(() -> {
            asyncThread.set(Thread.currentThread());
            delayed.releaseNext();
        });
        assertNotEquals(asyncThread.get(), Thread.currentThread());
        assertEquals(before, listenerCalls.get(), "后台完成不得直接触发监听器");
        assertEquals(nameBefore, controller.state().name());
        ui.drain();
        assertEquals(Thread.currentThread(), listenerThread.get(), "监听器只在 UI 队列线程执行");
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
        assertNotNull(controller.base());
        assertEquals(1, controller.state().versionNumber());
        assertEquals(Status.OK, save.toCompletableFuture().join().status());
    }

    // [16] Rebase requires the preview; editing invalidates the preview; comparison is visible.
    @Test
    void previewInvalidatedByNewEditBeforeRebase() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = linYao(fixture, session);
        var v1 = original.current();
        var ui = new ManualUiScheduler();
        var controller = open(fixture, session, original.id(), null, fixture.queries(), fixture.drafts(),
                fixture.commands(), fixture.projects(), ui, null);
        var v2 = EditorTestKit.reviseText(fixture, session, v1, org.panelweft.api.Kind.CHARACTER,
                "林遥", "菱形", 0);
        controller.onDescriptionChanged("圆形改菱形");
        assertEquals(Status.CHECK, controller.save().toCompletableFuture().join().status());
        assertEquals(Status.OK, controller.loadRebasePreview().toCompletableFuture().join().status());
        assertTrue(controller.rebaseReady());
        assertTrue(controller.rebaseComparisonText().contains("菱形"));
        controller.onDescriptionChanged("再改一下");
        assertFalse(controller.rebaseReady(), "比较后继续编辑必须使预览失效");
        var blocked = controller.rebaseAndSave().toCompletableFuture().join();
        assertEquals(Status.FAILED, blocked.status());
        assertEquals(Code.STATE_CONFLICT, blocked.problem().code());
        assertEquals(3, fixture.inspect(session.project()).versions(), "确认前零新增写");
        assertEquals(Status.CHECK, controller.save().toCompletableFuture().join().status());
        assertEquals(Status.OK, controller.loadRebasePreview().toCompletableFuture().join().status());
        var rebased = controller.rebaseAndSave().toCompletableFuture().join();
        assertEquals(Status.OK, rebased.status());
        assertEquals(4, fixture.inspect(session.project()).versions());
        assertEquals("再改一下", controller.state().description());
    }

    // [17] Official source note is backfilled; reload clears stale local change notes.
    @Test
    void sourceNoteRoundTripAndReloadClearsChangeNote() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = EditorTestKit.newSettings(fixture, session, org.panelweft.api.Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.commands(), ui, () -> true, null);
        controller.onNameChanged("小安");
        controller.onDescriptionChanged("圆形");
        controller.onSourceNoteChanged("样稿");
        controller.onChangeNoteChanged("首稿");
        assertEquals(Status.OK, controller.save().toCompletableFuture().join().status());
        var saved = controller.base();
        var detail = fixture.queries().detail(new Query(session, UUID.randomUUID()), saved)
                .toCompletableFuture().join().value();
        assertEquals("样稿", detail.info().sourceNote());
        assertEquals("首稿", detail.info().changeNote());

        // Reopen: official source note is shown, per-save change note starts empty.
        var reopened = open(fixture, session, controller.assetId(), null, fixture.queries(),
                fixture.drafts(), fixture.commands(), fixture.projects(), ui, null);
        assertEquals("样稿", reopened.state().sourceNote());
        assertEquals("", reopened.state().changeNote());
        reopened.onDescriptionChanged("菱形");
        assertEquals(Status.OK, reopened.save().toCompletableFuture().join().status());
        var v2 = reopened.base();
        var detail2 = fixture.queries().detail(new Query(session, UUID.randomUUID()), v2)
                .toCompletableFuture().join().value();
        assertEquals("样稿", detail2.info().sourceNote(), "未修改的来源备注不得丢失");
        assertNull(detail2.info().changeNote(), "本次未填变更说明应为空");

        // Conflict + reload drops local notes and takes the official version's note.
        reopened.onDescriptionChanged("本地");
        reopened.onSourceNoteChanged("本地来源");
        reopened.onChangeNoteChanged("本地变更");
        EditorTestKit.reviseText(fixture, session, v2, org.panelweft.api.Kind.CHARACTER,
                "小安", "三角", 0, "新版样稿");
        assertEquals(Status.CHECK, reopened.save().toCompletableFuture().join().status());
        var change = reopened.pendingCheck().problem().differences().getFirst().current();
        assertEquals(Status.OK, reopened.reloadFrom(change).toCompletableFuture().join().status());
        assertEquals("三角", reopened.state().description());
        assertEquals("新版样稿", reopened.state().sourceNote());
        assertEquals("", reopened.state().changeNote());
    }

    // [11] Existing reference-image links keep their complete Link (position + note) across save and draft restore.
    @Test
    void referenceImageNotesAndPositionsSurviveSaveAndDraftRestore() throws Exception {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var image = importImage(fixture, session, png("ref.png"), "参考图");
        var links = List.of(
                new Link(image, Use.REFERENCE_IMAGE, "ref-1", "主参考", null, null),
                new Link(image, Use.REFERENCE_IMAGE, "ref-2", "服装参考", null, null));
        var draft = new DraftId(UUID.randomUUID());
        var seed = new AssetEdit(org.panelweft.api.Kind.CHARACTER, null, null, "甲",
                new TextContent("描述", "", ""), links, null, null, null);
        var mark = new org.panelweft.api.DraftMark(draft, 1);
        fixture.drafts().put(session, mark, seed).toCompletableFuture().join();
        var saved = fixture.commands().save(new org.panelweft.api.Write(session,
                new org.panelweft.api.OperationId(UUID.randomUUID()), null, mark, null), seed)
                .toCompletableFuture().join();
        assertEquals(Status.OK, saved.status());
        var v1 = saved.value().versions().getFirst().saved();

        var controller = open(fixture, session, v1.asset(), null, fixture.queries(), fixture.drafts(),
                fixture.commands(), fixture.projects(), ui, null);
        assertEquals(2, controller.state().references().size());
        controller.onDescriptionChanged("新描述");
        assertEquals(Status.OK, controller.save().toCompletableFuture().join().status());
        var v2 = fixture.queries().detail(new Query(session, UUID.randomUUID()), controller.base())
                .toCompletableFuture().join().value();
        assertEquals(2, v2.effective().size());
        assertEquals("主参考", v2.effective().get(0).note());
        assertEquals("ref-1", v2.effective().get(0).position());
        assertEquals("服装参考", v2.effective().get(1).note());
        assertEquals("ref-2", v2.effective().get(1).position());

        // Draft restore path: only text changed, references come from the draft's full Link.
        controller.onDescriptionChanged("草稿描述");
        ui.fireAll();
        var draftId = controller.draftId();
        var restored = EditorTestKit.openDraft(fixture, session, draftId, fixture.commands(),
                ui, () -> true, null);
        restored.loading().toCompletableFuture().join();
        assertEquals(2, restored.state().references().size());
        restored.onDescriptionChanged("恢复后再改");
        assertEquals(Status.OK, restored.save().toCompletableFuture().join().status());
        var v3 = fixture.queries().detail(new Query(session, UUID.randomUUID()), restored.base())
                .toCompletableFuture().join().value();
        assertEquals(2, v3.effective().size());
        assertEquals("主参考", v3.effective().get(0).note());
        assertEquals("服装参考", v3.effective().get(1).note());
    }

    // [27] Duplicate-name prompt distinguishes new archive from appending to an existing asset.
    @Test
    void duplicatePromptExplainsActualTarget() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var fresh = EditorTestKit.newSettings(fixture, session, org.panelweft.api.Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.commands(), ui, () -> true, null);
        fresh.onNameChanged("林遥");
        var freshCheck = fresh.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, freshCheck.status());
        String freshText = SettingsEditorPane.describeConflict(fresh.pendingCheck());
        assertTrue(freshText.contains("新建独立档案"), freshText);

        var original = linYao(fixture, session);
        var editing = open(fixture, session, original.id(), null, fixture.queries(), fixture.drafts(),
                fixture.commands(), fixture.projects(), ui, null);
        // Rename 林遥 to a duplicate name of a fresh character (first create "乙")
        var second = EditorTestKit.newSettings(fixture, session, org.panelweft.api.Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.commands(), ui, () -> true, null);
        second.onNameChanged("乙");
        assertEquals(Status.OK, second.save().toCompletableFuture().join().status());
        editing.onNameChanged("乙");
        var existingCheck = editing.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, existingCheck.status());
        String existingText = SettingsEditorPane.describeConflict(editing.pendingCheck());
        assertTrue(existingText.contains("追加同名版本"), existingText);
        assertTrue(existingText.contains(EditorText.shortId(original.id().value())), existingText);
        var confirmed = editing.confirmDuplicate().toCompletableFuture().join();
        assertEquals(Status.OK, confirmed.status());
        assertEquals(original.id(), editing.assetId(), "已有资产重名确认后仍给原资产续版");
        assertEquals(2, editing.state().versionNumber());
        assertEquals(4, fixture.inspect(session.project()).versions(), "三个角色加一次续版");
    }

    // [27] Same-ref reference revision change is explained and shown.
    @Test
    void sameRefConflictTextMentionsReferenceRevision() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = EditorTestKit.newSettings(fixture, session, org.panelweft.api.Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.commands(), ui, () -> true, null);
        controller.onNameChanged("小安");
        var ref = new Ref(new AssetId(UUID.randomUUID()), new org.panelweft.api.VersionId(UUID.randomUUID()));
        var problem = EditorResults.problem(Code.VERSION_CONFLICT, "冲突", null);
        var conflict = new Problem(Code.VERSION_CONFLICT, "冲突", null, UUID.randomUUID(), List.of(),
                List.of(new org.panelweft.api.Change(ref, ref)), List.of(), List.of(), null);
        var attempt = new SaveAttempt(new org.panelweft.api.OperationId(UUID.randomUUID()),
                org.panelweft.api.Action.SAVE_ASSET, new org.panelweft.api.DraftMark(controller.draftId(), 1),
                new org.panelweft.api.Write(session, new org.panelweft.api.OperationId(UUID.randomUUID()),
                        null, new org.panelweft.api.DraftMark(controller.draftId(), 1), null),
                new AssetEdit(org.panelweft.api.Kind.CHARACTER, null, null, "小安",
                        new TextContent("", "", ""), List.of(), null, null, null), 1, null);
        String text = SettingsEditorPane.describeConflict(new PendingCheck(conflict, attempt));
        assertTrue(text.contains("引用修订变化"), text);
    }

    // [28] Verification messages distinguish lookup failure, pending, CHECK, FAILED and applying OK.
    @Test
    void verifyMessagesDistinguishOutcomes() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = EditorTestKit.newSettings(fixture, session, org.panelweft.api.Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.commands(), ui, () -> true, null);
        assertEquals("暂时无法查询原保存操作，请保留输入稍后重试",
                SettingsEditorPane.verifyMessage(null, new RuntimeException("x"), controller));
        Result<org.panelweft.api.Lookup> failedOuter = EditorResults.failed(Code.PERSISTENCE_ERROR);
        assertTrue(SettingsEditorPane.verifyMessage(failedOuter, null, controller).contains("暂时无法查询"));
        var pendingLookup = lookupResult(session, new Result<Receipt>(Status.UNKNOWN, null,
                EditorResults.problem(Code.PENDING, "待核对", null)));
        assertTrue(SettingsEditorPane.verifyMessage(pendingLookup,
                null, controller).contains("仍待核对"));
        var checkLookup = lookupResult(session, new Result<Receipt>(Status.CHECK, null,
                EditorResults.problem(Code.VERSION_CONFLICT, "冲突", null)));
        assertTrue(SettingsEditorPane.verifyMessage(checkLookup,
                null, controller).contains("需要核对冲突"));
        var failed = new Result<Receipt>(Status.FAILED, null, EditorResults.problem(Code.PERSISTENCE_ERROR, "失败", null));
        var failedLookup = lookupResult(session, failed);
        assertTrue(SettingsEditorPane.verifyMessage(failedLookup,
                null, controller).contains("确定失败"));
    }

    private static Result<org.panelweft.api.Lookup> lookupResult(org.panelweft.api.Session session,
                                                                 Result<Receipt> outcome) {
        return EditorResults.ok(new org.panelweft.api.Lookup(
                new org.panelweft.api.OpKey(session.project(), org.panelweft.api.Action.SAVE_ASSET,
                        new org.panelweft.api.OperationId(UUID.randomUUID())), outcome));
    }
}

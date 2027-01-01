package org.panelweft.editor;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.panelweft.api.DraftId;
import org.panelweft.api.Kind;
import org.panelweft.api.Status;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.service.NewDraftOpener;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.editor.support.DelayedSaveDouble;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.QueuedUiScheduler;
import org.panelweft.editor.support.RecordingWorkbench;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.editor.ui.LibraryTab;
import org.panelweft.editor.ui.contribution.EditorTabProvider;
import org.panelweft.editor.service.AssetBrowserController;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;

class TabLifecycleTest {
    private static Location editLocation(org.panelweft.api.Session session, DraftId draft) {
        return new Location(View.EDIT, session, null, null, null, draft, null, null, null, null, null, null);
    }

    @Test
    void newDraftEditTabExposesSettingsControllerAndCloseCancelsTimers() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);
        DraftId draft = intents.register(Kind.CHARACTER);
        var tab = (EditTab) provider.create(editLocation(session, draft));
        SettingsEditorController controller = tab.controller();
        assertEquals(Kind.CHARACTER, controller.kind());
        assertFalse(tab.dirty());
        assertTrue(tab.enabled().isEmpty());

        controller.onNameChanged("小安");
        assertTrue(tab.dirty());
        assertTrue(tab.enabled().contains(TabAction.SAVE));
        assertEquals(1, ui.pendingScheduled());
        tab.close();
        tab.close();
        assertEquals(0, ui.pendingScheduled(), "关闭标签释放定时器且不触发保存");
        assertEquals(2, fixture.inspect(session.project()).versions(), "关闭不写正式数据");
    }

    @Test
    void projectLeaveCleansOnlyAnUntouchedPlaceholderBeforeSessionClose() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var intents = new NewDraftIntentCache();
        var drafts = new org.panelweft.editor.support.ToggleFailDrafts(fixture.drafts());
        var services = new org.panelweft.editor.app.EditorServices(fixture.projects(), fixture.queries(),
                fixture.commands(), fixture.structures(), drafts, fixture.resources(), fixture.dependencies(),
                fixture.plans(), fixture.tasks(), fixture.events());
        var provider = new EditorTabProvider(services, workbench, intents, new ManualUiScheduler());
        var opener = new NewDraftOpener(drafts, workbench, intents);
        var draft = EditorTestKit.join(opener.openSettings(session, Kind.CHARACTER));
        var tab = (EditTab) provider.create(workbench.opened.getLast());
        drafts.failNextDiscard = true;
        assertEquals(Status.FAILED, tab.cleanupPlaceholder().toCompletableFuture().join().status());
        assertTrue(tab.controller().isUntouchedPlaceholder());
        assertEquals(Status.OK, tab.cleanupPlaceholder().toCompletableFuture().join().status());
        assertTrue(EditorTestKit.join(drafts.read(new org.panelweft.api.Query(session, UUID.randomUUID()), draft)).isEmpty());
        assertEquals(Status.OK, tab.cleanupPlaceholder().toCompletableFuture().join().status());
        tab.close();
        assertEquals(2, drafts.discardCalls, "成功清理后不得二次丢弃草稿");
    }

    @Test
    void typingWhileRemovingAPlaceholderRevokesLeaveAndPreservesTheNewDraft() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new QueuedUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);
        var opener = new NewDraftOpener(fixture.drafts(), workbench, intents);
        var draft = EditorTestKit.join(opener.openSettings(session, Kind.SCENE));
        var tab = (EditTab) provider.create(workbench.opened.getLast());
        ui.drain();
        var cleanup = tab.cleanupPlaceholder().toCompletableFuture();
        assertFalse(cleanup.isDone());
        tab.controller().onNameChanged("午夜车站");
        ui.fireTimers();
        assertEquals(Status.FAILED, cleanup.join().status());
        assertTrue(tab.dirty());
        var stored = EditorTestKit.join(fixture.drafts().read(new org.panelweft.api.Query(session, UUID.randomUUID()), draft));
        assertEquals(1, stored.orElseThrow().head().sequence());
        assertEquals("午夜车站", ((org.panelweft.api.AssetEdit) stored.orElseThrow().edit()).name());
        tab.close();
    }

    @Test
    void closedEditTabDropsLateSaveResponseAndDoesNotAcknowledge() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var delayed = new DelayedSaveDouble(fixture.commands());
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture, delayed), workbench, intents, ui);
        DraftId draft = intents.register(Kind.PROP);
        var tab = (EditTab) provider.create(editLocation(session, draft));
        tab.controller().onNameChanged("旧钥匙");
        delayed.holdNextSave();
        tab.controller().save();
        assertEquals(1, delayed.heldCount());
        tab.close();

        delayed.releaseNext(); // the delegate commits v1, but the tab is gone
        assertEquals(3, fixture.inspect(session.project()).versions());
        assertEquals(1, fixture.projects().pending(Optional.of(session)).toCompletableFuture().join().value().size(),
                "关闭后的迟到结果不落实也不确认交付");
        assertNull(tab.controller().base(), "关闭后回调零写");
        assertEquals(0, ui.pendingScheduled());
    }

    @Test
    void editTabLeaveConsentRejectsStaleSequenceAndDiscardClearsDraft() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);
        DraftId draft = intents.register(Kind.SCENE);
        var tab = (EditTab) provider.create(editLocation(session, draft));
        tab.controller().onNameChanged("雨夜车站");
        ui.fireAll();
        var draftId = tab.controller().draftId();

        assertEquals(Leave.DISCARD, tab.requestLeave().toCompletableFuture().join().value());
        tab.controller().onDescriptionChanged("雨棚");
        var stale = tab.discardConfirmed().toCompletableFuture().join();
        assertEquals(Status.FAILED, stale.status());
        assertEquals(org.panelweft.api.Code.STATE_CONFLICT, stale.problem().code());
        assertTrue(tab.dirty(), "旧同意不丢弃新输入");

        assertEquals(Leave.DISCARD, tab.requestLeave().toCompletableFuture().join().value());
        var discarded = tab.discardConfirmed().toCompletableFuture().join();
        assertEquals(Status.OK, discarded.status());
        assertFalse(tab.dirty());
        assertTrue(fixture.drafts().read(new org.panelweft.api.Query(session, UUID.randomUUID()), draftId)
                .toCompletableFuture().join().value().isEmpty());
        tab.close();
    }

    @Test
    void keepDraftWaitsForAutosaveAndDoesNotApproveLaterTyping() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), new RecordingWorkbench(), intents, ui);
        var draft = intents.register(Kind.CHARACTER);
        var tab = (EditTab) provider.create(editLocation(session, draft));
        fixture.next("DraftService.put", Injection.HOLD);
        tab.controller().onNameChanged("旧稿");
        ui.fireAll();
        tab.controller().onNameChanged("暂存稿");
        var saved = tab.keepDraft().toCompletableFuture();
        assertFalse(saved.isDone());
        fixture.deliver(draft.value());
        assertEquals(Status.OK, saved.join().status());
        assertTrue(tab.dirty());
        assertEquals(tab.sequence(), tab.controller().drafts().lastAckedSequence());
        fixture.next("DraftService.put", Injection.HOLD);
        tab.controller().onNameChanged("准备关闭");
        var stale = tab.keepDraft().toCompletableFuture();
        tab.controller().onNameChanged("再次输入");
        fixture.deliver(draft.value());
        assertEquals(Status.FAILED, stale.join().status());
        assertTrue(tab.dirty());
        assertEquals("再次输入", tab.controller().state().name());
        assertEquals(Status.OK, tab.keepDraft().toCompletableFuture().join().status());
        tab.close();
        var reopened = (EditTab) provider.create(editLocation(session, draft));
        assertEquals("再次输入", reopened.controller().state().name());
        assertTrue(reopened.dirty());
        assertEquals(2, fixture.inspect(session.project()).versions());
        reopened.close();
    }

    @Test
    void failedDraftFlushDoesNotAuthorizeCloseOrDiscardInput() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var drafts = new org.panelweft.editor.support.ToggleFailDrafts(fixture.drafts());
        var services = new org.panelweft.editor.app.EditorServices(fixture.projects(), fixture.queries(),
                fixture.commands(), fixture.structures(), drafts, fixture.resources(), fixture.dependencies(),
                fixture.plans(), fixture.tasks(), fixture.events());
        var provider = new EditorTabProvider(services, new RecordingWorkbench(), intents, ui);
        var tab = (EditTab) provider.create(editLocation(session, intents.register(Kind.SCENE)));
        tab.controller().onNameChanged("保留输入");
        drafts.failNextPut = true;
        assertEquals(Status.FAILED, tab.keepDraft().toCompletableFuture().join().status());
        assertTrue(tab.dirty());
        assertEquals("保留输入", tab.controller().state().name());
        assertEquals(0, drafts.discardCalls);
        assertEquals(Status.OK, tab.keepDraft().toCompletableFuture().join().status());
        tab.close();
    }

    @Test
    void editTabUnknownSaveBlocksLeaveAndDiscard() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);
        DraftId draft = intents.register(Kind.CHARACTER);
        var tab = (EditTab) provider.create(editLocation(session, draft));
        tab.controller().onNameChanged("小安");
        fixture.next("AssetCommandService.save", Injection.LOST_REPLY);
        assertEquals(Status.UNKNOWN, tab.controller().save().toCompletableFuture().join().status());
        var operation = fixture.projects().pending(Optional.of(session)).toCompletableFuture().join().value().getFirst();
        assertTrue(tab.ownsPending(operation));
        assertEquals(Status.FAILED, tab.keepDraft().toCompletableFuture().join().status());
        assertTrue(tab.dirty());
        assertTrue(tab.enabled().isEmpty(), "待核对期间保存入口禁用");
        assertEquals(Leave.CANCEL, tab.requestLeave().toCompletableFuture().join().value());
        assertEquals(Status.FAILED, tab.discardConfirmed().toCompletableFuture().join().status());
        assertEquals(Status.OK, tab.controller().verifyUnknown().toCompletableFuture().join().status());
        assertFalse(tab.ownsPending(operation));
        tab.close();
    }

    @Test
    void restoredSettingsCannotSaveKeepOrDiscardBeforePendingScanSucceeds() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var projects = new org.panelweft.editor.support.ProjectFlowDouble();
        var services = new org.panelweft.editor.app.EditorServices(projects, fixture.queries(),
                fixture.commands(), fixture.structures(), fixture.drafts(), fixture.resources(), fixture.dependencies(),
                fixture.plans(), fixture.tasks(), fixture.events());
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(services, new RecordingWorkbench(), intents, ui);
        var route = editLocation(session, intents.register(Kind.CHARACTER));
        var first = (EditTab) provider.create(route);
        first.controller().onNameChanged("小安");
        ui.fireAll();
        first.close();

        projects.heldPending = new java.util.concurrent.CompletableFuture<>();
        var restored = (EditTab) provider.create(route);
        assertFalse(restored.ready());
        assertTrue(restored.leaveBlocked());
        assertTrue(restored.enabled().isEmpty());
        assertEquals(Status.FAILED, restored.execute(TabAction.SAVE).toCompletableFuture().join().status());
        assertEquals(Status.FAILED, restored.keepDraft().toCompletableFuture().join().status());
        assertEquals(Leave.CANCEL, restored.requestLeave().toCompletableFuture().join().value());
        assertEquals(Status.FAILED, restored.discardConfirmed().toCompletableFuture().join().status());
        projects.heldPending.complete(org.panelweft.editor.service.EditorResults.failed(
                org.panelweft.api.Code.PERSISTENCE_ERROR));
        assertFalse(restored.ready());
        assertTrue(restored.enabled().isEmpty());
        projects.heldPending = null;
        restored.activate(route);
        assertTrue(restored.ready());
        assertTrue(restored.enabled().contains(TabAction.SAVE));
        assertEquals("小安", restored.controller().state().name());
        assertEquals(2, fixture.inspect(session.project()).versions());
        restored.close();
    }

    @Test
    void reopeningByDraftLocationRecoversPendingSaveFromOriginalKey() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);
        DraftId draft = intents.register(Kind.CHARACTER);
        var first = (EditTab) provider.create(editLocation(session, draft));
        first.controller().onNameChanged("小安");
        first.controller().onDescriptionChanged("圆形");
        fixture.next("AssetCommandService.save", Injection.LOST_REPLY);
        assertEquals(Status.UNKNOWN, first.controller().save().toCompletableFuture().join().status());
        first.close();

        var session2 = fixture.reopen(session.project());
        var reopened = (EditTab) provider.create(editLocation(session2, draft));
        SettingsEditorController controller = reopened.controller();
        assertEquals("小安", controller.state().name());
        assertEquals("圆形", controller.state().description());
        assertEquals(1, controller.state().versionNumber());
        assertFalse(reopened.dirty());
        assertEquals(org.panelweft.editor.model.SaveStatus.SAVED, controller.saveStatus());
        assertNotNull(reopened.location().asset(), "首存后 EditTab 的 Location 指向正式资产");
        assertEquals(controller.assetId(), reopened.location().asset());
        assertNull(reopened.location().draft());
        assertTrue(fixture.projects().pending(Optional.of(session2)).toCompletableFuture().join().value().isEmpty());
        assertEquals(3, fixture.inspect(session.project()).versions());
        reopened.close();
    }

    @Test
    void openingByAssetAndDraftRestoresTheDraftInsteadOfOfficialCurrent() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);
        var batch = fixture.queries().search(
                new org.panelweft.api.Window(new org.panelweft.api.Query(session, UUID.randomUUID()), 0, 10, null),
                AssetBrowserController.filter(Kind.CHARACTER, null, org.panelweft.api.Purpose.MANAGE, false))
                .toCompletableFuture().join().value();
        var summary = batch.items().getFirst();

        var editing = (EditTab) provider.create(new Location(View.EDIT, session, summary.id(),
                summary.current(), null, null, null, null, null, null, null, null));
        editing.controller().onDescriptionChanged("草稿里的改动");
        ui.fireAll();
        var draftId = editing.controller().draftId();
        editing.close();

        // The project page draft menu opens an existing-asset draft as asset + draft, exact null.
        var restored = (EditTab) provider.create(new Location(View.EDIT, session, summary.id(),
                null, null, draftId, null, null, null, null, null, null));
        assertEquals(draftId, restored.controller().draftId());
        assertEquals("草稿里的改动", restored.controller().state().description());
        assertEquals(summary.current(), restored.controller().base());
        assertTrue(restored.dirty(), "恢复草稿仍标未保存");
        restored.close();
    }

    @Test
    void planStepEditLocationOpensWithBlockedHandoffWhenPlanIsUnavailable() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);
        var batch = fixture.queries().search(
                new org.panelweft.api.Window(new org.panelweft.api.Query(session, UUID.randomUUID()), 0, 10, null),
                AssetBrowserController.filter(Kind.CHARACTER, null, org.panelweft.api.Purpose.MANAGE, false))
                .toCompletableFuture().join().value();
        var summary = batch.items().getFirst();
        var target = new Location(View.EDIT, session, summary.id(), summary.current(), null, null,
                null, null, null, null, UUID.randomUUID(), UUID.randomUUID());
        var tab = (EditTab) provider.create(target);
        assertNotNull(tab.handoff());
        assertEquals(org.panelweft.editor.model.PlanMode.BLOCKED, tab.handoff().mode(),
                "计划读取失败时阻断保存但保留查看/暂存");
        assertNotNull(tab.controller());
        tab.controller().onNameChanged("小安");
        assertTrue(tab.enabled().isEmpty(), "计划上下文不可保存时不开放保存，避免绕过 Write.step");
        var blocked = tab.execute(TabAction.SAVE).toCompletableFuture().join();
        assertEquals(Status.FAILED, blocked.status());
        assertEquals(org.panelweft.api.Code.STATE_CONFLICT, blocked.problem().code());
        tab.chooseLeave(Leave.CANCEL);
        assertEquals(Leave.CANCEL, tab.requestLeave().toCompletableFuture().join().value());
        tab.close();
    }

    @Test
    void libraryTabKeepsViewLevelLocationAndSelectsActivateTarget() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);
        var target = new Location(View.LIBRARY, session, null, null, null, null, null, null, null, null, null, null);
        var tab = (LibraryTab) provider.create(target);
        tab.controller().reload(AssetBrowserController.filter(null, null,
                org.panelweft.api.Purpose.MANAGE, false));
        var summary = tab.controller().search().items().getFirst();
        tab.controller().select(summary.id());
        assertNotNull(tab.controller().detail().detail());
        assertNull(tab.location().asset(), "资料库标签保持视图级定位，导航可复用同一标签");

        tab.activate(new Location(View.LIBRARY, session, summary.id(), null, null, null,
                null, null, null, null, null, null));
        assertEquals(summary.id(), tab.controller().detail().asset());
        tab.close();
    }
}

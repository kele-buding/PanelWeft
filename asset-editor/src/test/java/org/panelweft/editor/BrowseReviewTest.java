package org.panelweft.editor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.Event;
import org.panelweft.api.Kind;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.TextContent;
import org.panelweft.api.Topic;
import org.panelweft.api.Unit;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.model.LoadPhase;
import org.panelweft.editor.service.AssetBrowserController;
import org.panelweft.editor.service.NewDraftOpener;
import org.panelweft.editor.support.DelayedDetailQueries;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.RecordingWorkbench;
import org.panelweft.editor.support.ToggleFailQueries;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.editor.ui.LibraryTab;
import org.panelweft.editor.ui.contribution.EditorTabProvider;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;

/** Regression tests for the 2026-12-28 PR #18 review (library/versions/routing/recovery). */
class BrowseReviewTest {
    private static Location edit(org.panelweft.api.Session session, AssetId asset, Ref exact, DraftId draft) {
        return new Location(View.EDIT, session, asset, exact, null, draft, null, null,
                null, null, null, null);
    }

    private static Location library(org.panelweft.api.Session session) {
        return new Location(View.LIBRARY, session, null, null, null, null, null, null,
                null, null, null, null);
    }

    private static EditorServices services(InMemoryContractFixture fixture,
                                           org.panelweft.api.AssetQueryService queries) {
        return new EditorServices(fixture.projects(), queries, fixture.commands(), fixture.structures(),
                fixture.drafts(), fixture.resources(), fixture.dependencies(), fixture.plans(),
                fixture.tasks(), fixture.events());
    }

    private static org.panelweft.api.Summary character(InMemoryContractFixture fixture,
                                                       org.panelweft.api.Session session) {
        return fixture.queries().search(new org.panelweft.api.Window(new Query(session, UUID.randomUUID()),
                        0, 10, null), AssetBrowserController.filter(Kind.CHARACTER, null, Purpose.MANAGE, false))
                .toCompletableFuture().join().value().items().getFirst();
    }

    // [18] Version history loading must not cancel an in-flight detail load of the same asset.
    @Test
    void versionHistoryAndDetailLoadIndependently() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var delayed = new DelayedDetailQueries(fixture.queries());
        var ui = new ManualUiScheduler();
        var controller = new AssetBrowserController(session, delayed, ui, () -> true, null, 2);
        controller.reload(AssetBrowserController.filter(Kind.CHARACTER, null, Purpose.MANAGE, false));
        var summary = controller.search().items().getFirst();
        delayed.holdNextDetail();
        controller.select(summary.id());
        assertEquals(LoadPhase.LOADING, controller.detail().phase());
        controller.loadVersions(summary.id(), Purpose.MANAGE);
        assertEquals(1, controller.versions().size());
        assertEquals(LoadPhase.LOADING, controller.detail().phase(), "版本历史不得取消详情加载");
        delayed.releaseNext();
        assertEquals(LoadPhase.LOADED, controller.detail().phase());
        assertEquals(1, controller.versions().size(), "详情返回不得清掉已加载的版本列表");
        assertEquals(summary.name(), controller.detail().detail().name());

        // A late detail for the previous asset must not overwrite the new selection.
        var shot = fixture.queries().search(new org.panelweft.api.Window(
                        new Query(session, UUID.randomUUID()), 0, 10, null),
                AssetBrowserController.filter(Kind.SHOT, null, Purpose.MANAGE, false))
                .toCompletableFuture().join().value().items().getFirst();
        delayed.holdNextDetail();
        controller.select(summary.id());
        controller.select(shot.id());
        delayed.releaseNext();
        assertEquals(shot.id(), controller.detail().asset());
        assertEquals(shot.name(), controller.detail().detail().name());
    }

    // [23] Version history pages keep the first Query request id, revision and nextOffset, dedupe, and recover on STALE_QUERY.
    @Test
    void versionHistoryPagingReusesRequestAndRecoversFromStaleRevision() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = character(fixture, session);
        var v1 = original.current();
        var v2 = EditorTestKit.reviseText(fixture, session, v1, Kind.CHARACTER, "林遥", "二", 0);
        var v3 = EditorTestKit.reviseText(fixture, session, v2, Kind.CHARACTER, "林遥", "三", 0);
        var ui = new ManualUiScheduler();
        var controller = new AssetBrowserController(session, fixture.queries(), ui, () -> true, null, 1);
        controller.select(original.id());
        controller.loadVersions(original.id(), Purpose.MANAGE);
        assertEquals(1, controller.versions().size());
        assertEquals(1, controller.versionsNextOffset());
        Query firstQuery = controller.versionsQuery();
        assertNotNull(firstQuery);
        controller.loadMoreVersions();
        assertEquals(2, controller.versions().size());
        assertEquals(2, controller.versionsNextOffset());
        assertEquals(firstQuery, controller.versionsQuery(), "续页沿用首批 Query 请求号");
        controller.loadMoreVersions();
        assertEquals(3, controller.versions().size());
        assertNull(controller.versionsNextOffset());
        assertEquals(firstQuery, controller.versionsQuery());
        assertEquals(Set.of(3L, 2L, 1L), controller.versions().stream()
                .map(v -> v.versionNumber()).collect(java.util.stream.Collectors.toSet()));

        // A stale revision on next page reloads from the first page with a new revision.
        controller.select(original.id());
        controller.loadVersions(original.id(), Purpose.MANAGE);
        assertEquals(1, controller.versions().size());
        var v4 = EditorTestKit.reviseText(fixture, session, v3, Kind.CHARACTER, "林遥", "四", 0);
        controller.loadMoreVersions();
        assertEquals(1, controller.versions().size(), "修订过期从头重读");
        assertEquals(4, controller.versions().getFirst().versionNumber());
        assertNotNull(controller.versionsNextOffset());

        // Failure is reported separately without losing the detail.
        var failing = new ToggleFailQueries(fixture.queries());
        var controller2 = new AssetBrowserController(session, failing, ui, () -> true, null, 1);
        controller2.reload(AssetBrowserController.filter(Kind.CHARACTER, null, Purpose.MANAGE, false));
        controller2.select(original.id());
        assertEquals(LoadPhase.LOADED, controller2.detail().phase());
        failing.failNextVersions = true;
        controller2.loadVersions(original.id(), Purpose.MANAGE);
        assertNotNull(controller2.versionsProblem());
        assertEquals(LoadPhase.LOADED, controller2.detail().phase());
        assertTrue(controller2.versions().isEmpty());
    }

    // [12] A version event on a pinned historical page re-reads the pinned ref and stays read-only.
    @Test
    void pinnedHistoryPageStaysOnItsVersionAfterEvents() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = character(fixture, session);
        var v1 = original.current();
        var v2 = EditorTestKit.reviseText(fixture, session, v1, Kind.CHARACTER, "林遥", "菱形", 0);
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);
        var tab = (EditTab) provider.create(edit(session, original.id(), v1, null));
        tab.controller().loading().toCompletableFuture().join();
        assertTrue(tab.controller().readOnly());
        assertEquals(v1, tab.location().exact());
        assertEquals("佩戴袖章", tab.controller().state().description());

        var v3 = EditorTestKit.reviseText(fixture, session, v2, Kind.CHARACTER, "林遥", "三角", 0);
        fixture.events().publish(new Event(UUID.randomUUID(), session, Topic.CURRENT_CHANGED,
                Instant.now(), null, v3, null, null, null));
        tab.controller().refreshPinned().toCompletableFuture().join();
        assertTrue(tab.controller().readOnly(), "历史页保持只读");
        assertEquals(1, tab.controller().state().versionNumber());
        assertEquals("佩戴袖章", tab.controller().state().description(), "事件不得把历史内容换成当前版");
        assertEquals(3, tab.controller().state().currentVersionNumber());
        assertEquals(v1, tab.location().exact(), "Location 保持固定版本");
        tab.close();
    }

    // [12][19] An editable tab opened with the current exact ref keeps an exact identity, follows its
    // saved base, and an event refresh still replaces the legacy content when clean.
    @Test
    void editableExactTabKeepsIdentityAndFollowsCurrentAfterSave() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = character(fixture, session);
        var v1 = original.current();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);
        var tab = (EditTab) provider.create(edit(session, original.id(), v1, null));
        tab.controller().loading().toCompletableFuture().join();
        assertFalse(tab.controller().readOnly());
        assertEquals(v1, tab.location().exact(), "可写页保留 exact 身份以复用同一标签");
        assertEquals(original.id(), tab.location().asset());
        assertNull(tab.location().draft());

        tab.controller().onDescriptionChanged("菱形");
        assertEquals(Status.OK, tab.execute(org.panelweft.ui.TabAction.SAVE)
                .toCompletableFuture().join().status());
        assertEquals(tab.controller().base(), tab.location().exact(), "首存后 Location 跟随新基准");
        assertEquals(tab.controller().assetId(), tab.location().asset());

        var v3 = EditorTestKit.reviseText(fixture, session, tab.controller().base(),
                Kind.CHARACTER, "林遥", "三角", 0);
        fixture.events().publish(new Event(UUID.randomUUID(), session, Topic.CURRENT_CHANGED,
                Instant.now(), null, v3, null, null, null));
        assertEquals(v3, tab.controller().base(), "干净的普通编辑页随事件刷新到当前版");
        assertEquals("三角", tab.controller().state().description());
        assertFalse(tab.controller().readOnly());
        tab.close();
    }

    // [19] Draft-addressed pages keep a draft identity until the first save, then become asset identity.
    @Test
    void draftIdentityLocationBeforeAndAfterFirstSave() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var services = EditorTestKit.services(fixture);
        var opener = new NewDraftOpener(services.drafts(), workbench, intents);
        var opened = opener.openSettings(session, Kind.CHARACTER).toCompletableFuture().join();
        assertEquals(Status.OK, opened.status());
        DraftId draft = opened.value();
        var provider = new EditorTabProvider(services, workbench, intents, ui);
        var tab = (EditTab) provider.create(workbench.opened.getFirst());
        assertEquals(draft, tab.location().draft(), "新草稿在首存前以草稿身份定位");
        assertNull(tab.location().asset());
        tab.controller().onNameChanged("小安");
        assertEquals(Status.OK, tab.execute(org.panelweft.ui.TabAction.SAVE)
                .toCompletableFuture().join().status());
        assertEquals(tab.controller().assetId(), tab.location().asset(), "首存后改为正式资产定位");
        assertNull(tab.location().draft());
        tab.close();
    }

    // [20] Untouched new-draft placeholder is cleaned on close; drafts with input are kept.
    @Test
    void untouchedNewDraftPlaceholderIsCleanedOnClose() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var services = EditorTestKit.services(fixture);
        var opener = new NewDraftOpener(services.drafts(), workbench, intents);
        var provider = new EditorTabProvider(services, workbench, intents, ui);

        var opened = opener.openSettings(session, Kind.PROP).toCompletableFuture().join();
        assertEquals(Status.OK, opened.status());
        DraftId untouched = opened.value();
        assertTrue(fixture.drafts().read(new Query(session, UUID.randomUUID()), untouched)
                .toCompletableFuture().join().value().isPresent());
        var first = (EditTab) provider.create(workbench.opened.getLast());
        first.close();
        assertTrue(fixture.drafts().read(new Query(session, UUID.randomUUID()), untouched)
                .toCompletableFuture().join().value().isEmpty(), "未编辑占位稿应被安全清理");

        // A draft with input must not be deleted on close.
        var secondOpened = opener.openSettings(session, Kind.SCENE).toCompletableFuture().join();
        DraftId edited = secondOpened.value();
        var second = (EditTab) provider.create(workbench.opened.getLast());
        second.controller().onNameChanged("雨夜车站");
        ui.fireAll();
        second.close();
        var stored = fixture.drafts().read(new Query(session, UUID.randomUUID()), edited)
                .toCompletableFuture().join().value();
        assertTrue(stored.isPresent(), "有输入的草稿不能因关闭而删除");
        assertEquals("雨夜车站", ((org.panelweft.api.AssetEdit) stored.get().edit()).name());
    }

    // [21] With a real draft-existence route check: an existing draft recovers; a missing draft is
    // rejected by the route (then workbench PendingPanel handles the receipt-only case).
    @Test
    void routeCheckRequiresDraftForRecovery() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var services = EditorTestKit.services(fixture);
        var provider = new EditorTabProvider(services, workbench, intents, ui);
        workbench.openCheck = target -> {
            if (target.draft() == null) return EditorResultsOk.unit();
            var read = fixture.drafts().read(new Query(session, UUID.randomUUID()), target.draft())
                    .toCompletableFuture().join();
            return read.status() == Status.OK && read.value().isPresent()
                    ? EditorResultsOk.unit()
                    : org.panelweft.editor.service.EditorResults.failed(Code.STATE_CONFLICT);
        };
        // New draft staged by opener passes the route check.
        var opened = new NewDraftOpener(services.drafts(), workbench, intents, ui, () -> true)
                .openSettings(session, Kind.CHARACTER).toCompletableFuture().join();
        assertEquals(Status.OK, opened.status());
        DraftId draft = opened.value();
        var tab = (EditTab) provider.create(workbench.opened.getLast());
        tab.controller().onNameChanged("小安");
        tab.controller().onDescriptionChanged("圆形");
        ui.fireAll();
        fixture.next("AssetCommandService.save", Injection.LOST_REPLY);
        assertEquals(Status.UNKNOWN, tab.controller().save().toCompletableFuture().join().status());
        // A newer local input is staged after the UNKNOWN save so the draft still exists on reopen.
        tab.controller().onDescriptionChanged("更圆");
        ui.fireAll();
        tab.close();

        // Still has the newer draft: route accepts, closed tab opens and recovers the original receipt.
        var session2 = fixture.reopen(session.project());
        var reopened = (EditTab) provider.create(edit(session2, null, null, draft));
        assertEquals("小安", reopened.controller().state().name());
        assertEquals(1, reopened.controller().state().versionNumber());
        assertEquals("更圆", reopened.controller().state().description(), "较新输入被保留");
        assertTrue(reopened.dirty(), "保留的较新输入仍未正式保存");
        assertEquals(Status.OK, fixture.projects().pending(Optional.of(session2))
                .toCompletableFuture().join().value().isEmpty() ? Status.OK : Status.FAILED);
        reopened.close();

        // Without a stored draft, the same draft-addressed route fails (receipt-only goes via the
        // workbench pending panel; the editor never relaxes the route).
        var noDraftWorkbench = new RecordingWorkbench();
        noDraftWorkbench.openCheck = workbench.openCheck;
        var provider2 = new EditorTabProvider(services, noDraftWorkbench, intents, ui);
        var draftOnly = new DraftId(UUID.randomUUID());
        var rejected = noDraftWorkbench.open(edit(session, null, null, draftOnly)).toCompletableFuture().join();
        assertEquals(Status.FAILED, rejected.status());
        assertEquals(Code.STATE_CONFLICT, rejected.problem().code());
        assertTrue(noDraftWorkbench.opened.isEmpty());
        assertNotNull(provider2);
    }

    // [22] Library detail offers edit for settings; historical version opens exact read-only route.
    @Test
    void libraryOpenEditorRoutesCurrentAndHistoricalTargets() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = character(fixture, session);
        var v1 = original.current();
        var v2 = EditorTestKit.reviseText(fixture, session, v1, Kind.CHARACTER, "林遥", "菱形", 0);
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);
        var tab = (LibraryTab) provider.create(library(session));
        tab.controller().reload(AssetBrowserController.filter(null, null, Purpose.MANAGE, false));
        tab.controller().select(original.id());
        assertNotNull(tab.controller().detail().detail());

        tab.openEditor(original.id(), null);
        assertEquals(1, workbench.opened.size());
        var currentTarget = workbench.opened.getFirst();
        assertEquals(View.EDIT, currentTarget.view());
        assertEquals(session, currentTarget.session());
        assertEquals(original.id(), currentTarget.asset());
        assertNull(currentTarget.exact());

        tab.openEditor(original.id(), v1);
        var historyTarget = workbench.opened.get(1);
        assertEquals(View.EDIT, historyTarget.view());
        assertEquals(original.id(), historyTarget.asset());
        assertEquals(v1, historyTarget.exact(), "历史查看保留精确 Ref");
        assertNotEquals(v2, historyTarget.exact());

        // Route failure keeps selection and explains the failure via Workbench notification.
        workbench.openResult = org.panelweft.editor.service.EditorResults.failed(Code.PERSISTENCE_ERROR);
        tab.openEditor(original.id(), null);
        assertFalse(workbench.notifications.isEmpty());
        assertEquals(original.id(), tab.controller().detail().asset(), "打开失败保留当前选择");
        tab.close();
    }

    // [28] P2 duplicate open of the same current editable ref produces identical location identity.
    @Test
    void duplicateOpenLocationIdentityIsStableWhileLoadingAndAfterLoad() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = character(fixture, session);
        var v1 = original.current();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);
        var target = edit(session, original.id(), v1, null);
        var tab = (EditTab) provider.create(target);
        assertEquals(target, tab.location(), "加载期间保持初始定位稳定");
        tab.controller().loading().toCompletableFuture().join();
        assertEquals(target, tab.location(), "加载完成后同一当前版定位不变（可复用同一标签）");
        tab.close();
    }

    private static final class EditorResultsOk {
        static Result<Unit> unit() {
            return new Result<>(Status.OK, Unit.DONE, null);
        }
    }
}

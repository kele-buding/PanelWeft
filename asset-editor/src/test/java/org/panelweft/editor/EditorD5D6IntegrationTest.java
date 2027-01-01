package org.panelweft.editor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.panelweft.api.Action;
import org.panelweft.api.AssetId;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.Event;
import org.panelweft.api.Fact;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.OpKey;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.TextContent;
import org.panelweft.api.Topic;
import org.panelweft.api.Unit;
import org.panelweft.api.Use;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.model.PlanMode;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.NewDraftOpener;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.PlanFlowDouble;
import org.panelweft.editor.support.PlanSaveDouble;
import org.panelweft.editor.support.ProjectFlowDouble;
import org.panelweft.editor.support.RecordingWorkbench;
import org.panelweft.editor.support.ScriptSaveFlowDouble;
import org.panelweft.editor.support.StructuredDraftDouble;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.editor.ui.contribution.EditorTabProvider;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;

/** D5～D6 EditTab integration: editors, plan handoff, leave consent, recovery, events. */
@Timeout(20)
class EditorD5D6IntegrationTest {
    private final InMemoryContractFixture fixture = new InMemoryContractFixture();
    private final org.panelweft.api.Session session = fixture.reset();
    private final ScriptSaveFlowDouble flows = new ScriptSaveFlowDouble(null, null);
    private final StructuredDraftDouble drafts = new StructuredDraftDouble();
    private final ProjectFlowDouble projects = new ProjectFlowDouble();
    private final ManualUiScheduler ui = new ManualUiScheduler();
    private final RecordingWorkbench workbench = new RecordingWorkbench();
    private final NewDraftIntentCache intents = new NewDraftIntentCache();

    private EditorServices services() {
        return new EditorServices(projects, flows, flows, flows, drafts, fixture.resources(),
                fixture.dependencies(), fixture.plans(), fixture.tasks(), fixture.events());
    }

    private EditorTabProvider provider() {
        return new EditorTabProvider(services(), workbench, intents, ui);
    }

    private static Location edit(org.panelweft.api.Session session, AssetId asset, Ref exact, DraftId draft) {
        return new Location(View.EDIT, session, asset, exact, null, draft, null, null, null, null, null, null);
    }

    private static <T> Result<T> join(java.util.concurrent.CompletionStage<Result<T>> stage) {
        return stage.toCompletableFuture().join();
    }

    @Test
    void editTabOpensScriptAndShotAssetsAndCreatesNewDrafts() {
        Ref script = flows.seedScript("第一话", "旧剧情", "", "", List.of());
        Ref shot = flows.seed(Kind.SHOT, "进站", new TextContent("闸机", "刷卡", "一"), List.of());
        flows.setShotOrder(List.of(shot));
        var provider = provider();

        var scriptTab = (EditTab) provider.create(edit(session, script.asset(), script, null));
        assertNotNull(scriptTab.scriptController(), "SCRIPT 资产交给脚本编辑器");
        assertTrue(scriptTab.scriptController().loaded());
        assertEquals(script.asset(), scriptTab.location().asset());
        scriptTab.scriptController().onPlotChanged("新剧情");
        assertTrue(scriptTab.dirty());
        assertEquals(Status.OK, join(scriptTab.execute(TabAction.SAVE)).status());
        assertEquals(2, flows.versionCount(script.asset()));
        Ref savedScript = flows.current(script.asset());
        assertEquals(savedScript, scriptTab.location().exact(), "保存后定位跟随新版本");
        scriptTab.close();

        var shotTab = (EditTab) provider.create(edit(session, shot.asset(), shot, null));
        assertNotNull(shotTab.shotController(), "SHOT 资产交给分镜编辑器");
        assertTrue(shotTab.shotController().loaded());
        DraftId row = shotTab.shotController().state().selectedLocal();
        assertEquals("进站", shotTab.shotController().state().selectedRow().name());
        assertEquals(Status.OK, shotTab.shotController().onDialogueChanged(row, "新对白").status());
        assertTrue(shotTab.dirty());
        assertEquals(Status.OK, join(shotTab.execute(TabAction.SAVE)).status());
        assertEquals(2, flows.versionCount(shot.asset()));
        shotTab.close();

        // New script draft intent keeps the same draft id, stages drafts and saves.
        DraftId scriptDraft = intents.register(Kind.SCRIPT);
        var newScript = (EditTab) provider.create(edit(session, null, null, scriptDraft));
        assertNotNull(newScript.scriptController());
        assertEquals(scriptDraft, newScript.scriptController().draftId());
        assertTrue(newScript.enabled().isEmpty());
        newScript.scriptController().onNameChanged("新脚本");
        newScript.scriptController().onPlotChanged("剧情");
        assertEquals(Status.OK, join(newScript.execute(TabAction.SAVE)).status());
        assertNull(newScript.location().draft());
        assertNotNull(newScript.location().asset());
        assertFalse(newScript.dirty());
        newScript.close();

        // New shot draft intent stages a ShotOrder placeholder and opens one fresh row.
        var opener = new NewDraftOpener(drafts, workbench, intents, ui, () -> true);
        var opened = join(opener.openNew(session, Kind.SHOT));
        assertEquals(Status.OK, opened.status(), String.valueOf(opened.problem()));
        DraftId shotDraft = opened.value();
        var newShot = (EditTab) provider.create(edit(session, null, null, shotDraft));
        assertNotNull(newShot.shotController());
        assertEquals(shotDraft, newShot.shotController().orderDraftId());
        assertTrue(newShot.shotController().loaded());
        assertEquals(2, newShot.shotController().state().rows().size(), "现行顺序加一个新建分镜");
        assertEquals("新分镜", newShot.shotController().state().selectedRow().name());
        assertEquals(Status.OK, newShot.shotController().onNameChanged(
                newShot.shotController().state().selectedLocal(), "候车").status());
        assertEquals(Status.OK, join(newShot.execute(TabAction.SAVE)).status());
        assertEquals(2, flows.shotOrder().members().size());
        newShot.close();
    }

    @Test
    void leaveThreeWayAndStaleDiscardConsentForScript() {
        Ref script = flows.seedScript("第一话", "旧剧情", "", "", List.of());
        var tab = (EditTab) provider().create(edit(session, script.asset(), script, null));
        var editor = tab.scriptController();
        editor.onPlotChanged("改一");

        tab.chooseLeave(Leave.SAVE);
        assertEquals(Leave.SAVE, join(tab.requestLeave()).value());
        assertEquals(Status.OK, join(tab.execute(TabAction.SAVE)).status());
        assertFalse(tab.dirty());
        assertEquals(Leave.CLEAN, join(tab.requestLeave()).value());

        editor.onPlotChanged("改二");
        tab.chooseLeave(Leave.CANCEL);
        assertEquals(Leave.CANCEL, join(tab.requestLeave()).value());
        assertTrue(tab.dirty());

        tab.chooseLeave(Leave.DISCARD);
        assertEquals(Leave.DISCARD, join(tab.requestLeave()).value());
        editor.onPlotChanged("改三");
        var stale = join(tab.discardConfirmed());
        assertEquals(Status.FAILED, stale.status());
        assertEquals(Code.STATE_CONFLICT, stale.problem().code());
        assertTrue(tab.dirty(), "旧同意不丢弃新输入");

        tab.chooseLeave(Leave.DISCARD);
        assertEquals(Leave.DISCARD, join(tab.requestLeave()).value());
        assertEquals(Status.OK, join(tab.discardConfirmed()).status());
        assertFalse(tab.dirty());
        assertFalse(drafts.hasDraft(editor.draftId()));
        tab.close();
    }

    @Test
    void shotContentDraftRecoversPendingSaveFromOriginalKeyOnReopen() {
        Ref shot = flows.seed(Kind.SHOT, "进站", new TextContent("闸机", "刷卡", "一"), List.of());
        flows.setShotOrder(List.of(shot));
        var tab = (EditTab) provider().create(edit(session, shot.asset(), shot, null));
        var editor = tab.shotController();
        DraftId row = editor.state().selectedLocal();
        assertEquals(Status.OK, editor.onDialogueChanged(row, "丢失应答的对白").status());
        ui.fireAll();
        flows.loseNextSaveReply();
        var lost = join(tab.execute(TabAction.SAVE));
        assertEquals(Status.UNKNOWN, lost.status());
        assertTrue(editor.hasPendingUnknown());
        DraftMark submitted = flows.writes.getLast().submitted();
        OpKey originalKey = new OpKey(session.project(), Action.SAVE_SHOTS, flows.writes.getLast().id());
        tab.close();

        // Reopen by the submitted draft id and recover through the original receipt only.
        projects.pendingResult = new Result<>(Status.OK, List.of(new PendingOperation(originalKey, submitted,
                null, null, null, null, null, null, Status.UNKNOWN, Instant.now())), null);
        var reopened = (EditTab) provider().create(edit(session, null, null, submitted.draft()));
        ui.fireAll();
        var recovered = reopened.shotController();
        assertNotNull(recovered);
        ui.fireAll();
        assertFalse(recovered.hasPendingUnknown(), "原键核对后终结");
        assertEquals(2, flows.versionCount(shot.asset()));
        assertEquals("丢失应答的对白", ((TextContent) flows.contentOf(flows.current(shot.asset()))).dialogue());
        assertTrue(projects.acknowledgements.stream().anyMatch(a -> a.key().equals(originalKey)));
        reopened.close();
    }

    @Test
    void scriptDraftRecoversPendingSaveFromOriginalKeyOnReopen() {
        DraftId draftId = intents.register(Kind.SCRIPT);
        var tab = (EditTab) provider().create(edit(session, null, null, draftId));
        var editor = tab.scriptController();
        editor.onNameChanged("新脚本");
        editor.onPlotChanged("丢失应答的剧情");
        ui.fireAll();
        flows.loseNextSaveReply();
        var lost = join(tab.execute(TabAction.SAVE));
        assertEquals(Status.UNKNOWN, lost.status());
        assertTrue(editor.hasPendingUnknown());
        DraftMark submitted = flows.writes.getLast().submitted();
        OpKey originalKey = new OpKey(session.project(), Action.SAVE_ASSET, flows.writes.getLast().id());
        tab.close();

        projects.pendingResult = new Result<>(Status.OK, List.of(new PendingOperation(originalKey, submitted,
                null, null, null, null, null, null, Status.UNKNOWN, Instant.now())), null);
        var reopened = (EditTab) provider().create(edit(session, null, null, draftId));
        ui.fireAll();
        var recovered = reopened.scriptController();
        assertNotNull(recovered);
        ui.fireAll();
        assertFalse(recovered.hasPendingUnknown(), "原键核对后终结");
        assertNotNull(recovered.assetId(), "回执绑定正式资产");
        assertFalse(recovered.dirty());
        assertEquals("丢失应答的剧情", recovered.state().plot());
        assertTrue(projects.acknowledgements.stream().anyMatch(a -> a.key().equals(originalKey)));
        reopened.close();
    }

    @Test
    void planStepThroughEditTabRequiresStartBlocksSaveAndExitsToIndependentSave() {
        var plan = new PlanFlowDouble();
        var planSaves = new PlanSaveDouble(fixture.commands(), plan);
        Ref base = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "小安", "圆形");
        var seed = plan.seedManual(base);
        var planServices = new EditorServices(projects, fixture.queries(), planSaves, fixture.structures(),
                fixture.drafts(), fixture.resources(), fixture.dependencies(), plan, fixture.tasks(),
                fixture.events());
        var planProvider = new EditorTabProvider(planServices, workbench, intents, ui);
        Location target = new Location(View.EDIT, session, base.asset(), base, null, null, null, null, null,
                null, seed.plan(), seed.step());
        var tab = (EditTab) planProvider.create(target);
        assertNotNull(tab.handoff());
        assertEquals(PlanMode.LOCATED, tab.handoff().mode(), "打开只定位，不发 STARTED");
        assertNotNull(tab.controller());
        assertTrue(plan.feedbacks.isEmpty());
        tab.controller().onDescriptionChanged("方形");
        assertTrue(tab.dirty());
        assertTrue(tab.enabled().isEmpty(), "未开始步骤时保存禁用");
        var blocked = join(tab.execute(TabAction.SAVE));
        assertEquals(Status.FAILED, blocked.status());
        assertEquals(Code.STATE_CONFLICT, blocked.problem().code());
        assertEquals(0, planSaves.saveCalls, "阻断分支零保存调用");

        assertEquals(Status.OK, join(tab.handoff().start()).status());
        assertEquals(PlanMode.ACTIVE, tab.handoff().mode());
        assertTrue(tab.enabled().contains(TabAction.SAVE));
        assertEquals(Status.OK, join(tab.execute(TabAction.SAVE)).status());
        assertEquals(seed.step(), planSaves.saveWrites.getLast().step(), "计划内保存携带 Write.step");
        assertEquals(org.panelweft.api.StepState.DONE, plan.step(seed).state());
        assertEquals(PlanMode.BLOCKED, tab.handoff().mode());
        assertFalse(tab.dirty());
        tab.close();

        // Explicit exit turns the same editor into an independent save with step=null.
        var plan2 = new PlanFlowDouble();
        var planSaves2 = new PlanSaveDouble(fixture.commands(), plan2);
        Ref base2 = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "阿澈", "方形");
        var seed2 = plan2.seedManual(base2);
        var services2 = new EditorServices(projects, fixture.queries(), planSaves2, fixture.structures(),
                fixture.drafts(), fixture.resources(), fixture.dependencies(), plan2, fixture.tasks(),
                fixture.events());
        var provider2 = new EditorTabProvider(services2, workbench, intents, ui);
        var tab2 = (EditTab) provider2.create(new Location(View.EDIT, session, base2.asset(), base2, null, null,
                null, null, null, null, seed2.plan(), seed2.step()));
        assertEquals(PlanMode.LOCATED, tab2.handoff().mode());
        assertEquals(Status.OK, join(tab2.handoff().start()).status());
        tab2.controller().onDescriptionChanged("圆形改");
        assertEquals(Status.OK, tab2.handoff().exitPlanContext(false).status());
        assertEquals(PlanMode.EXITED, tab2.handoff().mode());
        assertTrue(tab2.enabled().contains(TabAction.SAVE));
        assertEquals(Status.OK, join(tab2.execute(TabAction.SAVE)).status());
        assertNull(planSaves2.saveWrites.getLast().step(), "退出后独立保存不带步骤");
        assertNull(tab2.location().plan());
        assertNull(tab2.location().step());
        tab2.close();
    }

    @Test
    void planFeedbackUnknownBlocksLeaveUntilVerified() {
        var plan = new PlanFlowDouble();
        var planSaves = new PlanSaveDouble(fixture.commands(), plan);
        Ref base = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "小安", "圆形");
        var seed = plan.seedManual(base);
        var planServices = new EditorServices(projects, fixture.queries(), planSaves, fixture.structures(),
                fixture.drafts(), fixture.resources(), fixture.dependencies(), plan, fixture.tasks(),
                fixture.events());
        var planProvider = new EditorTabProvider(planServices, workbench, intents, ui);
        var tab = (EditTab) planProvider.create(new Location(View.EDIT, session, base.asset(), base, null, null,
                null, null, null, null, seed.plan(), seed.step()));
        tab.controller().onDescriptionChanged("方形");
        plan.loseNextFeedbackReply(Fact.STARTED);
        assertEquals(Status.UNKNOWN, join(tab.handoff().start()).status());
        assertEquals(PlanMode.FEEDBACK_UNKNOWN, tab.handoff().mode());
        assertTrue(tab.enabled().isEmpty());
        assertEquals(Leave.CANCEL, join(tab.requestLeave()).value(), "反馈未决时禁止离开");
        assertEquals(Status.FAILED, join(tab.discardConfirmed()).status());
        assertEquals(Status.FAILED, tab.handoff().exitPlanContext(false).status());
        var verified = join(tab.handoff().verifyFeedbackUnknown());
        assertEquals(Status.OK, verified.status());
        assertEquals(PlanMode.ACTIVE, tab.handoff().mode());
        assertTrue(tab.enabled().contains(TabAction.SAVE));
        tab.close();
    }

    @Test
    void eventsPreserveDirtyInputAndOldSessionEventsAreDropped() {
        Ref script = flows.seedScript("第一话", "旧剧情", "", "", List.of());
        var tab = (EditTab) provider().create(edit(session, script.asset(), script, null));
        var editor = tab.scriptController();
        editor.onPlotChanged("本地未保存");
        // Same-session event for the edited asset must not overwrite dirty input.
        fixture.events().publish(new Event(UUID.randomUUID(), session, Topic.CURRENT_CHANGED, Instant.now(),
                null, script, null, null, null));
        ui.fireAll();
        assertTrue(editor.dirty());
        assertEquals("本地未保存", editor.state().plot(), "事件不覆盖脏输入");

        // An event from an old SessionId of the same project is dropped by the router.
        var oldSession = new org.panelweft.api.Session(session.project(),
                new org.panelweft.api.SessionId(UUID.randomUUID()));
        fixture.events().publish(new Event(UUID.randomUUID(), oldSession, Topic.CURRENT_CHANGED, Instant.now(),
                null, script, null, null, null));
        ui.fireAll();
        assertEquals("本地未保存", editor.state().plot());

        // Shot filter invalidation via the tab event path.
        Ref filterScript = flows.seedScript("筛选脚本", "剧情", "", "", List.of());
        Ref shot = flows.seed(Kind.SHOT, "甲", new TextContent("一", "", ""),
                List.of(new Link(filterScript, Use.SCRIPT, "script", null, null, null)));
        flows.setShotOrder(List.of(shot));
        var shotTab = (EditTab) provider().create(edit(session, shot.asset(), shot, null));
        assertEquals(Status.OK, join(shotTab.shotController().setFilterScript(filterScript)).status());
        assertEquals(1, shotTab.shotController().state().visibleRows().size());
        fixture.events().publish(new Event(UUID.randomUUID(), session, Topic.CURRENT_CHANGED, Instant.now(),
                null, shot, null, null, null));
        ui.fireAll();
        assertNull(shotTab.shotController().state().filterMatch(), "相关事件作废旧筛选");
        assertEquals(Code.STALE_QUERY, shotTab.shotController().state().filterProblem().code());
        shotTab.close();
        tab.close();
    }

    @Test
    void closedTabDropsLateResponsesAndReleasesTimers() {
        Ref script = flows.seedScript("第一话", "旧剧情", "", "", List.of());
        var tab = (EditTab) provider().create(edit(session, script.asset(), script, null));
        var editor = tab.scriptController();
        editor.onPlotChanged("改");
        assertTrue(ui.pendingScheduled() > 0);
        tab.close();
        tab.close();
        assertEquals(0, ui.pendingScheduled(), "关闭释放定时器且不触发保存");
        int versions = flows.versionCount(script.asset());
        assertEquals(1, versions, "关闭不写正式数据");
        editor.onPlotChanged("关闭后输入");
        assertEquals(1, flows.versionCount(script.asset()));
    }
}

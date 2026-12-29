package org.panelweft.editor.ui;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import org.panelweft.api.Action;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.AssetId;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.Edit;
import org.panelweft.api.Event;
import org.panelweft.api.Kind;
import org.panelweft.api.NovelEdit;
import org.panelweft.api.Problem;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.ShotOrder;
import org.panelweft.api.Status;
import org.panelweft.api.Topic;
import org.panelweft.api.Unit;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.model.PlanMode;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.model.ShotRow;
import org.panelweft.editor.runtime.EditorEventRouter;
import org.panelweft.editor.runtime.PreviewLoader;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.LeaveCoordinator;
import org.panelweft.editor.service.NovelEditorController;
import org.panelweft.editor.service.PendingRecoveryCoordinator;
import org.panelweft.editor.service.PlanStepHandoff;
import org.panelweft.editor.service.ScriptEditorController;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.editor.service.ShotEditorController;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;
import org.panelweft.ui.WorkspaceTab;

/**
 * EDIT tab container. Settings, novel, script and shot editors share the tab; plan/step
 * locations are handed to PlanStepHandoff (open only locates, explicit start activates).
 * Every controller keeps its own SaveCoordinator, and leave protection goes through one
 * LeaveCoordinator that binds discard consent to the exact draft and edit version.
 */
public final class EditTab implements WorkspaceTab {
    private static final Set<Topic> TOPICS = Set.of(Topic.VERSION_CREATED, Topic.CURRENT_CHANGED,
            Topic.ASSET_STATE_CHANGED, Topic.LINKS_CHANGED, Topic.ISSUES_CHANGED, Topic.ORDER_CHANGED,
            Topic.STEP_CHANGED);

    private final EditorServices services;
    private final Session session;
    private final Workbench workbench;
    private final UiScheduler ui;
    private final Location initial;
    private final EditorEventRouter router;
    private final PendingRecoveryCoordinator recovery;
    private final PreviewLoader previews;
    private final RequestToken dispatchToken = new RequestToken();
    private final LeaveCoordinator leave = new LeaveCoordinator();
    private PlanStepHandoff handoff;

    private SettingsEditorController controller;
    private NovelEditorController novel;
    private ScriptEditorController script;
    private ShotEditorController shot;
    private VBox root;
    private Label placeholder;
    private SettingsEditorPane pane;
    private NovelEditorPane novelPane;
    private ScriptEditorPane scriptPane;
    private ShotEditorPane shotPane;
    private boolean loaded;
    private boolean closed;
    private boolean externalChange;

    public EditTab(EditorServices services, Workbench workbench, UiScheduler ui, Location target,
                   NewDraftIntentCache intents) {
        this.services = services;
        this.session = target.session();
        this.workbench = workbench;
        this.ui = ui;
        this.initial = target;
        this.router = new EditorEventRouter(services.events(), ui);
        this.recovery = new PendingRecoveryCoordinator(session, services.projects(), ui);
        this.previews = new PreviewLoader(session, services.resources(), ui, () -> !closed,
                PreviewLoader.javaFxDecoder());
        this.router.bind(session, TOPICS, this::onEvent);
        if (target.plan() != null || target.step() != null) {
            handoff = new PlanStepHandoff(session, services.plans(), services.projects(), services.commands(),
                    ui, () -> !closed, this::onControllerChanged);
            handoff.load(target).whenComplete((result, error) -> ui.run(() -> {
                if (closed) return;
                onControllerChanged();
                scanPending();
            }));
        }
        if (target.draft() != null) {
            Kind intent = intents.consume(target.draft()).orElse(null);
            if (intent != null && NewDraftIntentCache.isSettings(intent)) {
                controller = SettingsEditorController.newDraft(session, intent, target.draft(),
                        services.queries(), services.drafts(), services.commands(), services.projects(),
                        ui, () -> !closed, this::onControllerChanged);
                attachPlanStep(controller);
                loaded = true;
                render();
            } else if (intent == Kind.SCRIPT) {
                script = ScriptEditorController.newDraft(session, target.draft(), services.queries(),
                        services.structures(), services.commands(), services.drafts(), services.projects(),
                        ui, () -> !closed, this::onControllerChanged);
                attachPlanStep(script);
                loaded = true;
                render();
            } else if (intent == Kind.SHOT) {
                shot = ShotEditorController.newOrderDraft(session, target.draft(), services.queries(),
                        services.structures(), services.commands(), services.drafts(), services.projects(),
                        ui, () -> !closed, this::onControllerChanged);
                attachPlanStep(shot);
                awaitShot();
            } else {
                dispatchDraft(target.draft());
            }
        } else {
            AssetId asset = target.asset() != null ? target.asset()
                    : target.exact() != null ? target.exact().asset() : null;
            controller = SettingsEditorController.open(session, asset, target.exact(),
                    services.queries(), services.drafts(), services.commands(), services.projects(),
                    ui, () -> !closed, this::onControllerChanged);
            attachPlanStep(controller);
            attachSettingsLoading();
        }
    }

    public SettingsEditorController controller() { return controller; }
    public NovelEditorController novelController() { return novel; }
    public ScriptEditorController scriptController() { return script; }
    public ShotEditorController shotController() { return shot; }
    public PlanStepHandoff handoff() { return handoff; }
    public LeaveCoordinator leaveCoordinator() { return leave; }

    private void attachPlanStep(SettingsEditorController active) {
        if (handoff != null && active != null) active.saves().attachPlanStep(handoff);
    }

    private void attachPlanStep(NovelEditorController active) {
        if (handoff != null && active != null) active.saves().attachPlanStep(handoff);
    }

    private void attachPlanStep(ScriptEditorController active) {
        if (handoff != null && active != null) active.saves().attachPlanStep(handoff);
    }

    private void attachPlanStep(ShotEditorController active) {
        if (handoff != null && active != null) active.saves().attachPlanStep(handoff);
    }

    private void awaitShot() {
        ShotEditorController active = shot;
        active.loading().whenComplete((ignored, error) -> ui.run(() -> {
            if (closed || shot != active) return;
            loaded = true;
            render();
            scanPending();
        }));
    }

    private void awaitScript() {
        ScriptEditorController active = script;
        active.loading().whenComplete((ignored, error) -> ui.run(() -> {
            if (closed || script != active) return;
            loaded = true;
            render();
            scanPending();
        }));
    }

    private void dispatchDraft(DraftId draftId) {
        long token = dispatchToken.next();
        EditorResults.guard(services.drafts().read(new Query(session, UUID.randomUUID()), draftId))
                .whenComplete((stored, error) -> ui.run(() -> {
                    if (closed || !dispatchToken.accepts(token)) return;
                    Edit edit = stored != null && stored.status() == Status.OK && stored.value().isPresent()
                            ? stored.value().get().edit() : null;
                    if (edit instanceof NovelEdit book) {
                        if (initial.asset() != null && (book.base() == null || !initial.asset().equals(book.base().asset()))
                                || initial.exact() != null && !initial.exact().equals(book.base())) {
                            workbench.notifyUser("整书草稿与定位资产不符，请核对草稿", Optional.empty());
                            loaded = true;
                            render();
                            return;
                        }
                        openNovelDraft(draftId);
                        return;
                    }
                    if (edit instanceof ShotOrder) {
                        openShotDraft(draftId);
                        return;
                    }
                    if (edit instanceof AssetEdit assetEdit) {
                        if (NewDraftIntentCache.isSettings(assetEdit.kind())) {
                            controller = SettingsEditorController.openDraft(session, draftId,
                                    services.queries(), services.drafts(), services.commands(),
                                    services.projects(), ui, () -> !closed, this::onControllerChanged);
                            attachPlanStep(controller);
                            attachSettingsLoading();
                            return;
                        }
                        if (assetEdit.kind() == Kind.SCRIPT) {
                            script = ScriptEditorController.openDraft(session, draftId, services.queries(),
                                    services.structures(), services.commands(), services.drafts(),
                                    services.projects(), ui, () -> !closed, this::onControllerChanged);
                            attachPlanStep(script);
                            awaitScript();
                            return;
                        }
                        if (assetEdit.kind() == Kind.SHOT) {
                            shot = ShotEditorController.openDraft(session, draftId, services.queries(),
                                    services.structures(), services.commands(), services.drafts(),
                                    services.projects(), ui, () -> !closed, this::onControllerChanged);
                            attachPlanStep(shot);
                            awaitShot();
                            return;
                        }
                    }
                    // Let the settings controller surface the "not a settings draft" problem.
                    controller = SettingsEditorController.openDraft(session, draftId,
                            services.queries(), services.drafts(), services.commands(), services.projects(),
                            ui, () -> !closed, this::onControllerChanged);
                    attachPlanStep(controller);
                    attachSettingsLoading();
                }));
    }

    private void attachSettingsLoading() {
        SettingsEditorController active = controller;
        if (active == null) return;
        active.loading().whenComplete((ignored, error) -> ui.run(() -> {
            if (closed || controller != active) return;
            if (controller.loadProblem() == null && controller.base() != null) {
                Ref ref = controller.base();
                boolean pinned = controller.readOnly();
                Kind kind = controller.kind();
                if (kind == Kind.NOVEL) {
                    controller.close();
                    controller = null;
                    openNovel(ref, pinned);
                    return;
                }
                if (kind == Kind.SCRIPT) {
                    controller.close();
                    controller = null;
                    openScript(ref);
                    return;
                }
                if (kind == Kind.SHOT) {
                    controller.close();
                    controller = null;
                    openShot(ref);
                    return;
                }
            }
            loaded = true;
            render();
            scanPending();
        }));
    }

    private void openNovel(Ref novelRef, boolean pinned) {
        if (closed) return;
        novel = NovelEditorController.open(session, novelRef, pinned, services.queries(), services.structures(),
                services.commands(), services.drafts(), services.projects(), ui, () -> !closed,
                this::onControllerChanged);
        attachPlanStep(novel);
        novel.loading().whenComplete((ignored, error) -> ui.run(() -> {
            if (closed) return;
            loaded = true;
            render();
            scanPending();
        }));
    }

    private void openNovelDraft(DraftId draftId) {
        if (closed) return;
        novel = NovelEditorController.openDraft(session, draftId, services.queries(), services.structures(),
                services.commands(), services.drafts(), services.projects(), ui, () -> !closed,
                this::onControllerChanged);
        attachPlanStep(novel);
        novel.loading().whenComplete((ignored, error) -> ui.run(() -> {
            if (closed) return;
            loaded = true;
            render();
            scanPending();
        }));
    }

    private void openScript(Ref exact) {
        if (closed) return;
        script = ScriptEditorController.open(session, exact, services.queries(), services.structures(),
                services.commands(), services.drafts(), services.projects(), ui, () -> !closed,
                this::onControllerChanged);
        attachPlanStep(script);
        awaitScript();
    }

    private void openShot(Ref exact) {
        if (closed) return;
        shot = ShotEditorController.open(session, exact, services.queries(), services.structures(),
                services.commands(), services.drafts(), services.projects(), ui, () -> !closed,
                this::onControllerChanged);
        attachPlanStep(shot);
        awaitShot();
    }

    private void openShotDraft(DraftId draftId) {
        if (closed) return;
        shot = ShotEditorController.openDraft(session, draftId, services.queries(), services.structures(),
                services.commands(), services.drafts(), services.projects(), ui, () -> !closed,
                this::onControllerChanged);
        attachPlanStep(shot);
        awaitShot();
    }

    private void onControllerChanged() {
        if (closed) return;
        if (novelPane != null && novel != null) novelPane.refresh();
        else if (scriptPane != null && script != null) scriptPane.refresh();
        else if (shotPane != null && shot != null) shotPane.refresh();
        else if (pane != null && controller != null) pane.refresh();
        else if (root != null && loaded) render();
    }

    private void onEvent(Event event) {
        if (closed) return;
        if (event.topic() == Topic.STEP_CHANGED && handoff != null && handoff.planContext()
                && event.subject() != null && event.subject().equals(handoff.stepId()) && !handoff.busy()) {
            handoff.reloadPlan().whenComplete((result, error) -> ui.run(this::onControllerChanged));
        }
        if (controller != null && novel == null && script == null && shot == null) {
            if (controller.kind() == null || !NewDraftIntentCache.isSettings(controller.kind())) return;
            if (controller.assetId() == null) return;
            if (event.version() == null || !event.version().asset().equals(controller.assetId())) return;
            if (controller.readOnly()) {
                controller.refreshPinned();
                return;
            }
            if (controller.dirty() || controller.saving() || controller.hasPendingUnknown()) {
                externalChange = true;
                return;
            }
            controller.refreshFromCurrent();
            return;
        }
        if (novel != null && event.version() != null && novel.assetId() != null
                && event.version().asset().equals(novel.assetId())) {
            if (novel.readOnly()) return;
            if (novel.dirty() || novel.saving() || novel.hasPendingUnknown()) {
                externalChange = true;
                return;
            }
            if (novel.load(event.version()) == null) return;
            return;
        }
        if (script != null && event.version() != null && script.assetId() != null
                && event.version().asset().equals(script.assetId())) {
            if (script.readOnly()) {
                script.refreshPinned();
                return;
            }
            if (script.dirty() || script.saving() || script.hasPendingUnknown()) {
                externalChange = true;
                return;
            }
            script.refreshFromCurrent();
            return;
        }
        if (shot != null && shot.loaded()) {
            shot.onExternalEvent(event.topic(), event.version());
            if (!shot.dirty() && !shot.saving() && !shot.hasPendingUnknown()
                    && !shot.state().filterActive()
                    && (event.topic() == Topic.ORDER_CHANGED || event.version() != null)) {
                shot.refreshOrder();
            }
        }
    }

    private void scanPending() {
        if (closed || recovery == null) return;
        recovery.scan().whenComplete((result, error) -> ui.run(() -> {
            if (closed || result == null || result.status() != Status.OK) return;
            for (var operation : result.value()) {
                if (operation.key().action() == Action.SAVE_ASSET) {
                    if (controller != null && controller.ownsPending(operation)) {
                        if (controller.hasPendingUnknown()) return;
                        controller.recover(operation);
                        return;
                    }
                    if (script != null && script.ownsPending(operation)) {
                        if (script.hasPendingUnknown()) return;
                        script.recover(operation);
                        return;
                    }
                }
                if (novel != null && operation.key().action() == Action.SAVE_NOVEL) {
                    if (!novel.ownsPending(operation)) continue;
                    if (novel.hasPendingUnknown()) return;
                    novel.recover(operation);
                    return;
                }
                if (shot != null && operation.key().action() == Action.SAVE_SHOTS) {
                    if (!shot.ownsPending(operation)) continue;
                    if (shot.hasPendingUnknown()) return;
                    shot.recover(operation);
                    return;
                }
            }
        }));
    }

    @Override
    public Node content() {
        if (root == null) {
            root = new VBox(10);
            placeholder = new Label("正在加载…");
            placeholder.setWrapText(true);
            placeholder.getStyleClass().add("muted");
            root.getChildren().add(placeholder);
            render();
        }
        return root;
    }

    private void render() {
        if (root == null || closed) return;
        if (!loaded) {
            placeholder.setText("正在加载…");
            placeholder.getStyleClass().setAll("muted");
            root.getChildren().setAll(placeholder);
            return;
        }
        if (novel != null) {
            if (novel.loadProblem() != null && !novel.loaded()) {
                placeholder.setText("加载失败：" + EditorText.describe(novel.loadProblem()));
                placeholder.getStyleClass().setAll("error");
                root.getChildren().setAll(placeholder);
                return;
            }
            if (novelPane == null) novelPane = new NovelEditorPane(novel, workbench);
            novelPane.refresh();
            root.getChildren().setAll(novelPane);
            return;
        }
        if (script != null) {
            if (script.loadProblem() != null && !script.loaded()) {
                placeholder.setText("加载失败：" + EditorText.describe(script.loadProblem()));
                placeholder.getStyleClass().setAll("error");
                root.getChildren().setAll(placeholder);
                return;
            }
            if (scriptPane == null) scriptPane = new ScriptEditorPane(script, workbench, previews);
            scriptPane.refresh();
            root.getChildren().setAll(scriptPane);
            return;
        }
        if (shot != null) {
            if (shot.loadProblem() != null && !shot.loaded()) {
                placeholder.setText("加载失败：" + EditorText.describe(shot.loadProblem()));
                placeholder.getStyleClass().setAll("error");
                root.getChildren().setAll(placeholder);
                return;
            }
            if (shotPane == null) shotPane = new ShotEditorPane(shot, workbench, previews);
            shotPane.refresh();
            root.getChildren().setAll(shotPane);
            return;
        }
        if (controller == null) {
            placeholder.setText("编辑页尚未就绪。");
            placeholder.getStyleClass().setAll("muted");
            root.getChildren().setAll(placeholder);
            return;
        }
        Kind kind = controller.kind();
        if (kind != null && NewDraftIntentCache.isSettings(kind)) {
            if (pane == null) pane = new SettingsEditorPane(controller, workbench, previews);
            pane.refresh();
            root.getChildren().setAll(pane);
            return;
        }
        root.getChildren().setAll(placeholder);
        if (controller.loadProblem() != null) {
            placeholder.setText("编辑页加载失败：" + EditorText.describe(controller.loadProblem()));
            placeholder.getStyleClass().setAll("error");
        } else if (kind == null && controller.saveStatus() == SaveStatus.CLEAN
                && initial.draft() != null && !controller.hasPendingUnknown()) {
            placeholder.setText("草稿不存在或已清理；可从资料库重新打开资产。");
            placeholder.getStyleClass().setAll("muted");
        } else {
            placeholder.setText("该类型（" + EditorText.kind(kind) + "）编辑页将在后续阶段接入。");
            placeholder.getStyleClass().setAll("hint");
        }
    }

    private UUID planForLocation() {
        return handoff != null && handoff.planContext() && handoff.mode() != PlanMode.EXITED ? handoff.planId() : null;
    }

    private UUID stepForLocation() {
        return handoff != null && handoff.planContext() && handoff.mode() != PlanMode.EXITED ? handoff.stepId() : null;
    }

    private Location edit(AssetId asset, Ref exact, DraftId draft, org.panelweft.api.Position position,
                          String linkPosition) {
        return new Location(View.EDIT, session, asset, exact, null, draft, position, linkPosition, null, null,
                planForLocation(), stepForLocation());
    }

    @Override
    public Location location() {
        if (script != null) {
            if (script.draftIdentity()) return edit(null, null, script.draftId(), null, null);
            if (!script.loaded()) return initial;
            Ref exact = script.readOnly() || initial.exact() != null ? script.base() : null;
            return edit(script.assetId(), exact, null, exact == null ? null : initial.position(),
                    exact == null ? null : initial.linkPosition());
        }
        if (shot != null) {
            if (shot.draftIdentity() && shot.draftAddress() != null) {
                return edit(null, null, shot.draftAddress(), null, null);
            }
            if (!shot.loaded()) return initial;
            ShotRow selected = shot.state().selectedRow();
            if (selected != null && selected.assetId() != null) {
                return edit(selected.assetId(), selected.base(), null, null, null);
            }
            ShotRow first = shot.state().rows().stream().filter(r -> r.assetId() != null).findFirst().orElse(null);
            if (first != null) return edit(first.assetId(), first.base(), null, null, null);
            if (initial.draft() != null) return edit(null, null, initial.draft(), null, null);
            return edit(initial.asset(), initial.exact(), null, initial.position(), initial.linkPosition());
        }
        if (novel != null) {
            if (novel.draftIdentity()) return edit(null, null, novel.draftId(), null, null);
            if (!novel.loaded()) return initial;
            Ref exact = null;
            if (novel.readOnly() || initial.exact() != null || initial.draft() != null) exact = novel.baseN();
            return edit(novel.assetId(), exact, null, exact == null ? null : initial.position(),
                    exact == null ? null : initial.linkPosition());
        }
        if (controller == null) {
            if (initial.draft() != null) return edit(null, null, initial.draft(), null, null);
            return initial;
        }
        if (controller.draftIdentity()) return edit(null, null, controller.draftId(), null, null);
        AssetId asset = controller.assetId() != null ? controller.assetId()
                : initial.asset() != null ? initial.asset()
                : initial.exact() != null ? initial.exact().asset() : null;
        Ref exact;
        if (controller.readOnly() && initial.exact() != null) {
            exact = initial.exact();
        } else if (initial.exact() != null) {
            Ref base = controller.base();
            exact = base != null && !base.equals(initial.exact()) ? base : initial.exact();
        } else {
            exact = null;
        }
        return edit(asset, exact, null, exact == null ? null : initial.position(),
                exact == null ? null : initial.linkPosition());
    }

    @Override
    public void activate(Location target) {
        if (closed || target == null) return;
        if (target.view() != View.EDIT || !session.equals(target.session())) return;
        if (script != null) {
            if (target.draft() != null && !target.draft().equals(script.draftId())) {
                workbench.notifyUser("当前标签正在编辑另一份草稿，请先保存或放弃后再切换", Optional.empty());
                return;
            }
            if (target.asset() != null && script.assetId() != null && !target.asset().equals(script.assetId())) {
                workbench.notifyUser("当前标签正在编辑另一项资产", Optional.empty());
                return;
            }
            scriptPane.refresh();
            return;
        }
        if (shot != null) {
            if (target.draft() != null && !target.draft().equals(shot.draftAddress())
                    && !shot.ownsPendingDraft(target.draft())) {
                workbench.notifyUser("当前标签正在编辑另一份草稿，请先保存或放弃后再切换", Optional.empty());
                return;
            }
            if (target.asset() != null && shot.state().rows().stream()
                    .noneMatch(row -> target.asset().equals(row.assetId()))) {
                workbench.notifyUser("当前标签正在编辑另一项资产", Optional.empty());
                return;
            }
            shotPane.refresh();
            return;
        }
        if (controller != null) {
            if (target.draft() != null && !target.draft().equals(controller.draftId())) {
                workbench.notifyUser("当前标签正在编辑另一份草稿，请先保存或放弃后再切换", Optional.empty());
                return;
            }
            if (target.asset() != null && controller.assetId() != null
                    && !target.asset().equals(controller.assetId())) {
                workbench.notifyUser("当前标签正在编辑另一项资产", Optional.empty());
                return;
            }
        }
        if (novel != null) {
            if (target.draft() != null && !target.draft().equals(novel.draftId())) {
                workbench.notifyUser("当前标签正在编辑另一份草稿，请先保存或放弃后再切换", Optional.empty());
                return;
            }
            Location current = location();
            if (target.exact() != null && !target.exact().equals(current.exact())
                    || novel.readOnly() && target.exact() == null
                    || current.draft() != null && target.draft() == null
                    || target.asset() != null && novel.assetId() != null && !target.asset().equals(novel.assetId())) {
                workbench.notifyUser("目标与当前原文版本不同，请另开对应版本", Optional.empty());
                return;
            }
        }
        if (novelPane != null) novelPane.refresh();
        else if (scriptPane != null) scriptPane.refresh();
        else if (shotPane != null) shotPane.refresh();
        else if (pane != null) pane.refresh();
    }

    @Override public void deactivate() { }

    private boolean activeLeaveBlocked() {
        if (script != null) return script.leaveBlocked();
        if (shot != null) return shot.leaveBlocked();
        if (novel != null) return novel.leaveBlocked();
        if (controller != null) return controller.leaveBlocked();
        return false;
    }

    private DraftId activeDraftId() {
        if (script != null) return script.draftId();
        if (shot != null) return shot.orderDraftId();
        if (novel != null) return novel.draftId();
        if (controller != null) return controller.draftId();
        return null;
    }

    private long activeLeaveVersion() {
        if (script != null) return script.sequence();
        if (shot != null) return shot.leaveVersion();
        if (novel != null) return novel.sequence();
        if (controller != null) return controller.sequence();
        return 0;
    }

    @Override
    public boolean dirty() {
        if (script != null) return script.dirty() || script.hasPendingUnknown();
        if (shot != null) return shot.dirty() || shot.hasPendingUnknown();
        if (novel != null) return novel.dirty() || novel.leaveBlocked();
        if (controller != null) return controller.dirty() || controller.hasPendingUnknown();
        return handoff != null && handoff.busy();
    }

    private boolean handoffAllowsSave() {
        return handoff == null || handoff.canSave();
    }

    private boolean canSaveActive() {
        if (script != null) return script.canSave();
        if (shot != null) return shot.canSave();
        if (novel != null) return novel.canSave();
        return controller != null && controller.canSave();
    }

    @Override
    public Set<TabAction> enabled() {
        if (!handoffAllowsSave()) return Set.of();
        return canSaveActive() ? Set.of(TabAction.SAVE) : Set.of();
    }

    @Override
    public CompletionStage<Result<Unit>> execute(TabAction action) {
        if (action != TabAction.SAVE || !enabled().contains(TabAction.SAVE)) {
            String reason = handoff != null && !handoff.canSave()
                    ? (handoff.blockReason() == null ? "计划步骤当前不可保存" : handoff.blockReason())
                    : "当前不能保存";
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, reason));
        }
        CompletionStage<Result<Receipt>> stage;
        if (script != null) stage = script.save();
        else if (shot != null) stage = shot.save();
        else if (novel != null) stage = novel.save();
        else stage = controller.save();
        return stage.thenApply(result -> result.status() == Status.OK
                ? EditorResults.ok(Unit.DONE)
                : new Result<Unit>(result.status(), null, result.problem()));
    }

    /** UI/test choice for the leave three-way dialog; consumed by the next requestLeave. */
    public void chooseLeave(Leave choice) {
        leave.choose(choice);
    }

    @Override
    public CompletionStage<Result<Leave>> requestLeave() {
        if (closed) return EditorResults.completed(EditorResults.ok(Leave.CLEAN));
        boolean blocked = activeLeaveBlocked() || handoff != null && handoff.busy();
        if (blocked) {
            workbench.notifyUser(handoff != null && handoff.busy()
                    ? "计划步骤有在途或待核对的反馈，请先核对原操作" : "请等待保存完成，或先核对原操作并确认交付",
                    Optional.empty());
            leave.clearChoice();
            return EditorResults.completed(EditorResults.ok(Leave.CANCEL));
        }
        boolean dirty = dirty();
        if (!dirty) {
            leave.clearChoice();
            return EditorResults.completed(EditorResults.ok(Leave.CLEAN));
        }
        boolean canSave = enabled().contains(TabAction.SAVE);
        return EditorResults.completed(leave.requestLeave(false, true, canSave, activeDraftId(),
                activeLeaveVersion()));
    }

    @Override
    public CompletionStage<Result<Unit>> discardConfirmed() {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (activeLeaveBlocked() || handoff != null && handoff.busy()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "保存结果待核对"));
        }
        Result<Unit> consent = leave.confirmDiscard(activeDraftId(), activeLeaveVersion());
        if (consent.status() != Status.OK) return EditorResults.completed(consent);
        if (script != null) return script.discardConfirmed();
        if (shot != null) return shot.discardConfirmed();
        if (novel != null) return novel.discardConfirmed();
        if (controller == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有可放弃的编辑"));
        }
        return controller.discardConfirmed();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        dispatchToken.invalidate();
        router.close();
        if (previews != null) previews.close();
        if (controller != null) controller.close();
        if (novel != null) novel.close();
        if (script != null) script.close();
        if (shot != null) shot.close();
        if (handoff != null) handoff.close();
    }
}

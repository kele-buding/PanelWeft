package org.panelweft.editor.ui;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;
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
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Position;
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
import org.panelweft.editor.service.HandEditController;
import org.panelweft.editor.service.LeaveCoordinator;
import org.panelweft.editor.service.NovelEditorController;
import org.panelweft.editor.service.PendingRecoveryCoordinator;
import org.panelweft.editor.service.PlanStepHandoff;
import org.panelweft.editor.service.ScriptEditorController;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.editor.service.ShotEditorController;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.Ui;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;
import org.panelweft.ui.WorkspaceTab;

/**
 * EDIT tab container. Settings (CHARACTER/SCENE/PROP), novel (NOVEL), script (SCRIPT) and
 * shot (SHOT) editors and manual frame edits share the tab. Plan routes go through PlanStepHandoff so
 * opening only locates and an explicit start is required before a stepped save. Draft
 * restoration scans pending operations before the tab becomes ready, and leave protection
 * keeps the workbench's save/keep/discard/cancel choices plus the editor LeaveCoordinator.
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
    private PlanContextBar planBar;
    private HandEditController frame;
    private HandEditPane framePane;
    private String frameError;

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
    private boolean restoring;
    private boolean independentDraft;
    private boolean scanFailed;
    private boolean closed;
    private Runnable changed = () -> { };
    private Predicate<Ref> ownedElsewhere = ref -> false;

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
            }));
        }
        if (target.draft() != null) {
            Kind intent = intents.consume(target.draft()).orElse(null);
            if (intent != null && NewDraftIntentCache.isSettings(intent)) {
                controller = SettingsEditorController.newDraft(session, intent, target.draft(),
                        services.queries(), services.drafts(), services.commands(), services.projects(),
                        ui, () -> !closed, this::onControllerChanged);
                attachPlanStep(controller);
                attachSettingsLoading();
            } else if (intent == Kind.SCRIPT) {
                script = ScriptEditorController.newDraft(session, target.draft(), services.queries(),
                        services.structures(), services.commands(), services.drafts(), services.projects(),
                        ui, () -> !closed, this::onControllerChanged);
                attachPlanStep(script);
                awaitScript();
            } else if (intent == Kind.SHOT) {
                shot = ShotEditorController.newOrderDraft(session, target.draft(), services.queries(),
                        services.structures(), services.commands(), services.drafts(), services.projects(),
                        ui, () -> !closed, this::onControllerChanged);
                attachPlanStep(shot);
                awaitShot();
            } else {
                restoring = true;
                independentDraft = handoff == null;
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

    /** True for a plan/step-bound tab; routes reuse it only with the exact same Location. */
    public boolean planBlocked() {
        return handoff != null && handoff.planContext() && handoff.mode() != PlanMode.EXITED;
    }

    /** Window-local adapter for the workbench. No controller or stored draft is shared across tabs. */
    public void onChanged(Runnable listener) {
        if (!closed) changed = Objects.requireNonNull(listener);
    }

    public void otherWriter(Predicate<Ref> owner) {
        if (!closed) ownedElsewhere = Objects.requireNonNull(owner);
    }

    public boolean isReadOnly() {
        if (script != null) return script.readOnly();
        if (shot != null) return shot.readOnly();
        if (novel != null) return novel.readOnly();
        return controller != null && controller.readOnly();
    }

    public boolean ready() { return loaded; }

    public String displayTitle() {
        if (frame != null) return frame.base() == null ? "手修画格" : "手修 · " + frame.state().name();
        if (!loaded || controller == null && novel == null && script == null && shot == null) return "编辑";
        String name;
        long version;
        if (shot != null) {
            ShotRow selected = shot.state().selectedRow();
            name = selected != null && !selected.name().isBlank() ? selected.name() : "分镜";
            version = 0;
        } else if (script != null) {
            name = script.state().name();
            version = script.state().versionNumber();
        } else if (novel != null) {
            name = novel.state().name();
            version = novel.state().versionNumber();
        } else {
            name = controller.state().name();
            version = controller.state().versionNumber();
        }
        if (name == null || name.isBlank()) {
            name = novel != null ? "原文"
                    : script != null ? "新建脚本"
                    : shot != null ? "分镜"
                    : controller.kind() == null ? "编辑" : "新建" + EditorText.kind(controller.kind());
        }
        String suffix = isReadOnly() ? " · 只读" : location().draft() == null ? "" : " · 草稿";
        return name + (version > 0 ? " V" + version : "") + suffix;
    }

    public Ref baseRef() {
        if (frame != null) return frame.base();
        if (shot != null) {
            ShotRow selected = shot.state().selectedRow();
            if (selected != null && selected.base() != null) return selected.base();
            return shot.state().rows().stream().map(ShotRow::base).filter(Objects::nonNull).findFirst().orElse(null);
        }
        if (script != null) return script.base();
        if (novel != null) return novel.baseN();
        return controller != null ? controller.base() : null;
    }

    public DraftId draftId() {
        if (frame != null) return frame.draftId();
        if (shot != null) return shot.draftAddress() != null ? shot.draftAddress() : shot.orderDraftId();
        if (script != null) return script.draftId();
        if (novel != null) return novel.draftId();
        if (controller != null) return controller.draftId();
        return initial.draft();
    }

    public long sequence() {
        if (frame != null) return frame.sequence();
        if (script != null) return script.sequence();
        if (shot != null) return shot.leaveVersion();
        if (novel != null) return novel.sequence();
        if (controller != null) return controller.sequence();
        return 0;
    }

    public boolean leaveBlocked() {
        if (restoring) return true;
        if (handoff != null && handoff.busy()) return true;
        if (frame != null) return frame.saving() || frame.preparing() || frame.cleaning() || frame.releasePending()
                || frame.hasPendingUnknown() || frame.saves().acknowledging() || frame.saves().hasPendingAck();
        if (script != null) return script.leaveBlocked();
        if (shot != null) return shot.leaveBlocked();
        if (novel != null) return novel.leaveBlocked();
        return controller != null && controller.leaveBlocked();
    }

    /** Whole-project close must finish removing an untouched placeholder while its session is valid. */
    public CompletionStage<Result<Unit>> cleanupPlaceholder() {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (leaveBlocked()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        if (controller != null && controller.isUntouchedPlaceholder()) {
            return controller.cleanupPlaceholder();
        }
        if (script != null && script.isUntouchedPlaceholder()) {
            return script.cleanupPlaceholder();
        }
        return EditorResults.completed(EditorResults.ok(Unit.DONE));
    }

    public boolean ownsPending(PendingOperation operation) {
        if (closed || operation == null || !session.project().equals(operation.key().project())) {
            return false;
        }
        if (restoring && operation.submitted() != null) {
            return initial.draft().equals(operation.submitted().draft());
        }
        if (frame != null) return frame.saves().ownsPending(operation);
        if (script != null) return script.saves().ownsPending(operation);
        if (shot != null) return shot.saves().ownsPending(operation);
        if (novel != null) return novel.saves().ownsPending(operation);
        return controller != null && controller.saves().ownsPending(operation);
    }

    /** A successful flush keeps the draft dirty relative to the official version. */
    public CompletionStage<Result<Unit>> keepDraft() {
        if (closed || !loaded || isReadOnly() || leaveBlocked() || !dirty()) {
            return EditorResults.completedFailure(Code.STATE_CONFLICT);
        }
        long approved = sequence();
        CompletionStage<Result<Unit>> stage;
        if (frame != null) stage = frame.state().prepared() != null && !frame.state().preparationReleased()
                ? frame.cancelAndRelease() : frame.drafts().keepCurrent();
        else if (script != null) stage = script.drafts().keepCurrent();
        else if (shot != null) stage = shot.keepCurrent();
        else if (novel != null) stage = novel.drafts().keepCurrent();
        else if (controller != null) stage = controller.drafts().keepCurrent();
        else return EditorResults.completedFailure(Code.STATE_CONFLICT);
        return stage.thenApply(result ->
                closed || approved != sequence() || leaveBlocked()
                        ? EditorResults.failed(Code.STATE_CONFLICT) : result);
    }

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
            if (restoring) scanPending();
            else finishLoading();
        }));
    }

    private void awaitScript() {
        ScriptEditorController active = script;
        active.loading().whenComplete((ignored, error) -> ui.run(() -> {
            if (closed || script != active) return;
            if (restoring) scanPending();
            else finishLoading();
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
                            finishLoading();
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
                        if (assetEdit.kind() == Kind.FRAME) {
                            // DraftHead carries no plan/step provenance. Never infer it from a shared frame base.
                            if (handoff != null || assetEdit.base() == null || initial.asset() != null
                                    && !initial.asset().equals(assetEdit.base().asset()) || initial.exact() != null
                                    && !initial.exact().equals(assetEdit.base())) {
                                frameError = "不能将手修草稿绑定到此计划或其他画格，请从原计划重新进入";
                                finishLoading();
                                return;
                            }
                            frame = HandEditController.openDraft(session, draftId, services.resources(),
                                    services.commands(), services.queries(), services.drafts(), services.projects(),
                                    ui, () -> !closed, this::onControllerChanged);
                            frame.loading().whenComplete((ignored, failure) -> ui.run(() -> {
                                if (!closed) scanPending();
                            }));
                            return;
                        }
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
                if (kind == Kind.FRAME && handoff != null) {
                    controller.close();
                    controller = null;
                    frame = new HandEditController(session, services.resources(), services.commands(),
                            services.queries(), services.drafts(), services.projects(), ui,
                            () -> !closed, this::onControllerChanged);
                    frame.openPlan(ref, handoff).whenComplete((result, failure) -> ui.run(() -> {
                        if (closed) return;
                        if (failure != null || result == null || result.status() != Status.OK) {
                            frameError = result == null ? "计划画格读取失败，请返回计划核对" : result.problem().message();
                        }
                        finishLoading();
                    }));
                    return;
                }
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
            if (restoring) scanPending();
            else finishLoading();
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
            finishLoading();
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
        if (planBar != null) planBar.refresh();
        if (framePane != null) framePane.refresh();
        else if (novelPane != null && novel != null) novelPane.refresh();
        else if (scriptPane != null && script != null) scriptPane.refresh();
        else if (shotPane != null && shot != null) shotPane.refresh();
        else if (pane != null && controller != null) pane.refresh();
        else if (root != null) render();
        changed.run();
    }

    private void onEvent(Event event) {
        if (closed) return;
        if (event.topic() == Topic.STEP_CHANGED && handoff != null && handoff.planContext()
                && handoff.mode() != PlanMode.EXITED
                && event.subject() != null && event.subject().equals(handoff.stepId()) && !handoff.busy()) {
            handoff.reloadPlan().whenComplete((result, error) -> ui.run(this::onControllerChanged));
        }
        if (shot != null) {
            boolean relevant = shot.onExternalEvent(event.topic(), event.version());
            if (relevant && !planBlocked() && !shot.dirty() && !shot.leaveBlocked() && !shot.state().filterActive()) {
                shot.refreshOrder();
            }
            return;
        }
        if (script != null) {
            if (event.version() == null || script.assetId() == null
                    || !event.version().asset().equals(script.assetId())) return;
            if (script.readOnly()) {
                script.refreshPinned();
                return;
            }
            if (planBlocked() || script.dirty() || leaveBlocked()) return;
            script.refreshFromCurrent(ownedElsewhere);
            return;
        }
        if (planBar != null) planBar.refresh();
        if (novel != null) {
            if (event.topic() == Topic.CURRENT_CHANGED && event.version() != null
                    && event.version().asset().equals(novel.assetId())) {
                novel.refreshPointer();
            }
            return;
        }
        if (controller == null) return;
        if (controller.kind() == null || !NewDraftIntentCache.isSettings(controller.kind())) return;
        if (controller.assetId() == null) return;
        if (event.version() == null || !event.version().asset().equals(controller.assetId())) return;
        if (controller.readOnly()) {
            // A pinned historical version re-reads its own exact ref and keeps content/readOnly/location.
            controller.refreshPinned();
            return;
        }
        if (planBlocked() || controller.dirty() || leaveBlocked()) return;
        controller.refreshFromCurrent(ownedElsewhere);
    }

    private void finishLoading() {
        restoring = false;
        loaded = true;
        render();
        changed.run();
    }

    /** A restored draft may already own a committed or uncertain operation. Never resubmit it. */
    private void scanPending() {
        if (closed || !restoring) return;
        scanFailed = false;
        render();
        ui.deliver(recovery::scan).whenComplete((result, error) -> ui.run(() -> {
            if (closed || !restoring) return;
            if (error != null || result == null || result.status() != Status.OK) {
                scanFailed = true;
                render();
                changed.run();
                return;
            }
            // recover() installs the original key synchronously before starting receipt lookup.
            // From then on the editor itself protects the pending operation and offers verification.
            for (var operation : result.value()) {
                if (operation.key().action() == Action.SAVE_ASSET) {
                    if (frame != null && frame.ownsPending(operation)) {
                        if (!frame.hasPendingUnknown()) frame.recover(operation);
                        break;
                    }
                    if (controller != null && controller.ownsPending(operation)) {
                        if (!controller.hasPendingUnknown()) controller.recover(operation);
                        break;
                    }
                    if (script != null && script.ownsPending(operation)) {
                        if (!script.hasPendingUnknown()) script.recover(operation);
                        break;
                    }
                }
                if (novel != null && operation.key().action() == Action.SAVE_NOVEL) {
                    if (!novel.ownsPending(operation)) continue;
                    if (!novel.hasPendingUnknown()) novel.recover(operation);
                    break;
                }
                if (shot != null && operation.key().action() == Action.SAVE_SHOTS) {
                    if (!shot.ownsPending(operation)) continue;
                    if (!shot.hasPendingUnknown()) shot.recover(operation);
                    break;
                }
            }
            finishLoading();
        }));
    }

    @Override
    public Node content() {
        if (root == null) {
            root = new VBox(10);
            root.setMinSize(0, 0);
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
        if (handoff != null && planBar == null) {
            planBar = new PlanContextBar(services, workbench, ui, handoff, this::leaveBlocked,
                    this::onControllerChanged);
        }
        if (!loaded) {
            if (scanFailed) {
                placeholder.setText("无法核对上次保存结果。草稿已保留，请重试后继续编辑。");
                placeholder.getStyleClass().setAll("error");
                root.getChildren().setAll(placeholder, Ui.button("重试核对", Icon.REFRESH, this::retryScan));
            } else {
                placeholder.setText(restoring ? "正在恢复草稿并核对上次保存结果…" : "正在加载…");
                placeholder.getStyleClass().setAll("muted");
                root.getChildren().setAll(placeholder);
            }
            return;
        }
        if (frameError != null) {
            placeholder.setText(frameError);
            placeholder.getStyleClass().setAll("error");
            root.getChildren().setAll(placeholder);
            return;
        }
        if (frame != null) {
            if (framePane == null) {
                framePane = new HandEditPane(frame, workbench, null, saved -> changed.run());
                show(EditorLayout.scroll(framePane));
            }
            framePane.refresh();
            return;
        }
        if (novel != null) {
            if (novel.loadProblem() != null && !novel.loaded()) {
                placeholder.setText("加载失败：" + EditorText.describe(novel.loadProblem()));
                placeholder.getStyleClass().setAll("error");
                show(placeholder);
                return;
            }
            if (novelPane == null) {
                novelPane = new NovelEditorPane(novel, workbench);
                show(EditorLayout.scroll(novelPane));
            }
            novelPane.refresh();
            return;
        }
        if (script != null) {
            if (script.loadProblem() != null && !script.loaded()) {
                placeholder.setText("加载失败：" + EditorText.describe(script.loadProblem()));
                placeholder.getStyleClass().setAll("error");
                show(placeholder);
                return;
            }
            if (scriptPane == null) {
                scriptPane = new ScriptEditorPane(script, workbench, previews);
                show(EditorLayout.scroll(scriptPane));
            }
            scriptPane.refresh();
            return;
        }
        if (shot != null) {
            if (shot.loadProblem() != null && !shot.loaded()) {
                placeholder.setText("加载失败：" + EditorText.describe(shot.loadProblem()));
                placeholder.getStyleClass().setAll("error");
                show(placeholder);
                return;
            }
            if (shotPane == null) {
                shotPane = new ShotEditorPane(shot, workbench, previews);
                show(EditorLayout.scroll(shotPane));
            }
            shotPane.refresh();
            return;
        }
        if (controller == null) {
            placeholder.setText("编辑页尚未就绪。");
            placeholder.getStyleClass().setAll("muted");
            show(placeholder);
            return;
        }
        Kind kind = controller.kind();
        if (kind != null && NewDraftIntentCache.isSettings(kind)) {
            if (pane == null) {
                pane = new SettingsEditorPane(controller, workbench, previews);
                show(EditorLayout.scroll(pane));
            }
            pane.refresh();
            return;
        }
        show(placeholder);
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

    /** Each loaded editor page shares the same plan context bar when a plan step is bound. */
    private void show(Node page) {
        if (planBar != null) {
            planBar.refresh();
            root.getChildren().setAll(planBar, page);
        } else if (independentDraft) {
            var note = EditorLayout.wrap(Ui.label("已独立恢复草稿，保存不会推进计划。需要完成计划时，请从原步骤重新进入。", "warning"));
            note.setId("independent-draft-note");
            root.getChildren().setAll(note, page);
        } else {
            root.getChildren().setAll(page);
        }
    }

    private UUID planForLocation() {
        return handoff != null && handoff.planContext() && handoff.mode() != PlanMode.EXITED ? handoff.planId() : null;
    }

    private UUID stepForLocation() {
        return handoff != null && handoff.planContext() && handoff.mode() != PlanMode.EXITED ? handoff.stepId() : null;
    }

    private Location at(AssetId asset, Ref exact, DraftId draft, Position position, String linkPosition) {
        return new Location(View.EDIT, session, asset, exact, null, draft, position, linkPosition, null, null,
                planForLocation(), stepForLocation());
    }

    @Override
    public Location location() {
        if (frame != null) {
            if (initial.draft() != null && frame.savedRef() == null) return initial;
            if (frame.base() == null) return initial;
            return at(frame.base().asset(), frame.base(), null, null, null);
        }
        if (script != null) {
            if (script.draftIdentity()) return at(null, null, script.draftId(), null, null);
            if (!script.loaded()) return initial;
            Ref exact;
            if (script.readOnly() && script.base() != null) {
                exact = script.base();
            } else if (initial.exact() != null) {
                Ref base = script.base();
                exact = base != null && !base.equals(initial.exact()) ? base : initial.exact();
            } else {
                exact = null;
            }
            return at(script.assetId(), exact, null, exact == null ? null : initial.position(),
                    exact == null ? null : initial.linkPosition());
        }
        if (shot != null) {
            if (shot.draftIdentity() && shot.draftAddress() != null) {
                return at(null, null, shot.draftAddress(), null, null);
            }
            if (!shot.loaded()) return initial;
            ShotRow selected = shot.state().selectedRow();
            if (selected == null || selected.assetId() == null) {
                selected = shot.state().rows().stream().filter(row -> row.assetId() != null).findFirst().orElse(null);
            }
            if (selected != null) {
                boolean sameExact = initial.exact() != null && initial.exact().equals(selected.base());
                return at(selected.assetId(), selected.base(), null,
                        sameExact ? initial.position() : null, sameExact ? initial.linkPosition() : null);
            }
            if (initial.draft() != null) return at(null, null, initial.draft(), null, null);
            return initial;
        }
        if (novel != null) {
            if (novel.draftIdentity()) return at(null, null, novel.draftId(), null, null);
            if (!novel.loaded()) return initial;
            // ResourcesTree and the library both open the current novel by exact ref. An asset-only
            // route remains asset-only. A pinned historical tab never follows the current pointer.
            Ref exact = null;
            if (novel.readOnly() || initial.exact() != null || initial.draft() != null) exact = novel.baseN();
            return at(novel.assetId(), exact, null, exact == null ? null : initial.position(),
                    exact == null ? null : initial.linkPosition());
        }
        if (controller == null) {
            if (initial.draft() != null) return at(null, null, initial.draft(), null, null);
            return initial;
        }
        if (controller.draftIdentity()) return at(null, null, controller.draftId(), null, null);
        AssetId asset = controller.assetId() != null ? controller.assetId()
                : initial.asset() != null ? initial.asset()
                : initial.exact() != null ? initial.exact().asset() : null;
        Ref exact;
        if (controller.readOnly() && controller.base() != null) {
            exact = controller.base();
        } else if (initial.exact() != null) {
            // Editable tab opened with an exact ref (e.g. resource tree double-click): keep an exact
            // identity so the same current ref reuses this tab; follow the saved base after a commit.
            Ref base = controller.base();
            exact = base != null && !base.equals(initial.exact()) ? base : initial.exact();
        } else {
            exact = null;
        }
        var position = exact == null ? null : initial.position();
        var linkPosition = exact == null ? null : initial.linkPosition();
        return at(asset, exact, null, position, linkPosition);
    }

    @Override
    public void activate(Location target) {
        if (closed) return;
        if (target != null) {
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
        }
        if (scanFailed) retryScan();
        else if (framePane != null) framePane.refresh();
        else if (novelPane != null) novelPane.refresh();
        else if (scriptPane != null) scriptPane.refresh();
        else if (shotPane != null) shotPane.refresh();
        else if (pane != null) pane.refresh();
    }

    private void retryScan() {
        if (scanFailed) scanPending();
    }

    @Override public void deactivate() { }

    @Override
    public boolean dirty() {
        if (leaveBlocked()) return true;
        if (frame != null) return frame.dirty();
        if (script != null) return script.dirty();
        if (shot != null) return shot.dirty();
        if (novel != null) return novel.dirty();
        return controller != null && controller.dirty();
    }

    private boolean handoffAllowsSave() {
        return handoff == null || handoff.canSave();
    }

    private boolean canSaveActive() {
        if (frame != null) return frameError == null && frame.canSave();
        if (script != null) return script.canSave();
        if (shot != null) return shot.canSave();
        if (novel != null) return novel.canSave();
        return controller != null && controller.canSave();
    }

    @Override
    public Set<TabAction> enabled() {
        if (closed || !loaded || !handoffAllowsSave()) return Set.of();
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
        org.panelweft.editor.service.SaveCoordinator saves;
        if (frame != null) {
            stage = frame.save();
            saves = frame.saves();
        } else if (script != null) {
            stage = script.save();
            saves = script.saves();
        } else if (shot != null) {
            stage = shot.save();
            saves = shot.saves();
        } else if (novel != null) {
            stage = novel.save();
            saves = novel.saves();
        } else {
            stage = controller.save();
            saves = controller.saves();
        }
        return stage.thenCompose(result -> {
            if (result.status() != Status.OK) {
                return EditorResults.completed(new Result<Unit>(result.status(), null, result.problem()));
            }
            var key = result.value().key();
            return saves.awaitDelivery(key).thenApply(delivery -> {
                // The business result is final. A failed acknowledgement keeps the page open
                // via dirty()/leaveBlocked(), and can only be retried with this operation key.
                if (!closed && delivery.status() != Status.OK && saves.pendingAcknowledgements().contains(key)) {
                    workbench.notifyUser("版本已保存，结果确认失败，请重试确认交付", Optional.empty());
                    return EditorResults.ok(Unit.DONE);
                }
                return delivery;
            });
        });
    }

    /** UI/test choice for the leave three-way dialog; consumed by the next requestLeave. */
    public void chooseLeave(Leave choice) {
        leave.choose(choice);
    }

    private DraftId activeDraftId() {
        if (frame != null) return frame.draftId();
        if (script != null) return script.draftId();
        if (shot != null) return shot.orderDraftId();
        if (novel != null) return novel.draftId();
        if (controller != null) return controller.draftId();
        return initial.draft();
    }

    @Override
    public CompletionStage<Result<Leave>> requestLeave() {
        if (closed) return EditorResults.completed(EditorResults.ok(Leave.CLEAN));
        if (restoring) {
            workbench.notifyUser(scanFailed ? "请先重试核对上次保存结果" : "请等待草稿恢复完成", Optional.empty());
            return EditorResults.completed(EditorResults.ok(Leave.CANCEL));
        }
        if (leaveBlocked()) {
            workbench.notifyUser("请等待保存完成，或先核对原操作并确认交付", Optional.empty());
            leave.clearChoice();
            return EditorResults.completed(EditorResults.ok(Leave.CANCEL));
        }
        if (!dirty()) {
            leave.clearChoice();
            return EditorResults.completed(EditorResults.ok(Leave.CLEAN));
        }
        boolean canSave = enabled().contains(TabAction.SAVE);
        return EditorResults.completed(leave.requestLeave(false, true, canSave, activeDraftId(), sequence()));
    }

    @Override
    public CompletionStage<Result<Unit>> discardConfirmed() {
        if (closed || restoring) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        if (leaveBlocked()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "保存结果待核对"));
        }
        Result<Unit> consent = leave.confirmDiscard(activeDraftId(), sequence());
        if (consent.status() != Status.OK) return EditorResults.completed(consent);
        if (frame != null) return frame.discardConfirmed(frame.sequence());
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
        changed = () -> { };
        ownedElsewhere = ref -> false;
        dispatchToken.invalidate();
        router.close();
        if (planBar != null) planBar.close();
        if (frame != null) frame.close();
        if (pane != null) pane.dispose();
        if (previews != null) previews.close();
        if (controller != null) controller.close();
        if (novel != null) novel.close();
        if (script != null) script.close();
        if (shot != null) shot.close();
        if (handoff != null) handoff.close();
    }
}

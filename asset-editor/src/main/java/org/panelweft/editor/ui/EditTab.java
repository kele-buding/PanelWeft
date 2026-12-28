package org.panelweft.editor.ui;

import java.util.Set;
import java.util.concurrent.CompletionStage;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import org.panelweft.api.Action;
import org.panelweft.api.AssetId;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.Kind;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Topic;
import org.panelweft.api.Unit;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.runtime.EditorEventRouter;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.PendingRecoveryCoordinator;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;
import org.panelweft.ui.WorkspaceTab;

/**
 * EDIT tab container. Milestone D1-D2 wires CHARACTER/SCENE/PROP settings through
 * SettingsEditorController; other editor kinds show a deferred placeholder until their
 * own development days. A location that carries a draft id always restores that draft
 * (the project page's draft menu passes asset+draft together). Plan/step locations are
 * blocked until PlanStepHandoff is implemented, so a save can never bypass Write.step.
 * Pending SAVE_ASSET operations of the same draft/asset are recovered from the original
 * key when the tab opens.
 */
public final class EditTab implements WorkspaceTab {
    private static final Set<Topic> TOPICS = Set.of(Topic.VERSION_CREATED, Topic.CURRENT_CHANGED,
            Topic.ASSET_STATE_CHANGED, Topic.LINKS_CHANGED, Topic.ISSUES_CHANGED, Topic.ORDER_CHANGED);

    private final Session session;
    private final Workbench workbench;
    private final UiScheduler ui;
    private final Location initial;
    private final SettingsEditorController controller;
    private final EditorEventRouter router;
    private final PendingRecoveryCoordinator recovery;
    private final boolean planBlocked;
    private VBox root;
    private Label placeholder;
    private SettingsEditorPane pane;
    private boolean loaded;
    private boolean closed;
    private Long consentSequence;
    private boolean externalChange;

    public EditTab(EditorServices services, Workbench workbench, UiScheduler ui, Location target,
                   NewDraftIntentCache intents) {
        this.session = target.session();
        this.workbench = workbench;
        this.ui = ui;
        this.initial = target;
        this.router = new EditorEventRouter(services.events(), ui);
        this.planBlocked = target.plan() != null || target.step() != null;
        if (planBlocked) {
            // D6-D7 (A-DD-W10) delivers PlanStepHandoff; until then never open an unstepped editor.
            this.controller = null;
            this.recovery = null;
            return;
        }
        this.recovery = new PendingRecoveryCoordinator(session, services.projects(), ui);
        SettingsEditorController created;
        if (target.draft() != null) {
            Kind intent = intents.consume(target.draft()).orElse(null);
            if (intent != null && NewDraftIntentCache.isSettings(intent)) {
                created = SettingsEditorController.newDraft(session, intent, target.draft(),
                        services.queries(), services.drafts(), services.commands(), services.projects(),
                        ui, () -> !closed, this::onControllerChanged);
            } else {
                // The project page draft menu opens existing-asset drafts as asset + draft.
                created = SettingsEditorController.openDraft(session, target.draft(),
                        services.queries(), services.drafts(), services.commands(), services.projects(),
                        ui, () -> !closed, this::onControllerChanged);
            }
        } else {
            AssetId asset = target.asset() != null ? target.asset()
                    : target.exact() != null ? target.exact().asset() : null;
            created = SettingsEditorController.open(session, asset, target.exact(),
                    services.queries(), services.drafts(), services.commands(), services.projects(),
                    ui, () -> !closed, this::onControllerChanged);
        }
        this.controller = created;
        this.router.bind(session, TOPICS, this::onEvent);
        controller.loading().whenComplete((ignored, error) -> ui.run(() -> {
            if (closed) return;
            loaded = true;
            render();
            scanPending();
        }));
    }

    public SettingsEditorController controller() {
        return controller;
    }

    public boolean planBlocked() {
        return planBlocked;
    }

    private void onControllerChanged() {
        if (closed || controller == null) return;
        if (pane != null) pane.refresh();
        else if (root != null) render();
    }

    private void onEvent(org.panelweft.api.Event event) {
        if (closed || controller == null || controller.kind() == null
                || !NewDraftIntentCache.isSettings(controller.kind())) return;
        if (controller.assetId() == null) return;
        if (event.version() == null || !event.version().asset().equals(controller.assetId())) return;
        if (controller.dirty() || controller.saving() || controller.hasPendingUnknown()) {
            externalChange = true;
            return;
        }
        controller.refreshFromCurrent();
    }

    private void scanPending() {
        if (closed || controller == null || recovery == null) return;
        recovery.scan().whenComplete((result, error) -> ui.run(() -> {
            if (closed || controller == null || result == null || result.status() != Status.OK) return;
            for (var operation : result.value()) {
                if (operation.key().action() != Action.SAVE_ASSET) continue;
                if (!controller.ownsPending(operation)) continue;
                if (controller.hasPendingUnknown()) return;
                controller.recover(operation);
                return;
            }
        }));
    }

    @Override
    public Node content() {
        if (root == null) {
            root = new VBox(10);
            placeholder = new Label(planBlocked
                    ? "计划内手工步骤（步骤交接）将在后续阶段接入；当前不开放编辑与保存。"
                    : "正在加载…");
            placeholder.setWrapText(true);
            placeholder.getStyleClass().add(planBlocked ? "hint" : "muted");
            root.getChildren().add(placeholder);
            render();
        }
        return root;
    }

    private void render() {
        if (root == null || closed || planBlocked || controller == null) return;
        if (!loaded) {
            placeholder.setText("正在加载…");
            return;
        }
        Kind kind = controller.kind();
        if (kind != null && NewDraftIntentCache.isSettings(kind)) {
            if (pane == null) {
                pane = new SettingsEditorPane(controller, workbench);
                root.getChildren().setAll(pane);
            }
            pane.refresh();
            return;
        }
        if (controller.loadProblem() != null) {
            placeholder.setText("编辑页加载失败：" + EditorText.describe(controller.loadProblem()));
            placeholder.getStyleClass().setAll("error");
        } else if (kind == null && controller.saveStatus() == org.panelweft.editor.model.SaveStatus.CLEAN
                && initial.draft() != null && !controller.hasPendingUnknown()) {
            placeholder.setText("草稿不存在或已清理；可从资料库重新打开资产。");
            placeholder.getStyleClass().setAll("muted");
        } else {
            placeholder.setText("该类型（" + EditorText.kind(kind) + "）编辑页将在后续阶段接入。");
            placeholder.getStyleClass().setAll("hint");
        }
    }

    @Override
    public Location location() {
        if (planBlocked || controller == null) return initial;
        AssetId asset = controller.assetId() != null ? controller.assetId() : initial.asset();
        DraftId draft = asset == null ? controller.draftId() : null;
        org.panelweft.api.Ref exact = controller.readOnly() && initial.exact() != null ? initial.exact() : null;
        // RouteChecks requires exact for position/linkPosition; drop them once the exact ref is not kept.
        var position = exact == null ? null : initial.position();
        var linkPosition = exact == null ? null : initial.linkPosition();
        return new Location(View.EDIT, session, asset, exact, null, draft, position,
                linkPosition, null, null, null, null);
    }

    @Override
    public void activate(Location target) {
        if (closed || planBlocked) return;
        if (pane != null) pane.refresh();
    }

    @Override public void deactivate() { }

    @Override
    public boolean dirty() {
        return controller != null && (controller.dirty() || controller.hasPendingUnknown());
    }

    @Override
    public Set<TabAction> enabled() {
        return controller != null && controller.canSave() ? Set.of(TabAction.SAVE) : Set.of();
    }

    @Override
    public CompletionStage<Result<Unit>> execute(TabAction action) {
        if (controller == null || action != TabAction.SAVE || !enabled().contains(TabAction.SAVE)) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT,
                    planBlocked ? "计划内手工步骤尚未接入" : "当前不能保存"));
        }
        return controller.save().thenApply(result -> result.status() == Status.OK
                ? EditorResults.ok(Unit.DONE)
                : new Result<Unit>(result.status(), null, result.problem()));
    }

    @Override
    public CompletionStage<Result<Leave>> requestLeave() {
        if (closed || controller == null) return EditorResults.completed(EditorResults.ok(Leave.CLEAN));
        if (controller.hasPendingUnknown() || controller.saving()) {
            return EditorResults.completed(EditorResults.ok(Leave.CANCEL));
        }
        if (!controller.dirty()) return EditorResults.completed(EditorResults.ok(Leave.CLEAN));
        consentSequence = controller.sequence();
        return EditorResults.completed(EditorResults.ok(Leave.DISCARD));
    }

    @Override
    public CompletionStage<Result<Unit>> discardConfirmed() {
        if (controller == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有可放弃的编辑"));
        }
        if (controller.hasPendingUnknown() || controller.saving()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "保存结果待核对"));
        }
        if (consentSequence == null || consentSequence != controller.sequence()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "编辑已变化，拒绝旧放弃"));
        }
        return controller.discardConfirmed();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        router.close();
        if (controller != null) controller.close();
    }
}

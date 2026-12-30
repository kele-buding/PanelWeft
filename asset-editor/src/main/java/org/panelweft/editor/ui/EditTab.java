package org.panelweft.editor.ui;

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
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Problem;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Topic;
import org.panelweft.api.Unit;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.runtime.EditorEventRouter;
import org.panelweft.editor.runtime.PreviewLoader;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.NovelEditorController;
import org.panelweft.editor.service.PendingRecoveryCoordinator;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.Ui;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;
import org.panelweft.ui.WorkspaceTab;

/**
 * EDIT tab container. Settings (CHARACTER/SCENE/PROP) and novel (NOVEL) editors are
 * supported; other kinds keep their deferred placeholder. A location that carries a
 * draft id restores that draft (settings or whole-book novel draft). Plan/step locations
 * stay blocked until PlanStepHandoff is implemented, so a save never bypasses Write.step.
 */
public final class EditTab implements WorkspaceTab {
    private static final Set<Topic> TOPICS = Set.of(Topic.VERSION_CREATED, Topic.CURRENT_CHANGED,
            Topic.ASSET_STATE_CHANGED, Topic.LINKS_CHANGED, Topic.ISSUES_CHANGED, Topic.ORDER_CHANGED);

    private final EditorServices services;
    private final Session session;
    private final Workbench workbench;
    private final UiScheduler ui;
    private final Location initial;
    private final EditorEventRouter router;
    private final PendingRecoveryCoordinator recovery;
    private final PreviewLoader previews;
    private final RequestToken dispatchToken = new RequestToken();
    private final boolean planBlocked;

    private SettingsEditorController controller;
    private NovelEditorController novel;
    private VBox root;
    private Label placeholder;
    private SettingsEditorPane pane;
    private NovelEditorPane novelPane;
    private boolean loaded;
    private boolean restoring;
    private boolean scanFailed;
    private boolean closed;
    private Long consentSequence;
    private Runnable changed = () -> { };
    private java.util.function.Predicate<Ref> ownedElsewhere = ref -> false;

    public EditTab(EditorServices services, Workbench workbench, UiScheduler ui, Location target,
                   NewDraftIntentCache intents) {
        this.services = services;
        this.session = target.session();
        this.workbench = workbench;
        this.ui = ui;
        this.initial = target;
        this.router = new EditorEventRouter(services.events(), ui);
        this.planBlocked = target.plan() != null || target.step() != null;
        if (planBlocked) {
            // D6-D7 (A-DD-W10) delivers PlanStepHandoff; until then never open an unstepped editor.
            this.recovery = null;
            this.previews = null;
            return;
        }
        this.recovery = new PendingRecoveryCoordinator(session, services.projects(), ui);
        this.previews = new PreviewLoader(session, services.resources(), ui, () -> !closed,
                PreviewLoader.javaFxDecoder());
        this.router.bind(session, TOPICS, this::onEvent);
        if (target.draft() != null) {
            Kind intent = intents.consume(target.draft()).orElse(null);
            if (intent != null && NewDraftIntentCache.isSettings(intent)) {
                controller = SettingsEditorController.newDraft(session, intent, target.draft(),
                        services.queries(), services.drafts(), services.commands(), services.projects(),
                        ui, () -> !closed, this::onControllerChanged);
                attachSettingsLoading();
            } else {
                restoring = true;
                dispatchDraft(target.draft());
            }
        } else {
            AssetId asset = target.asset() != null ? target.asset()
                    : target.exact() != null ? target.exact().asset() : null;
            controller = SettingsEditorController.open(session, asset, target.exact(),
                    services.queries(), services.drafts(), services.commands(), services.projects(),
                    ui, () -> !closed, this::onControllerChanged);
            attachSettingsLoading();
        }
    }

    public SettingsEditorController controller() {
        return controller;
    }

    public NovelEditorController novelController() {
        return novel;
    }

    public boolean planBlocked() {
        return planBlocked;
    }

    /** Window-local adapter for the workbench. No controller or stored draft is shared across tabs. */
    public void onChanged(Runnable listener) {
        if (!closed) changed = java.util.Objects.requireNonNull(listener);
    }

    public void otherWriter(java.util.function.Predicate<Ref> owner) {
        if (!closed) ownedElsewhere = java.util.Objects.requireNonNull(owner);
    }

    public boolean isReadOnly() {
        return planBlocked || (novel != null ? novel.readOnly() : controller != null && controller.readOnly());
    }

    public boolean ready() { return loaded; }

    public String displayTitle() {
        if (!loaded || controller == null && novel == null) return "编辑";
        String name = novel != null ? novel.state().name() : controller.state().name();
        long version = novel != null ? novel.state().versionNumber() : controller.state().versionNumber();
        if (name == null || name.isBlank()) name = novel != null ? "原文" :
                controller.kind() == null ? "编辑" : "新建" + EditorText.kind(controller.kind());
        String suffix = isReadOnly() ? " · 只读" : location().draft() == null ? "" : " · 草稿";
        return name + (version > 0 ? " V" + version : "") + suffix;
    }

    public Ref baseRef() {
        return novel != null ? novel.baseN() : controller != null ? controller.base() : null;
    }

    public DraftId draftId() {
        return novel != null ? novel.draftId() : controller != null ? controller.draftId() : initial.draft();
    }

    public long sequence() {
        return novel != null ? novel.sequence() : controller != null ? controller.sequence() : 0;
    }

    public boolean leaveBlocked() {
        if (restoring) return true;
        return novel != null ? novel.leaveBlocked() : controller != null && (controller.hasPendingUnknown()
                || controller.saving() || controller.saves().acknowledging() || controller.hasPendingAck());
    }

    /** Whole-project close must finish removing an untouched placeholder while its session is valid. */
    public CompletionStage<Result<Unit>> cleanupPlaceholder() {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (leaveBlocked()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        if (controller == null || !controller.isUntouchedPlaceholder()) {
            return EditorResults.completed(EditorResults.ok(Unit.DONE));
        }
        return controller.cleanupPlaceholder();
    }

    public boolean ownsPending(PendingOperation operation) {
        if (closed || planBlocked || operation == null || !session.project().equals(operation.key().project())) {
            return false;
        }
        if (restoring && operation.submitted() != null) {
            return initial.draft().equals(operation.submitted().draft());
        }
        return novel != null ? novel.saves().ownsPending(operation)
                : controller != null && controller.saves().ownsPending(operation);
    }

    /** A successful flush keeps the draft dirty relative to the official version. */
    public CompletionStage<Result<Unit>> keepDraft() {
        if (closed || !loaded || isReadOnly() || leaveBlocked() || !dirty()) {
            return EditorResults.completedFailure(Code.STATE_CONFLICT);
        }
        long approved = sequence();
        var drafts = novel != null ? novel.drafts() : controller.drafts();
        return drafts.keepCurrent().thenApply(result ->
                closed || approved != sequence() || leaveBlocked()
                        ? EditorResults.failed(Code.STATE_CONFLICT) : result);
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
                            workbench.notifyUser("整书草稿与定位资产不符，请核对草稿", java.util.Optional.empty());
                            finishLoading();
                            return;
                        }
                        openNovelDraft(draftId);
                        return;
                    }
                    if (edit instanceof AssetEdit assetEdit && NewDraftIntentCache.isSettings(assetEdit.kind())) {
                        controller = SettingsEditorController.openDraft(session, draftId,
                                services.queries(), services.drafts(), services.commands(), services.projects(),
                                ui, () -> !closed, this::onControllerChanged);
                        attachSettingsLoading();
                        return;
                    }
                    // Let the settings controller surface the "not a settings draft" problem.
                    controller = SettingsEditorController.openDraft(session, draftId,
                            services.queries(), services.drafts(), services.commands(), services.projects(),
                            ui, () -> !closed, this::onControllerChanged);
                    attachSettingsLoading();
                }));
    }

    private void attachSettingsLoading() {
        SettingsEditorController active = controller;
        if (active == null) return;
        active.loading().whenComplete((ignored, error) -> ui.run(() -> {
            if (closed || controller != active) return;
            if (controller.loadProblem() == null && controller.kind() == Kind.NOVEL && controller.base() != null) {
                Ref novelRef = controller.base();
                boolean pinned = controller.readOnly();
                controller.close();
                controller = null;
                openNovel(novelRef, pinned);
                return;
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
        novel.loading().whenComplete((ignored, error) -> ui.run(() -> {
            if (closed) return;
            scanPending();
        }));
    }

    private void onControllerChanged() {
        if (closed) return;
        if (novelPane != null && novel != null) novelPane.refresh();
        else if (pane != null && controller != null) pane.refresh();
        else if (root != null) render();
        changed.run();
    }

    private void onEvent(Event event) {
        if (closed) return;
        if (novel != null) {
            if (event.topic() == Topic.CURRENT_CHANGED && event.version().asset().equals(novel.assetId())) {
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
        if (controller.dirty() || leaveBlocked()) return;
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
                if (controller != null && operation.key().action() == Action.SAVE_ASSET) {
                    if (!controller.ownsPending(operation)) continue;
                    if (!controller.hasPendingUnknown()) controller.recover(operation);
                    break;
                }
                if (novel != null && operation.key().action() == Action.SAVE_NOVEL) {
                    if (!novel.ownsPending(operation)) continue;
                    if (!novel.hasPendingUnknown()) novel.recover(operation);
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
        if (root == null || closed || planBlocked) return;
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
        if (novel != null) {
            if (novel.loadProblem() != null && !novel.loaded()) {
                placeholder.setText("加载失败：" + EditorText.describe(novel.loadProblem()));
                placeholder.getStyleClass().setAll("error");
                root.getChildren().setAll(placeholder);
                return;
            }
            if (novelPane == null) {
                novelPane = new NovelEditorPane(novel, workbench);
                root.getChildren().setAll(EditorLayout.scroll(novelPane));
            }
            novelPane.refresh();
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
            if (pane == null) {
                pane = new SettingsEditorPane(controller, workbench, previews);
                root.getChildren().setAll(EditorLayout.scroll(pane));
            }
            pane.refresh();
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

    @Override
    public Location location() {
        if (planBlocked) return initial;
        if (novel != null) {
            if (novel.draftIdentity()) {
                return new Location(View.EDIT, session, null, null, null, novel.draftId(), null, null,
                        null, null, null, null);
            }
            if (!novel.loaded()) return initial;
            // ResourcesTree and the library both open the current novel by exact ref. An asset-only
            // route remains asset-only. A pinned historical tab never follows the current pointer.
            Ref exact = null;
            if (novel.readOnly() || initial.exact() != null || initial.draft() != null) exact = novel.baseN();
            return new Location(View.EDIT, session, novel.assetId(), exact, null, null,
                    exact == null ? null : initial.position(), exact == null ? null : initial.linkPosition(),
                    null, null, null, null);
        }
        if (controller == null) {
            // Loading: keep a stable identity. Draft locations stay draft-addressed; asset/exact
            // locations keep their asset/exact identity until the controller decides read-only.
            if (initial.draft() != null) {
                return new Location(View.EDIT, session, null, null, null, initial.draft(), null, null,
                        null, null, null, null);
            }
            return initial;
        }
        if (controller.draftIdentity()) {
            // New/restored draft before its first formal save: addressed by draft id so another
            // draft of the same asset never reuses this tab.
            return new Location(View.EDIT, session, null, null, null, controller.draftId(), null, null,
                    null, null, null, null);
        }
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
        return new Location(View.EDIT, session, asset, exact, null, null, position,
                linkPosition, null, null, null, null);
    }

    @Override
    public void activate(Location target) {
        if (closed || planBlocked) return;
        if (target != null) {
            if (target.view() != View.EDIT || !session.equals(target.session())) return;
            if (controller != null) {
                if (target.draft() != null && !target.draft().equals(controller.draftId())) {
                    workbench.notifyUser("当前标签正在编辑另一份草稿，请先保存或放弃后再切换", java.util.Optional.empty());
                    return;
                }
                if (target.asset() != null && controller.assetId() != null
                        && !target.asset().equals(controller.assetId())) {
                    workbench.notifyUser("当前标签正在编辑另一项资产", java.util.Optional.empty());
                    return;
                }
            }
            if (novel != null) {
                if (target.draft() != null && !target.draft().equals(novel.draftId())) {
                    workbench.notifyUser("当前标签正在编辑另一份草稿，请先保存或放弃后再切换", java.util.Optional.empty());
                    return;
                }
                Location current = location();
                if (target.exact() != null && !target.exact().equals(current.exact())
                        || novel.readOnly() && target.exact() == null
                        || current.draft() != null && target.draft() == null
                        || target.asset() != null && novel.assetId() != null && !target.asset().equals(novel.assetId())) {
                    workbench.notifyUser("目标与当前原文版本不同，请另开对应版本", java.util.Optional.empty());
                    return;
                }
            }
        }
        if (scanFailed) retryScan();
        else if (novelPane != null) novelPane.refresh();
        else if (pane != null) pane.refresh();
    }

    private void retryScan() {
        if (scanFailed) scanPending();
    }

    @Override public void deactivate() { }

    @Override
    public boolean dirty() {
        return leaveBlocked() || (novel != null ? novel.dirty() : controller != null && controller.dirty());
    }

    @Override
    public Set<TabAction> enabled() {
        if (closed || !loaded) return Set.of();
        if (novel != null) return novel.canSave() ? Set.of(TabAction.SAVE) : Set.of();
        return controller != null && controller.canSave() ? Set.of(TabAction.SAVE) : Set.of();
    }

    @Override
    public CompletionStage<Result<Unit>> execute(TabAction action) {
        if (action != TabAction.SAVE || !enabled().contains(TabAction.SAVE)) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT,
                    planBlocked ? "计划内手工步骤尚未接入" : "当前不能保存"));
        }
        CompletionStage<Result<org.panelweft.api.Receipt>> stage =
                novel != null ? novel.save() : controller.save();
        var saves = novel != null ? novel.saves() : controller.saves();
        return stage.thenCompose(result -> {
            if (result.status() != Status.OK) {
                return EditorResults.completed(new Result<Unit>(result.status(), null, result.problem()));
            }
            var key = result.value().key();
            return saves.awaitDelivery(key).thenApply(delivery -> {
                // The business result is final. A failed acknowledgement keeps the page open
                // via dirty()/leaveBlocked(), and can only be retried with this operation key.
                if (!closed && delivery.status() != Status.OK && saves.pendingAcknowledgements().contains(key)) {
                    workbench.notifyUser("版本已保存，结果确认失败，请重试确认交付", java.util.Optional.empty());
                    return EditorResults.ok(Unit.DONE);
                }
                return delivery;
            });
        });
    }

    @Override
    public CompletionStage<Result<Leave>> requestLeave() {
        if (closed) return EditorResults.completed(EditorResults.ok(Leave.CLEAN));
        if (restoring) {
            workbench.notifyUser(scanFailed ? "请先重试核对上次保存结果" : "请等待草稿恢复完成", java.util.Optional.empty());
            return EditorResults.completed(EditorResults.ok(Leave.CANCEL));
        }
        if (novel != null) {
            if (novel.leaveBlocked()) {
                workbench.notifyUser("请等待保存完成，或先核对原操作并确认交付", java.util.Optional.empty());
                return EditorResults.completed(EditorResults.ok(Leave.CANCEL));
            }
            if (!novel.dirty()) return EditorResults.completed(EditorResults.ok(Leave.CLEAN));
            consentSequence = novel.sequence();
            return EditorResults.completed(EditorResults.ok(Leave.DISCARD));
        }
        if (controller == null) return EditorResults.completed(EditorResults.ok(Leave.CLEAN));
        if (leaveBlocked()) {
            workbench.notifyUser("请等待保存完成，或先核对原操作并确认交付", java.util.Optional.empty());
            return EditorResults.completed(EditorResults.ok(Leave.CANCEL));
        }
        if (!controller.dirty()) return EditorResults.completed(EditorResults.ok(Leave.CLEAN));
        consentSequence = controller.sequence();
        return EditorResults.completed(EditorResults.ok(Leave.DISCARD));
    }

    @Override
    public CompletionStage<Result<Unit>> discardConfirmed() {
        if (closed || restoring) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        if (novel != null) {
            if (novel.leaveBlocked()) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "保存结果待核对"));
            }
            if (consentSequence == null || consentSequence != novel.sequence()) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "编辑已变化，拒绝旧放弃"));
            }
            consentSequence = null;
            return novel.discardConfirmed();
        }
        if (controller == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有可放弃的编辑"));
        }
        if (leaveBlocked()) {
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
        changed = () -> { };
        ownedElsewhere = ref -> false;
        dispatchToken.invalidate();
        router.close();
        if (pane != null) pane.dispose();
        if (previews != null) previews.close();
        if (controller != null) controller.close();
        if (novel != null) novel.close();
    }
}

package org.panelweft.editor.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Binding;
import org.panelweft.api.Change;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Problem;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Summary;
import org.panelweft.api.TextContent;
import org.panelweft.api.Unit;
import org.panelweft.api.Use;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.model.DraftState;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.ReferenceSlot;
import org.panelweft.editor.model.SaveAttempt;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.model.SettingsEditState;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;

/**
 * Settings editor for CHARACTER / SCENE / PROP. One form switches fields by kind; existing
 * assets load their exact detail, drafts restore the latest staged snapshot, and every
 * formal save goes through the shared SaveCoordinator (CHECK / UNKNOWN / rebase / recovery).
 */
public final class SettingsEditorController implements SaveCoordinator.Target, AutoCloseable {
    private final Session session;
    private final AssetQueryService queries;
    private final AssetCommandService commands;
    private final ProjectService projects;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;
    private final DraftCoordinator drafts;
    private final SaveCoordinator saves;
    private final SettingsEditState state = new SettingsEditState();
    private final RequestToken loadToken = new RequestToken();

    private final CompletableFuture<Void> loadDone = new CompletableFuture<>();
    private boolean closed;
    private Problem loadProblem;

    private SettingsEditorController(Session session, DraftId draftId, AssetQueryService queries,
                                     DraftService draftsService, AssetCommandService commands,
                                     ProjectService projects, UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        this.session = Objects.requireNonNull(session, "session");
        this.queries = Objects.requireNonNull(queries, "queries");
        Objects.requireNonNull(draftsService, "draftsService");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.projects = Objects.requireNonNull(projects, "projects");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
        state.draftId(draftId);
        this.drafts = new DraftCoordinator(session, draftId, draftsService, ui, this.alive, this::onDraftState);
        this.saves = new SaveCoordinator(session, commands, projects, drafts, ui, this.alive, this::onSaveState);
    }

    public static SettingsEditorController newDraft(Session session, Kind kind, DraftId draftId,
                                                    AssetQueryService queries, DraftService drafts,
                                                    AssetCommandService commands, ProjectService projects,
                                                    UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        if (!NewDraftIntentCache.isSettings(kind)) {
            throw new IllegalArgumentException("只支持角色、场景、道具设定");
        }
        Objects.requireNonNull(draftId, "draftId");
        var controller = new SettingsEditorController(session, draftId, queries, drafts, commands,
                projects, ui, alive, listener);
        controller.state.kind(kind);
        controller.state.saveStatus(SaveStatus.CLEAN);
        controller.loadDone.complete(null);
        return controller;
    }

    /** Opens an existing asset by identity (current version) or pins an exact ref for read-only display. */
    public static SettingsEditorController open(Session session, AssetId assetId, Ref exact,
                                                AssetQueryService queries, DraftService drafts,
                                                AssetCommandService commands, ProjectService projects,
                                                UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        Objects.requireNonNull(assetId, "assetId");
        var controller = new SettingsEditorController(session, new DraftId(UUID.randomUUID()), queries,
                drafts, commands, projects, ui, alive, listener);
        controller.load(assetId, exact);
        return controller;
    }

    /** Restores an editor from a draft id (e.g. reopened from a pending operation location). */
    public static SettingsEditorController openDraft(Session session, DraftId draftId,
                                                     AssetQueryService queries, DraftService drafts,
                                                     AssetCommandService commands, ProjectService projects,
                                                     UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        Objects.requireNonNull(draftId, "draftId");
        var controller = new SettingsEditorController(session, draftId, queries, drafts, commands,
                projects, ui, alive, listener);
        controller.loadDraft();
        return controller;
    }

    /** Builds the editor state for a pending SAVE_ASSET operation; recover() reads its original receipt. */
    public static SettingsEditorController forRecovery(Session session, DraftId draftId,
                                                       AssetQueryService queries, DraftService drafts,
                                                       AssetCommandService commands, ProjectService projects,
                                                       UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        Objects.requireNonNull(draftId, "draftId");
        var controller = new SettingsEditorController(session, draftId, queries, drafts, commands,
                projects, ui, alive, listener);
        controller.state.saveStatus(SaveStatus.AWAITING_VERIFY);
        controller.loadDone.complete(null);
        return controller;
    }

    public SettingsEditState state() { return state; }
    public Session session() { return session; }
    public DraftCoordinator drafts() { return drafts; }
    public SaveCoordinator saves() { return saves; }
    public DraftId draftId() { return drafts.draftId(); }
    public Kind kind() { return state.kind(); }
    public AssetId assetId() { return state.assetId(); }
    public Ref base() { return state.base(); }
    public long sequence() { return drafts.sequence(); }
    public boolean dirty() { return drafts.dirty(); }
    public boolean closed() { return closed; }
    public SaveStatus saveStatus() { return saves.status(); }
    public PendingCheck pendingCheck() { return saves.pendingCheck(); }
    public boolean hasPendingUnknown() { return saves.hasPendingUnknown(); }
    public SaveAttempt inFlight() { return saves.inFlight(); }
    public boolean readOnly() { return state.readOnly(); }
    public boolean draftConflict() { return drafts.conflict(); }
    public CompletionStage<Void> loading() { return loadDone; }
    public Problem loadProblem() { return loadProblem; }
    public boolean saving() { return saves.status() == SaveStatus.SAVING; }

    /** True when the toolbar Save action may run. UNKNOWN/CHECK/read-only block a new submission. */
    public boolean canSave() {
        return !closed && dirty() && !state.readOnly() && !hasPendingUnknown()
                && pendingCheck() == null && !saving() && state.kind() != null
                && NewDraftIntentCache.isSettings(state.kind());
    }

    private void changed() {
        if (!closed) listener.run();
    }

    private void onDraftState(DraftState snapshot) {
        state.sequence(snapshot.sequence());
        changed();
    }

    private void onSaveState() {
        state.saveStatus(saves.status());
        if (saves.lastProblem() != null) state.pendingProblem(saves.lastProblem());
        changed();
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
    }

    // ---------------------------------------------------------------- loading

    private void load(AssetId assetId, Ref exact) {
        long token = loadToken.next();
        state.saveStatus(SaveStatus.DIRTY);
        CompletionStage<Result<Detail>> stage;
        if (exact != null) {
            stage = queries.detail(new Query(session, UUID.randomUUID()), exact);
        } else {
            stage = queries.summary(new Query(session, UUID.randomUUID()), assetId)
                    .thenCompose(summary -> summary.status() == Status.OK
                            ? queries.detail(new Query(session, UUID.randomUUID()), summary.value().current())
                            : CompletableFuture.completedFuture(new Result<Detail>(summary.status(), null, summary.problem())));
        }
        EditorResults.guard(stage).whenComplete((detail, error) -> ui.run(() -> {
            if (!live() || !loadToken.accepts(token)) return;
            if (detail == null || detail.status() != Status.OK) {
                loadProblem = detail == null ? EditorResults.problem(Code.PERSISTENCE_ERROR, "读取详情失败", null)
                        : detail.problem();
                state.pendingProblem(loadProblem);
                state.saveStatus(SaveStatus.FAILED);
                changed();
                loadDone.complete(null);
                return;
            }
            boolean historical = exact != null && !exact.equals(detail.value().info().current());
            applyDetail(detail.value(), historical);
            loadSummaryCount(assetId);
            changed();
            loadDone.complete(null);
        }));
    }

    private void loadSummaryCount(AssetId assetId) {
        EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), assetId))
                .whenComplete((summary, error) -> ui.run(() -> {
                    if (!live()) return;
                    if (summary != null && summary.status() == Status.OK) {
                        state.versionCount(summary.value().versionCount());
                        state.currentVersionNumber(summary.value().currentVersionNumber());
                        changed();
                    }
                }));
    }

    private void applyDetail(Detail detail, boolean historical) {
        state.kind(detail.kind());
        state.name(detail.name());
        state.description(detail.content() instanceof TextContent text ? text.text() : "");
        state.base(detail.info().ref());
        state.baseLinkRevision(detail.linkRevision());
        state.assetId(detail.info().ref().asset());
        state.versionNumber(detail.info().versionNumber());
        state.currentVersionNumber(detail.info().currentVersionNumber());
        state.readOnly(historical);
        state.baseChanged(false);
        state.pendingProblem(null);
        state.saveStatus(SaveStatus.CLEAN);
        state.references().clear();
        state.preservedLinks().clear();
        for (Link link : detail.effective()) {
            if (link.use() == Use.REFERENCE_IMAGE) {
                state.references().add(new ReferenceSlot(link.position(), link.input(), "", 0));
            } else {
                state.preservedLinks().add(link);
            }
        }
    }

    private void loadDraft() {
        long token = loadToken.next();
        CompletionStage<Result<Optional<Draft>>> read = EditorResults.guard(drafts.restore());
        read.whenComplete((stored, error) -> ui.run(() -> {
            if (!live() || !loadToken.accepts(token)) return;
            if (stored == null || stored.status() != Status.OK) {
                loadProblem = stored == null ? EditorResults.problem(Code.PERSISTENCE_ERROR, "草稿读取失败", null)
                        : stored.problem();
                state.pendingProblem(loadProblem);
                state.saveStatus(SaveStatus.FAILED);
                changed();
                loadDone.complete(null);
                return;
            }
            if (stored.value().isEmpty()) {
                state.saveStatus(SaveStatus.CLEAN);
                changed();
                loadDone.complete(null);
                return;
            }
            Draft draft = stored.value().get();
            if (!(draft.edit() instanceof AssetEdit edit) || !NewDraftIntentCache.isSettings(edit.kind())) {
                loadProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "该草稿不是设定类型", null);
                state.pendingProblem(loadProblem);
                state.saveStatus(SaveStatus.FAILED);
                changed();
                loadDone.complete(null);
                return;
            }
            applyDraft(draft, edit);
            drafts.adoptRestored(draft);
            saves.markDirty();
            state.saveStatus(SaveStatus.DIRTY);
            checkBaseChanged();
            changed();
            loadDone.complete(null);
        }));
    }

    private void applyDraft(Draft draft, AssetEdit edit) {
        state.kind(edit.kind());
        state.name(edit.name());
        state.description(edit.content() instanceof TextContent text ? text.text() : "");
        state.base(edit.base());
        state.baseLinkRevision(edit.baseLinkRevision());
        state.sourceNote(edit.sourceNote() == null ? "" : edit.sourceNote());
        state.changeNote(edit.changeNote() == null ? "" : edit.changeNote());
        state.assetId(edit.base() == null ? null : edit.base().asset());
        state.sequence(draft.head().sequence());
        state.references().clear();
        state.preservedLinks().clear();
        for (Link link : edit.inputs()) {
            if (link.use() == Use.REFERENCE_IMAGE) {
                state.references().add(new ReferenceSlot(link.position(), link.input(), "", 0));
            } else {
                state.preservedLinks().add(link);
            }
        }
    }

    private void checkBaseChanged() {
        Ref base = state.base();
        if (base == null) return;
        EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), base.asset()))
                .whenComplete((summary, error) -> ui.run(() -> {
                    if (!live() || state.base() == null || !state.base().equals(base)) return;
                    if (summary != null && summary.status() == Status.OK) {
                        boolean changed = !summary.value().current().equals(base);
                        state.baseChanged(changed);
                        state.currentVersionNumber(summary.value().currentVersionNumber());
                        state.versionCount(summary.value().versionCount());
                        changed();
                    }
                }));
    }

    // ---------------------------------------------------------------- editing

    public void onNameChanged(String value) {
        if (!live() || state.readOnly()) return;
        String next = value == null ? "" : value;
        if (next.equals(state.name())) return;
        state.name(next);
        edited();
    }

    public void onDescriptionChanged(String value) {
        if (!live() || state.readOnly()) return;
        String next = value == null ? "" : value;
        if (next.equals(state.description())) return;
        state.description(next);
        edited();
    }

    public void onSourceNoteChanged(String value) {
        if (!live() || state.readOnly()) return;
        String next = value == null ? "" : value;
        if (next.equals(state.sourceNote())) return;
        state.sourceNote(next);
        edited();
    }

    public void onChangeNoteChanged(String value) {
        if (!live() || state.readOnly()) return;
        String next = value == null ? "" : value;
        if (next.equals(state.changeNote())) return;
        state.changeNote(next);
        edited();
    }

    private void edited() {
        AssetEdit snapshot = encodeRaw();
        DraftMark mark = drafts.markNewEdit(snapshot);
        state.sequence(mark.sequence());
        saves.onEdit(mark.sequence());
        state.saveStatus(saves.status());
        state.pendingProblem(null);
        changed();
    }

    /** Builds the raw snapshot used for drafts; formal validation happens in encode(). */
    private AssetEdit encodeRaw() {
        String name = state.name() == null ? "" : state.name().strip();
        List<Link> links = new ArrayList<>(state.preservedLinks());
        for (ReferenceSlot slot : state.references()) {
            if (!slot.removalPending()) {
                links.add(new Link(slot.ref(), Use.REFERENCE_IMAGE, slot.position(), null, null, null));
            }
        }
        TextContent content = new TextContent(state.description() == null ? "" : state.description(), "", "");
        return new AssetEdit(state.kind(), state.base(), state.baseLinkRevision(), name, content,
                links, null, blankToNull(state.sourceNote()), blankToNull(state.changeNote()));
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    // ---------------------------------------------------------------- SaveCoordinator.Target

    @Override public Action action() { return Action.SAVE_ASSET; }

    @Override
    public boolean ownsPending(PendingOperation operation) {
        if (operation == null) return false;
        if (operation.submitted() != null && operation.submitted().draft().equals(drafts.draftId())) return true;
        return state.assetId() != null && state.assetId().equals(operation.asset());
    }

    @Override
    public Result<Edit> encode(long sequence) {
        if (!NewDraftIntentCache.isSettings(state.kind())) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "设定类型无效");
        }
        String name = state.name() == null ? "" : state.name().strip();
        if (name.isEmpty()) {
            return new Result<>(Status.FAILED, null,
                    EditorResults.problem(Code.INVALID_ARGUMENT, "名称不能为空", "name"));
        }
        return EditorResults.ok(encodeRaw());
    }

    @Override
    public CompletionStage<Void> onSaveOk(Receipt receipt, SaveAttempt attempt) {
        Binding binding = receipt.versions().stream()
                .filter(item -> drafts.draftId().equals(item.local()))
                .findFirst()
                .orElse(receipt.versions().isEmpty() ? null : receipt.versions().getFirst());
        if (binding == null) {
            state.saveStatus(SaveStatus.SAVED);
            changed();
            return CompletableFuture.completedFuture(null);
        }
        Ref saved = binding.saved();
        state.base(saved);
        state.assetId(saved.asset());
        state.versionNumber(binding.versionNumber());
        CompletionStage<Result<Detail>> detailStage =
                queries.detail(new Query(session, UUID.randomUUID()), saved);
        CompletionStage<Result<Summary>> summaryStage =
                queries.summary(new Query(session, UUID.randomUUID()), saved.asset());
        return detailStage.thenCombine(summaryStage, (detail, summary) -> {
            if (detail.status() == Status.OK) {
                Detail value = detail.value();
                state.baseLinkRevision(value.linkRevision());
                state.kind(value.kind());
                if (state.name() == null || state.name().isEmpty()) {
                    // Recovered save: populate the display from the official saved version.
                    state.name(value.name());
                    if (value.content() instanceof TextContent text) state.description(text.text());
                }
                state.versionNumber(value.info().versionNumber());
                state.currentVersionNumber(value.info().currentVersionNumber());
                state.baseChanged(false);
            }
            if (summary.status() == Status.OK) {
                state.versionCount(summary.value().versionCount());
                state.currentVersionNumber(summary.value().currentVersionNumber());
            }
            if (drafts.sequence() > attempt.snapshotSeq()) {
                // Newer input (e.g. sequence 9) is rebound to the new base before it is autosaved.
                drafts.replaceSnapshot(encodeRaw());
            }
            state.saveStatus(SaveStatus.SAVED);
            changed();
            return null;
        });
    }

    @Override
    public void onCheck(Problem problem, SaveAttempt attempt) {
        state.saveStatus(SaveStatus.CHECK);
        state.pendingProblem(problem);
        changed();
    }

    @Override
    public void onFailed(Problem problem, SaveAttempt attempt) {
        state.saveStatus(SaveStatus.FAILED);
        state.pendingProblem(problem);
        changed();
    }

    @Override
    public void onUnknown(SaveAttempt attempt) {
        state.saveStatus(SaveStatus.AWAITING_VERIFY);
        state.pendingProblem(attempt.problem());
        changed();
    }

    @Override
    public boolean canRebase(Code code) {
        return code == Code.VERSION_CONFLICT || code == Code.STRUCTURE_CONFLICT;
    }

    @Override
    public void installRebase(Ref current, long linkRevision) {
        state.base(current);
        state.assetId(current.asset());
        state.baseLinkRevision(linkRevision);
        state.pendingProblem(null);
        changed();
    }

    // ---------------------------------------------------------------- commands

    public CompletionStage<Result<Receipt>> save() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (state.readOnly()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "只读版本不能保存"));
        }
        return saves.save(this);
    }

    /** Confirms an unchanged DUPLICATE_NAME CHECK with a new OperationId and the original evidence. */
    public CompletionStage<Result<Receipt>> confirmDuplicate() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        PendingCheck check = saves.pendingCheck();
        if (check == null) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待确认的同名结果"));
        return saves.confirmCheck(check, this);
    }

    public void cancelCheck() {
        if (!live()) return;
        saves.cancelCheck();
        state.pendingProblem(null);
        state.saveStatus(saves.status());
        changed();
    }

    /** Fetches the current version of a VERSION_CONFLICT and resubmits with a new base and operation id. */
    public CompletionStage<Result<Receipt>> rebaseAndSave() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        PendingCheck check = saves.pendingCheck();
        if (check == null) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待重定的冲突"));
        Change change = check.problem().differences().isEmpty() ? null : check.problem().differences().getFirst();
        Ref current = change == null ? null : change.current();
        if (current == null) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "缺少当前版本"));
        return EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), current))
                .thenCompose(detail -> {
                    if (detail.status() != Status.OK) {
                        return EditorResults.completed(new Result<Receipt>(detail.status(), null, detail.problem()));
                    }
                    return saves.saveRebased(check, this, current, detail.value().linkRevision());
                });
    }

    /** Reloads the official version after the user confirmed discarding local input. */
    public CompletionStage<Result<Detail>> reloadFrom(Ref current) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (current == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少当前版本"));
        long token = loadToken.next();
        DraftMark through = new DraftMark(drafts.draftId(), drafts.sequence());
        return EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), current))
                .thenCompose(detail -> {
                    if (detail.status() != Status.OK) return EditorResults.completed(detail);
                    return drafts.discard(through).thenApply(ignored -> {
                        if (live() && loadToken.accepts(token)) {
                            applyDetail(detail.value(), false);
                            saves.cancelCheck();
                            state.saveStatus(SaveStatus.CLEAN);
                            state.pendingProblem(null);
                            changed();
                        }
                        return detail;
                    });
                });
    }

    /** Re-reads the official current version only when there is no local dirty input. */
    public CompletionStage<Result<Detail>> refreshFromCurrent() {
        if (!live() || dirty() || state.assetId() == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前有未保存输入"));
        }
        long token = loadToken.next();
        AssetId assetId = state.assetId();
        return EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), assetId))
                .thenCompose(summary -> summary.status() == Status.OK
                        ? queries.detail(new Query(session, UUID.randomUUID()), summary.value().current())
                        : CompletableFuture.completedFuture(new Result<Detail>(summary.status(), null, summary.problem())))
                .whenComplete((detail, error) -> ui.run(() -> {
                    if (!live() || !loadToken.accepts(token) || dirty() || detail == null || detail.status() != Status.OK) return;
                    applyDetail(detail.value(), false);
                    loadSummaryCount(assetId);
                    changed();
                }));
    }

    public CompletionStage<Result<Unit>> discardConfirmed() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (saves.hasPendingUnknown()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "保存结果待核对"));
        }
        DraftMark mark = new DraftMark(drafts.draftId(), drafts.sequence());
        return drafts.discard(mark).thenApply(result -> {
            if (result.status() == Status.OK) {
                state.saveStatus(SaveStatus.CLEAN);
                state.pendingProblem(null);
                saves.cancelCheck();
                changed();
            }
            return result;
        });
    }

    /** Only checks the original operation key of an UNKNOWN save; never resubmits. */
    public CompletionStage<Result<org.panelweft.api.Lookup>> verifyUnknown() {
        return saves.verifyUnknown(this);
    }

    /** Rebuilds a pending save after reopen and reads its original receipt. */
    public CompletionStage<Result<org.panelweft.api.Lookup>> recover(PendingOperation operation) {
        return saves.recover(operation, this);
    }

    public Optional<PendingCheck> pending() {
        return Optional.ofNullable(saves.pendingCheck());
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        loadToken.invalidate();
        saves.close();
        drafts.close();
    }
}

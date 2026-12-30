package org.panelweft.editor.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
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
import org.panelweft.api.Lookup;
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
 * All state mutations and listener notifications run on the UI thread through UiScheduler.
 */
public final class SettingsEditorController implements SaveCoordinator.Target, AutoCloseable {
    /** A confirmed comparison of the current official version before a rebase is submitted. */
    public record RebasePreview(PendingCheck check, long sequence, Ref current, long linkRevision, Detail detail) { }

    private record DetailSummary(Result<Detail> detail, Result<Summary> summary) { }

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
    /** True when this controller was created for a receipt-only recovery without local form input. */
    private boolean recoveryDisplay;
    /** True while the editor is addressed by its draft id (new/restored draft, before first save). */
    private boolean draftIdentity;
    /** True for a new-draft placeholder staged at sequence 0 until the first edit or save. */
    private boolean placeholderDraft;
    private RebasePreview rebasePreview;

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
        controller.draftIdentity = true;
        controller.placeholderDraft = true;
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
        controller.draftIdentity = true;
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
        controller.recoveryDisplay = true;
        controller.draftIdentity = true;
        controller.loadDone.complete(null);
        return controller;
    }

    public SettingsEditState state() { return state; }
    public Session session() { return session; }
    public AssetQueryService queries() { return queries; }
    public UiScheduler scheduler() { return ui; }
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
    public Problem draftProblem() { return drafts.lastProblem(); }
    public boolean hasPendingAck() { return saves.hasPendingAck(); }
    public CompletionStage<Void> loading() { return loadDone; }
    public Problem loadProblem() { return loadProblem; }
    public boolean saving() { return saves.status() == SaveStatus.SAVING; }
    public boolean leaveBlocked() {
        return saving() || hasPendingUnknown() || saves.acknowledging() || saves.hasPendingAck();
    }
    /** True while this editor should be addressed by its draft id (new/restored draft before first save). */
    public boolean draftIdentity() { return draftIdentity; }
    public RebasePreview rebasePreview() { return rebasePreview; }

    /** True when the toolbar Save action may run. UNKNOWN/CHECK/read-only/draft-conflict block a new submission. */
    public boolean canSave() {
        return !closed && dirty() && !state.readOnly() && !hasPendingUnknown()
                && pendingCheck() == null && !saving() && state.kind() != null
                && NewDraftIntentCache.isSettings(state.kind()) && !drafts.conflict()
                    && saves.planAllowsSave();
    }

    /** Editable-form permission: read-only history and closed state block input; saving/UNKNOWN do not. */
    public boolean fieldsEditable() {
        return !closed && !state.readOnly() && state.kind() != null;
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

    private void invalidateRebase() {
        rebasePreview = null;
    }

    private <T> CompletionStage<T> onUi(Supplier<CompletionStage<T>> work) {
        return ui.deliver(work);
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
        Ref expected = state.base();
        EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), assetId))
                .whenComplete((summary, error) -> ui.run(() -> {
                    if (!live() || !Objects.equals(expected, state.base())) return;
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
        state.sourceNote(detail.info().sourceNote() == null ? "" : detail.info().sourceNote());
        state.changeNote("");
        state.base(detail.info().ref());
        state.baseLinkRevision(detail.linkRevision());
        state.assetId(detail.info().ref().asset());
        state.versionNumber(detail.info().versionNumber());
        state.currentVersionNumber(detail.info().currentVersionNumber());
        state.readOnly(historical);
        state.baseChanged(false);
        state.pendingProblem(null);
        state.saveStatus(SaveStatus.CLEAN);
        applyLinks(detail.effective());
        invalidateRebase();
    }

    private void applyLinks(List<Link> links) {
        state.references().clear();
        state.preservedLinks().clear();
        for (Link link : links) {
            if (link.use() == Use.REFERENCE_IMAGE) {
                // Keep the complete original Link (position, note, source fields) for unchanged slots.
                state.references().add(new ReferenceSlot(link.position(), link.input(), "", 0, link));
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
        applyLinks(edit.inputs());
        invalidateRebase();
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
        placeholderDraft = false;
        invalidateRebase();
        AssetEdit snapshot = encodeRaw();
        DraftMark mark = drafts.markNewEdit(snapshot);
        state.sequence(mark.sequence());
        saves.onEdit(mark.sequence());
        state.saveStatus(saves.status());
        state.pendingProblem(null);
        changed();
    }

    // ---------------------------------------------------------------- reference links

    /** Adds an exact reference-image Ref verified by ReferencePickerController. */
    public boolean addReference(Ref ref) {
        return addReference(ref, "", 0);
    }

    public boolean addReference(Ref ref, String displayName, long versionNumber) {
        if (!live() || state.readOnly() || ref == null) return false;
        boolean duplicate = state.references().stream()
                .anyMatch(slot -> !slot.removalPending() && slot.ref().equals(ref));
        if (duplicate) return false;
        int number = state.references().size() + 1;
        String position = "ref-" + number;
        while (referencePositionTaken(position)) position = "ref-" + (++number);
        state.references().add(new ReferenceSlot(position, ref, displayName, versionNumber));
        edited();
        return true;
    }

    private boolean referencePositionTaken(String position) {
        return state.references().stream().anyMatch(slot -> slot.position().equals(position));
    }

    /** Marks/unmarks one reference for removal; the link stays until the formal save succeeds. */
    public void toggleReferenceRemoval(ReferenceSlot slot) {
        if (!live() || state.readOnly() || slot == null) return;
        if (!state.references().contains(slot)) return;
        slot.toggleRemoval();
        edited();
    }

    /** Builds the raw snapshot used for drafts; formal validation happens in encode(). */
    private AssetEdit encodeRaw() {
        String name = state.name() == null ? "" : state.name().strip();
        List<Link> links = new ArrayList<>(state.preservedLinks());
        for (ReferenceSlot slot : state.references()) {
            if (!slot.removalPending()) links.add(slot.toLink());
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

    /**
     * A persisted SAVE_ASSET belongs to this editor only when its submitted DraftMark names this
     * editor's DraftId, the session/project/action match, the sequence is covered by this editor
     * and the target asset agrees. Another draft of the same asset must never receive its receipt.
     */
    @Override
    public boolean ownsPending(PendingOperation operation) {
        if (operation == null || operation.submitted() == null) return false;
        if (operation.key().action() != Action.SAVE_ASSET) return false;
        if (!session.project().equals(operation.key().project())) return false;
        DraftMark mark = operation.submitted();
        if (!mark.draft().equals(drafts.draftId())) return false;
        // With no restored local draft (sequence 0) a pending op for this exact DraftId is the
        // only evidence for recovery; with local draft content the pending sequence must be covered.
        if (!recoveryDisplay && drafts.sequence() > 0 && mark.sequence() > drafts.sequence()) return false;
        AssetId target = state.assetId() != null ? state.assetId()
                : state.base() != null ? state.base().asset() : null;
        if (operation.asset() != null && target != null && !operation.asset().equals(target)) return false;
        if (operation.asset() != null && target == null && drafts.sequence() > 0) return false;
        return true;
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
        if (!live()) return failedApply(Code.SESSION_INVALID, "会话已失效");
        Binding binding = receipt.versions().stream()
                .filter(item -> drafts.draftId().equals(item.local()))
                .findFirst().orElse(null);
        if (binding == null || binding.saved() == null) {
            return failedApply(Code.PENDING, "保存回执缺少本稿绑定，请重试核对原操作");
        }
        Ref saved = binding.saved();
        CompletionStage<Result<Detail>> detailStage =
                EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), saved));
        CompletionStage<Result<Summary>> summaryStage =
                EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), saved.asset()));
        return detailStage.thenCombine(summaryStage, DetailSummary::new)
                .thenCompose(pair -> onUi(() -> applySaveOk(binding, saved, pair, attempt)));
    }

    private CompletionStage<Void> applySaveOk(Binding binding, Ref saved, DetailSummary pair, SaveAttempt attempt) {
        if (!live()) return failedApply(Code.SESSION_INVALID, "会话已失效");
        Result<Detail> detail = pair.detail();
        Result<Summary> summary = pair.summary();
        if (detail == null || detail.status() != Status.OK || detail.value() == null) {
            Problem source = detail == null ? null : detail.problem();
            return failedApply(Code.PENDING, "保存已提交，读取保存版本失败，请重试核对原操作", source);
        }
        Detail value = detail.value();
        if (!value.info().ref().equals(saved) || value.info().versionNumber() != binding.versionNumber()) {
            return failedApply(Code.PENDING, "保存版本与回执不一致，请重试核对原操作");
        }
        boolean noNewerInput = drafts.sequence() <= attempt.snapshotSeq();
        if (noNewerInput) {
            // No newer local input exists: the display equals the submitted snapshot, so filling
            // from the official saved version is safe (also covers receipt-only recovery).
            state.kind(value.kind());
            state.name(value.name());
            state.description(value.content() instanceof TextContent text ? text.text() : "");
            state.sourceNote(value.info().sourceNote() == null ? "" : value.info().sourceNote());
            state.changeNote("");
            // Retire removals only after the matching save. A newer edit still owns its own slots.
            state.references().removeIf(ReferenceSlot::removalPending);
            if (recoveryDisplay || state.references().isEmpty() && state.preservedLinks().isEmpty()) {
                applyLinks(value.effective());
            }
        }
        // With newer local input (sequence > submitted) all local fields are preserved, including
        // a temporarily empty name; only the formal identity/base/linkRevision below are updated.
        // Critical fields (base + linkRevision + identity) are only applied together.
        state.base(saved);
        state.assetId(saved.asset());
        state.baseLinkRevision(value.linkRevision());
        state.versionNumber(binding.versionNumber());
        state.currentVersionNumber(value.info().currentVersionNumber());
        state.baseChanged(false);
        state.readOnly(false);
        state.pendingProblem(null);
        if (summary != null && summary.status() == Status.OK) {
            state.versionCount(summary.value().versionCount());
            state.currentVersionNumber(summary.value().currentVersionNumber());
        }
        // Summary failure only degrades the displayed count; it never blocks the binding.
        draftIdentity = false;
        placeholderDraft = false;
        recoveryDisplay = false;
        invalidateRebase();
        state.saveStatus(noNewerInput ? SaveStatus.SAVED : SaveStatus.DIRTY);
        if (!noNewerInput) {
            // Rebind newer local input (e.g. sequence 9) and safely re-stage it before acknowledging.
            Edit rebound = encodeRaw();
            return drafts.rebindAfterSave(attempt.submitted(), rebound).thenCompose(outcome -> {
                if (!live()) return failedApply(Code.SESSION_INVALID, "会话已失效");
                if (outcome == org.panelweft.editor.model.DraftRebase.READ_FAILED) {
                    return failedApply(Code.PENDING, "草稿改绑或暂存未完成，请重试核对原操作");
                }
                if (outcome == org.panelweft.editor.model.DraftRebase.CONFLICT) {
                    return failedApply(Code.PENDING, "草稿次序冲突，已保留本地输入，请核对原操作");
                }
                changed();
                return CompletableFuture.completedFuture(null);
            });
        }
        changed();
        return CompletableFuture.completedFuture(null);
    }

    private static <T> CompletionStage<T> failedApply(Code code, String message) {
        return failedApply(code, message, null);
    }

    private static <T> CompletionStage<T> failedApply(Code code, String message, Problem source) {
        var problem = EditorResults.problem(code == Code.SESSION_INVALID ? Code.SESSION_INVALID : Code.PENDING,
                message, source == null ? null : source.location());
        return CompletableFuture.failedFuture(new EditorApplyException(problem));
    }

    @Override
    public void onCheck(Problem problem, SaveAttempt attempt) {
        invalidateRebase();
        state.saveStatus(SaveStatus.CHECK);
        state.pendingProblem(problem);
        changed();
    }

    @Override
    public void onFailed(Problem problem, SaveAttempt attempt) {
        invalidateRebase();
        state.saveStatus(SaveStatus.FAILED);
        state.pendingProblem(problem);
        changed();
    }

    @Override
    public void onUnknown(SaveAttempt attempt) {
        invalidateRebase();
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
        invalidateRebase();
        state.base(current);
        state.assetId(current.asset());
        state.baseLinkRevision(linkRevision);
        state.baseChanged(false);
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
        invalidateRebase();
        saves.cancelCheck();
        state.pendingProblem(null);
        state.saveStatus(saves.status());
        changed();
    }

    private static Ref conflictCurrent(PendingCheck check) {
        if (check == null || check.problem().differences().isEmpty()) return null;
        Change change = check.problem().differences().getFirst();
        return change.current();
    }

    /** Loads the current official version so the user can compare it before confirming a rebase. */
    public CompletionStage<Result<Detail>> loadRebasePreview() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        PendingCheck check = saves.pendingCheck();
        if (check == null || !canRebase(check.problem().code())) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待重定的冲突"));
        }
        Ref current = conflictCurrent(check);
        if (current == null) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "缺少当前版本"));
        long sequence = drafts.sequence();
        return EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), current))
                .thenCompose(detail -> onUi(() -> {
                    if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
                    if (detail.status() != Status.OK) return EditorResults.completed(detail);
                    if (saves.pendingCheck() != check || drafts.sequence() != sequence) {
                        return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "冲突或稿件已变化，请重新保存"));
                    }
                    rebasePreview = new RebasePreview(check, sequence, current, detail.value().linkRevision(), detail.value());
                    state.pendingProblem(check.problem());
                    changed();
                    return EditorResults.completed(detail);
                }));
    }

    /** True when the current official version was loaded and shown for the current conflict and snapshot. */
    public boolean rebaseReady() {
        PendingCheck check = saves.pendingCheck();
        RebasePreview preview = rebasePreview;
        if (check == null || preview == null) return false;
        Ref current = conflictCurrent(check);
        return preview.check() == check && preview.sequence() == drafts.sequence()
                && current != null && current.equals(preview.current());
    }

    /** Text comparing the current official version with the local input for the rebase decision. */
    public String rebaseComparisonText() {
        RebasePreview preview = rebasePreview;
        if (preview == null || preview.detail() == null) return "";
        Detail current = preview.detail();
        String currentDesc = current.content() instanceof TextContent text ? text.text() : "";
        String currentSource = current.info().sourceNote() == null ? "" : current.info().sourceNote();
        return "当前正式稿：" + current.name() + "｜" + currentDesc
                + (currentSource.isBlank() ? "" : "｜来源：" + currentSource)
                + "｜引用 " + current.effective().size() + " 项｜引用修订 " + current.linkRevision()
                + "\n本地稿：" + state.name() + "｜" + state.description()
                + (state.sourceNote().isBlank() ? "" : "｜来源：" + state.sourceNote());
    }

    /**
     * Submits a rebase only after the current official version was loaded and shown, and only
     * while the conflict, snapshot and current ref still match that preview.
     */
    public CompletionStage<Result<Receipt>> rebaseAndSave() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        PendingCheck check = saves.pendingCheck();
        if (check == null) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待重定的冲突"));
        if (!rebaseReady()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "请先查看当前正式稿并确认重定基准"));
        }
        RebasePreview preview = rebasePreview;
        invalidateRebase();
        return saves.saveRebased(check, this, preview.current(), preview.linkRevision());
    }

    /**
     * Reloads the official version after the user confirmed discarding local input. Session,
     * conflict basis and DraftMark are frozen at confirmation; any newer input, failed read,
     * failed/unknown discard or stale request stops the reload without touching the form.
     */
    public CompletionStage<Result<Detail>> reloadFrom(Ref current) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (current == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少当前版本"));
        final PendingCheck frozenCheck = saves.pendingCheck();
        final long frozenSeq = drafts.sequence();
        final DraftId frozenDraft = drafts.draftId();
        final long token = loadToken.next();
        if (frozenCheck != null) {
            Ref expected = conflictCurrent(frozenCheck);
            if (expected != null && !expected.equals(current)) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "冲突依据已变化，请重新核对"));
            }
        }
        return EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), current))
                .thenCompose(detail -> onUi(() -> {
                    if (!live() || !loadToken.accepts(token)) return EditorResults.completedFailure(Code.SESSION_INVALID);
                    if (detail.status() != Status.OK) return EditorResults.completed(detail);
                    if (drafts.sequence() != frozenSeq || !drafts.draftId().equals(frozenDraft)
                            || saves.pendingCheck() != frozenCheck) {
                        return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "编辑已变化，重载已取消"));
                    }
                    DraftMark through = new DraftMark(frozenDraft, frozenSeq);
                    return drafts.discard(through).thenCompose(discarded -> onUi(() -> {
                        if (!live() || !loadToken.accepts(token)) return EditorResults.completedFailure(Code.SESSION_INVALID);
                        if (discarded.status() != Status.OK) {
                            return EditorResults.completed(new Result<Detail>(discarded.status(), null, discarded.problem()));
                        }
                        if (drafts.sequence() != frozenSeq || !drafts.draftId().equals(frozenDraft)
                                || saves.pendingCheck() != frozenCheck) {
                            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "放弃期间出现新输入，重载已取消"));
                        }
                        applyDetail(detail.value(), false);
                        saves.cancelCheck();
                        invalidateRebase();
                        state.saveStatus(SaveStatus.CLEAN);
                        state.pendingProblem(null);
                        changed();
                        return EditorResults.completed(detail);
                    }));
                }));
    }

    /** Re-reads the official current version only when there is no local dirty input. */
    public CompletionStage<Result<Detail>> refreshFromCurrent() {
        return refreshFromCurrent(ref -> false);
    }

    /** A separate restored draft may have acquired the new writable version in this window. */
    public CompletionStage<Result<Detail>> refreshFromCurrent(java.util.function.Predicate<Ref> ownedElsewhere) {
        if (!live() || state.readOnly() || dirty() || state.assetId() == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前有未保存输入"));
        }
        long token = loadToken.next();
        AssetId assetId = state.assetId();
        return EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), assetId))
                .thenCompose(summary -> summary.status() == Status.OK
                        ? queries.detail(new Query(session, UUID.randomUUID()), summary.value().current())
                        : CompletableFuture.completedFuture(new Result<Detail>(summary.status(), null, summary.problem())))
                .whenComplete((detail, error) -> ui.run(() -> {
                    if (!live() || !loadToken.accepts(token) || dirty() || state.readOnly()
                            || detail == null || detail.status() != Status.OK) return;
                    Ref current = detail.value().info().ref();
                    if (state.base() != null && !state.base().equals(current) && ownedElsewhere.test(current)) {
                        // Keep this clean page on its old base. The saving tab retains all newer input.
                        state.readOnly(true);
                        state.currentVersionNumber(detail.value().info().currentVersionNumber());
                    } else {
                        applyDetail(detail.value(), false);
                    }
                    loadSummaryCount(assetId);
                    changed();
                }));
    }

    /**
     * Re-reads the pinned exact version of a historical (read-only) editor and updates the
     * current-version counters. Content, readOnly state and the pinned location are preserved.
     */
    public CompletionStage<Result<Detail>> refreshPinned() {
        if (!live() || !state.readOnly() || state.base() == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "不是固定的历史版本"));
        }
        Ref pinned = state.base();
        AssetId assetId = state.assetId();
        long token = loadToken.next();
        return EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), pinned))
                .whenComplete((detail, error) -> ui.run(() -> {
                    if (!live() || !loadToken.accepts(token) || detail == null || detail.status() != Status.OK
                            || !state.readOnly() || !pinned.equals(state.base())) return;
                    applyDetail(detail.value(), true);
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
        return drafts.discard(mark).thenCompose(result -> onUi(() -> {
            if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
            if (result.status() == Status.OK) {
                invalidateRebase();
                state.saveStatus(SaveStatus.CLEAN);
                state.pendingProblem(null);
                saves.cancelCheck();
                changed();
            }
            return EditorResults.completed(result);
        }));
    }

    /** Retries the latest failed/stuck draft autosave; never submits a formal save. */
    public void retryDraft() {
        if (!live()) return;
        drafts.retryAutosave();
        changed();
    }

    /** Retries only the acknowledgement of an already-applied terminal save. */
    public CompletionStage<Result<Unit>> retryAcknowledge() {
        return saves.retryAcknowledge().thenCompose(result -> onUi(() -> {
            changed();
            return EditorResults.completed(result);
        }));
    }

    /** Only checks the original operation key of an UNKNOWN save; never resubmits. */
    public CompletionStage<Result<Lookup>> verifyUnknown() {
        return saves.verifyUnknown(this);
    }

    /** Rebuilds a pending save after reopen and reads its original receipt. */
    public CompletionStage<Result<Lookup>> recover(PendingOperation operation) {
        return saves.recover(operation, this);
    }

    public Optional<PendingCheck> pending() {
        return Optional.ofNullable(saves.pendingCheck());
    }

    /** True for an untouched sequence-0 new-draft placeholder that can be cleaned when the tab closes. */
    public boolean isUntouchedPlaceholder() {
        return placeholderDraft && !closed && drafts.sequence() == 0 && !drafts.dirty()
                && !hasPendingUnknown() && state.versionNumber() == 0;
    }

    /** Removes the untouched placeholder draft; only valid before the first edit or save. */
    public CompletionStage<Result<Unit>> cleanupPlaceholder() {
        if (!isUntouchedPlaceholder()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有未编辑的占位稿"));
        }
        return drafts.discardPlaceholder().thenApply(result -> {
            if (!live()) return EditorResults.failed(Code.SESSION_INVALID);
            if (result.status() != Status.OK) return result;
            // A new edit during the sequence-0 discard owns a later mark and must keep the tab open.
            if (!isUntouchedPlaceholder()) return EditorResults.failed(Code.STATE_CONFLICT);
            placeholderDraft = false;
            return result;
        });
    }

    @Override
    public void close() {
        if (closed) return;
        boolean placeholder = isUntouchedPlaceholder();
        if (placeholder) {
            // Safely clean the untouched sequence-0 placeholder staged by NewDraftOpener; edits or
            // pending operations are never deleted here.
            drafts.discardPlaceholder();
        }
        closed = true;
        loadToken.invalidate();
        saves.close();
        drafts.close();
    }
}

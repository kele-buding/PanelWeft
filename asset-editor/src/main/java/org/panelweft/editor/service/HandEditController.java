package org.panelweft.editor.service;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.Access;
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
import org.panelweft.api.ImageContent;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Lookup;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.PreparationId;
import org.panelweft.api.PreparedImage;
import org.panelweft.api.Problem;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Summary;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.api.Use;
import org.panelweft.editor.model.DraftRebase;
import org.panelweft.editor.model.DraftState;
import org.panelweft.editor.model.HandEditState;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.SaveAttempt;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;

/**
 * A-S2-03: append an externally hand-edited frame as a new FRAME version.
 * The base version and its link revision are read from Core; the local file is
 * prepared through ResourceService, and saving reuses the shared SaveCoordinator
 * (four states, duplicate CHECK, version conflict rebase, UNKNOWN original key).
 * A restored draft has no live preparation and must be staged with the same
 * DraftMark before any formal save so the draft resource hold protects the image.
 */
public final class HandEditController implements SaveCoordinator.Target, AutoCloseable {
    private final Session session;
    private final ResourceService resources;
    private final AssetCommandService commands;
    private final AssetQueryService queries;
    private final DraftService draftService;
    private final ProjectService projects;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;
    private final HandEditState state = new HandEditState();
    private final RequestToken baseToken = new RequestToken();
    private final RequestToken prepareToken = new RequestToken();
    private final CompletableFuture<Void> loadDone = new CompletableFuture<>();

    private DraftId draftId;
    private DraftCoordinator drafts;
    private SaveCoordinator saves;
    private boolean closed;
    private Problem loadProblem;
    private boolean preparing;
    private boolean staging;
    private boolean cleaning;
    private Path selectedFile;
    private boolean needsOriginalFile;
    private PreparationId pendingRelease;

    public HandEditController(Session session, ResourceService resources, AssetCommandService commands,
                              AssetQueryService queries, DraftService draftService, ProjectService projects,
                              UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        this(session, resources, commands, queries, draftService, projects, ui, alive, listener,
                new DraftId(UUID.randomUUID()));
        loadDone.complete(null);
    }

    private HandEditController(Session session, ResourceService resources, AssetCommandService commands,
                               AssetQueryService queries, DraftService draftService, ProjectService projects,
                               UiScheduler ui, BooleanSupplier alive, Runnable listener, DraftId draftId) {
        this.session = Objects.requireNonNull(session, "session");
        this.resources = Objects.requireNonNull(resources, "resources");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.queries = Objects.requireNonNull(queries, "queries");
        this.draftService = Objects.requireNonNull(draftService, "draftService");
        this.projects = Objects.requireNonNull(projects, "projects");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
        this.draftId = Objects.requireNonNull(draftId, "draftId");
        state.draftId(draftId);
        this.drafts = new DraftCoordinator(session, draftId, draftService, ui, this.alive, this::onDraftState);
        this.saves = new SaveCoordinator(session, commands, projects, drafts, ui, this.alive, this::onSaveState);
    }

    /** Reopens a hand-edit draft (no live preparation; protected by the stored draft). */
    public static HandEditController openDraft(Session session, DraftId draftId, ResourceService resources,
                                               AssetCommandService commands, AssetQueryService queries,
                                               DraftService draftService, ProjectService projects,
                                               UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        Objects.requireNonNull(draftId, "draftId");
        var controller = new HandEditController(session, resources, commands, queries, draftService, projects,
                ui, alive, listener, draftId);
        controller.loadDraft();
        return controller;
    }

    public HandEditState state() { return state; }
    public Session session() { return session; }
    public DraftId draftId() { return draftId; }
    public long sequence() { return drafts.sequence(); }
    public boolean dirty() { return drafts.dirty() || state.prepared() != null && !state.preparationReleased(); }
    public boolean dirtyDraft() { return drafts.dirty(); }
    public SaveStatus saveStatus() { return saves.status(); }
    public PendingCheck pendingCheck() { return saves.pendingCheck(); }
    public boolean hasPendingUnknown() { return saves.hasPendingUnknown(); }
    public boolean saving() { return staging || saves.saving(); }
    public boolean preparing() { return preparing; }
    public boolean cleaning() { return cleaning; }
    public boolean needsOriginalFile() { return needsOriginalFile && hasPendingUnknown(); }
    public boolean releasePending() { return pendingRelease != null; }

    private boolean busy() {
        return preparing || cleaning || saving() || hasPendingUnknown();
    }
    public boolean closed() { return closed; }
    public Problem loadProblem() { return loadProblem; }
    public CompletionStage<Void> loading() { return loadDone; }
    public Ref base() { return state.base(); }
    public Ref savedRef() { return state.savedRef(); }
    public DraftCoordinator drafts() { return drafts; }
    public SaveCoordinator saves() { return saves; }

    public boolean canSave() {
        return live() && saves.planAllowsSave() && !busy() && !releasePending() && drafts.dirty() && pendingCheck() == null
                && state.baseLoaded() && state.baseLinkRevision() != null && state.contentResource() != null
                && state.name() != null && !state.name().strip().isEmpty()
                && !(state.prepared() != null && state.prepared().extensionMismatch() && !state.formatConfirmed());
    }

    private void changed() {
        if (!closed) listener.run();
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
    }

    private void onDraftState(DraftState snapshot) {
        state.sequence(snapshot.sequence());
        state.draftStatus(snapshot.status());
        changed();
    }

    private void onSaveState() {
        state.saveStatus(saves.status());
        if (saves.lastProblem() != null) state.pendingProblem(saves.lastProblem());
        changed();
    }

    private void resetDraft() {
        selectedFile = null;
        saves.close();
        drafts.close();
        draftId = new DraftId(UUID.randomUUID());
        state.draftId(draftId);
        drafts = new DraftCoordinator(session, draftId, draftService, ui, alive, this::onDraftState);
        saves = new SaveCoordinator(session, commands, projects, drafts, ui, alive, this::onSaveState);
        state.sequence(0);
        state.savedRef(null);
        state.lastReceipt(null);
        state.unchanged(false);
        state.pendingProblem(null);
        state.prepared(null);
        state.preparedInfo(null);
        state.preparationReleased(false);
        state.formatConfirmed(false);
        state.inputs().clear();
        state.sourceNote("");
        state.changeNote("");
    }

    // ---------------------------------------------------------------- target and file

    /** No draft or write is created by locating a plan. The user supplies the edited image. */
    public CompletionStage<Result<Unit>> openPlan(Ref exact, PlanStepHandoff handoff) {
        saves.attachPlanStep(handoff);
        return selectTarget(exact.asset(), exact).thenCompose(detail -> {
            if (detail.status() != Status.OK) {
                return EditorResults.completed(new Result<Unit>(detail.status(), null, detail.problem()));
            }
            if (!exact.equals(detail.value().info().current())) return EditorResults.completed(
                    EditorResults.failed(Code.STATE_CONFLICT, "画格基准已变化，请返回计划核对"));
            return handoff.frameInputs(exact, detail.value().effective()).thenCompose(resolved -> ui.deliver(() -> {
                if (!live() || !exact.equals(base()) || dirty()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
                if (resolved.status() != Status.OK) {
                    return EditorResults.completed(new Result<Unit>(resolved.status(), null, resolved.problem()));
                }
                state.inputs().clear();
                state.inputs().addAll(resolved.value());
                // A plan hand edit needs a user-selected file, even if its other inputs changed.
                state.contentResource(null);
                changed();
                return EditorResults.completed(EditorResults.ok(Unit.DONE));
            }));
        });
    }

    public CompletionStage<Result<Detail>> selectTarget(AssetId frameId) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (frameId == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少目标画格"));
        if (!canSelect()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        long token = baseToken.next();
        return ui.deliver(() -> EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), frameId)))
                .thenCompose(summary -> {
                    if (!live() || !baseToken.accepts(token)) return EditorResults.completedFailure(Code.CANCELLED);
                    return summary.status() == Status.OK ? selectTarget(frameId, summary.value().current())
                            : EditorResults.completed(new Result<>(summary.status(), null, summary.problem()));
                });
    }

    private boolean canSelect() {
        return !busy() && !dirty() && !releasePending() && !saves.hasPendingAck() && !saves.acknowledging();
    }

    public CompletionStage<Result<Detail>> selectTarget(AssetId frameId, Ref baseRef) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!canSelect()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        if (baseRef == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少基准版本"));
        if (frameId != null && !frameId.equals(baseRef.asset())) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "基准版本不属于目标画格"));
        }
        long token = baseToken.next();
        var answer = new CompletableFuture<Result<Detail>>();
        EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), baseRef))
                .whenComplete((detail, error) -> ui.run(() -> {
                    if (!live() || !baseToken.accepts(token) || !canSelect()) {
                        answer.complete(EditorResults.failed(Code.SESSION_INVALID, "画格选择已失效"));
                        return;
                    }
                    if (detail == null || detail.status() != Status.OK) {
                        Result<Detail> failure = detail == null
                                ? EditorResults.failed(Code.PERSISTENCE_ERROR, "读取画格基准失败")
                                : new Result<>(detail.status(), null, detail.problem());
                        state.pendingProblem(failure.problem());
                        changed();
                        answer.complete(failure);
                        return;
                    }
                    Detail value = detail.value();
                    if (!baseRef.equals(value.info().ref()) || value.kind() != Kind.FRAME || !(value.content() instanceof ImageContent image)) {
                        Result<Detail> failure = EditorResults.failed(Code.INVALID_ARGUMENT, "目标不是画格版本");
                        state.pendingProblem(failure.problem());
                        changed();
                        answer.complete(failure);
                        return;
                    }
                    boolean switching = state.baseLoaded() && (!baseRef.equals(state.base())
                            || state.prepared() != null || state.sequence() > 0);
                    if (switching) resetDraft();
                    state.base(value.info().ref());
                    state.baseLinkRevision(value.linkRevision());
                    state.targetFrame(value.info().ref().asset());
                    state.name(value.name());
                    state.contentResource(image.resource());
                    state.baseLoaded(true);
                    state.baseChanged(!value.info().ref().equals(value.info().current()));
                    state.versionNumber(value.info().versionNumber());
                    state.currentVersionNumber(value.info().currentVersionNumber());
                    state.saveStatus(SaveStatus.CLEAN);
                    state.pendingProblem(null);
                    loadProblem = null;
                    changed();
                    answer.complete(detail);
                }));
        return answer;
    }

    public CompletionStage<Result<PreparedImage>> chooseFile(Path file) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!state.baseLoaded() || state.base() == null) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "请先选择目标画格与基准版本"));
        }
        if (file == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少手修文件", "file"));
        boolean restoring = needsOriginalFile() && !saves.pendingUnknown(draftId).applying();
        if (preparing || cleaning || saving() || releasePending() || hasPendingUnknown() && !restoring) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "请先完成当前准备、释放或保存核对"));
        }
        long token = prepareToken.next();
        var answer = new CompletableFuture<Result<PreparedImage>>();
        preparing = true;
        changed();
        prepare(file).whenComplete((prepared, error) -> ui.run(() -> {
            if (live() && prepareToken.accepts(token)) preparing = false;
            if (!live()) {
                if (prepared != null && prepared.status() == Status.OK) release(prepared.value().preparation());
                answer.complete(EditorResults.failed(Code.SESSION_INVALID, "手修页已关闭"));
                return;
            }
            if (!prepareToken.accepts(token)) {
                if (prepared != null && prepared.status() == Status.OK) release(prepared.value().preparation());
                answer.complete(EditorResults.failed(Code.STATE_CONFLICT, "文件选择已变化"));
                return;
            }
            if (prepared == null || prepared.status() != Status.OK) {
                Result<PreparedImage> failure = prepared == null
                        ? EditorResults.failed(Code.PERSISTENCE_ERROR, "准备手修文件失败", "file")
                        : new Result<>(prepared.status(), null, prepared.problem());
                state.pendingProblem(failure.problem());
                changed();
                answer.complete(failure);
                return;
            }
            PreparedImage next = prepared.value();
            if (restoring) {
                // A lost preparation may be replaced only for the exact same image, never a new edit.
                if (!state.contentResource().equals(next.image().id())) {
                    pendingRelease = next.preparation();
                    retryRelease().thenAccept(released -> answer.complete(EditorResults.failed(
                            Code.STATE_CONFLICT, "请选择原手修文件")));
                } else {
                    selectedFile = file;
                    state.prepared(next);
                    state.preparationReleased(false);
                    needsOriginalFile = false;
                    changed();
                    answer.complete(prepared);
                }
                return;
            }
            if (state.prepared() != null && !state.preparationReleased()
                    && !state.prepared().preparation().equals(next.preparation())) {
                pendingRelease = state.prepared().preparation();
            }
            selectedFile = file;
            state.prepared(next);
            state.preparedInfo(next.image());
            state.contentResource(next.image().id());
            state.preparationReleased(false);
            state.formatConfirmed(false);
            state.pendingProblem(null);
            state.unchanged(false);
            markEdited();
            if (!releasePending()) {
                answer.complete(prepared);
            } else {
                retryRelease().thenAccept(released -> answer.complete(released.status() == Status.OK
                        ? prepared : new Result<>(released.status(), null, released.problem())));
            }
        }));
        return answer;
    }

    public void confirmFormat() {
        if (!live() || state.prepared() == null || !state.prepared().extensionMismatch()) return;
        if (state.formatConfirmed() || cleaning) return;
        state.formatConfirmed(true);
        changed();
    }

    public boolean needsFormatConfirmation() {
        return state.prepared() != null && state.prepared().extensionMismatch() && !state.formatConfirmed();
    }

    // ---------------------------------------------------------------- editing

    public void onNameChanged(String value) {
        if (!live()) return;
        String next = value == null ? "" : value;
        if (next.equals(state.name())) return;
        state.name(next);
        markEdited();
    }

    public void onSourceNoteChanged(String value) {
        if (!live()) return;
        String next = value == null ? "" : value;
        if (next.equals(state.sourceNote())) return;
        state.sourceNote(next);
        markEdited();
    }

    public void onChangeNoteChanged(String value) {
        if (!live()) return;
        String next = value == null ? "" : value;
        if (next.equals(state.changeNote())) return;
        state.changeNote(next);
        markEdited();
    }

    private void markEdited() {
        state.pendingProblem(null);
        if (!closed && state.baseLoaded() && state.baseLinkRevision() != null && state.contentResource() != null) {
            DraftMark mark = drafts.markNewEdit(draftSnapshot());
            state.sequence(mark.sequence());
            saves.onEdit(mark.sequence());
            state.saveStatus(saves.status());
        }
        changed();
    }

    private AssetEdit draftSnapshot() {
        return new AssetEdit(Kind.FRAME, state.base(), state.baseLinkRevision(), state.name().strip(),
                new ImageContent(state.contentResource()), List.copyOf(state.inputs()),
                hasLivePreparation() ? state.prepared().preparation() : null,
                blankToNull(state.sourceNote()), blankToNull(state.changeNote()));
    }

    public Result<AssetEdit> buildEdit(boolean includePreparation) {
        if (!state.baseLoaded() || state.base() == null || state.baseLinkRevision() == null) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "缺少目标画格基准", "base");
        }
        if (state.name() == null || state.name().strip().isEmpty()) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "名称不能为空", "name");
        }
        if (state.contentResource() == null) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "尚未准备手修文件", "file");
        }
        var preparation = includePreparation && hasLivePreparation() ? state.prepared().preparation() : null;
        return EditorResults.ok(new AssetEdit(Kind.FRAME, state.base(), state.baseLinkRevision(),
                state.name().strip(), new ImageContent(state.contentResource()), List.copyOf(state.inputs()),
                preparation, blankToNull(state.sourceNote()), blankToNull(state.changeNote())));
    }

    private boolean hasLivePreparation() {
        return state.prepared() != null && !state.preparationReleased();
    }

    // ---------------------------------------------------------------- optional references

    /** Adds one exact-version reference after checking its type and availability through detail(ref). */
    public CompletionStage<Result<Link>> addReference(Ref ref, Use use, String note) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!state.baseLoaded()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "请先选择目标画格"));
        }
        if (ref == null || use == null) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少引用或用途"));
        }
        if (use != Use.CHARACTER && use != Use.SCENE && use != Use.PROP && use != Use.MATERIAL) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "画格不支持此引用用途", "use"));
        }
        DraftId owner = draftId;
        var answer = new CompletableFuture<Result<Link>>();
        EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), ref))
                .whenComplete((detail, error) -> ui.run(() -> {
                    if (!live() || !owner.equals(draftId) || cleaning) {
                        answer.complete(EditorResults.failed(Code.SESSION_INVALID, "手修页已关闭"));
                        return;
                    }
                    if (detail == null || detail.status() != Status.OK) {
                        Result<Link> failure = detail == null
                                ? EditorResults.failed(Code.PERSISTENCE_ERROR, "读取引用版本失败")
                                : new Result<>(detail.status(), null, detail.problem());
                        answer.complete(failure);
                        return;
                    }
                    Detail value = detail.value();
                    Kind expected = switch (use) {
                        case CHARACTER -> Kind.CHARACTER;
                        case SCENE -> Kind.SCENE;
                        case PROP -> Kind.PROP;
                        default -> null;
                    };
                    boolean kindOk = expected == null
                            ? value.kind() == Kind.IMAGE || value.kind() == Kind.FRAME
                            : value.kind() == expected;
                    if (!kindOk) {
                        answer.complete(EditorResults.failed(Code.INVALID_ARGUMENT, "引用类型与用途不符", "reference"));
                        return;
                    }
                    if (use == Use.MATERIAL && (!(value.content() instanceof ImageContent)
                            || value.info().content() != Access.AVAILABLE)) {
                        answer.complete(EditorResults.failed(Code.RESOURCE_UNREADABLE, "引用图片当前不可读", "reference"));
                        return;
                    }
                    if (!value.info().ability().readable()) {
                        answer.complete(EditorResults.failed(Code.RESOURCE_UNREADABLE, "引用版本不可读", "reference"));
                        return;
                    }
                    int number = state.inputs().size() + 1;
                    String position = "ref-" + number;
                    while (positionTaken(position)) position = "ref-" + (++number);
                    Link link = new Link(ref, use, position, blankToNull(note), null, null);
                    state.inputs().add(link);
                    markEdited();
                    answer.complete(EditorResults.ok(link));
                }));
        return answer;
    }

    private boolean positionTaken(String position) {
        return state.inputs().stream().anyMatch(link -> link.position().equals(position));
    }

    public Result<Unit> removeReference(Link link) {
        if (!live()) return EditorResults.failed(Code.SESSION_INVALID, "手修页已关闭");
        if (link == null || !state.inputs().remove(link)) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "引用不存在");
        }
        markEdited();
        return EditorResults.ok(Unit.DONE);
    }

    public void setReferences(List<Link> links) {
        if (!live()) return;
        state.inputs().clear();
        if (links != null) state.inputs().addAll(links);
        markEdited();
    }

    // ---------------------------------------------------------------- save / rebase / recovery

    public CompletionStage<Result<Receipt>> save() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!state.baseLoaded() || state.base() == null || state.baseLinkRevision() == null) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "请先选择目标画格与基准版本"));
        }
        if (staging || preparing || cleaning || releasePending()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        if (saves.saving() || saves.hasPendingUnknown() || saves.pendingCheck() != null) {
            return saves.save(this);
        }
        if (!dirtyDraft()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        if (needsFormatConfirmation()) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "请先确认实际图片格式", "file"));
        }
        Result<AssetEdit> built = buildEdit(hasLivePreparation());
        if (built.status() != Status.OK) {
            return EditorResults.completed(new Result<>(built.status(), null, built.problem()));
        }
        if (hasLivePreparation()) {
            // The live preparation itself protects the resource; submit directly.
            return saves.save(this);
        }
        // No live preparation: the same DraftId/current DraftMark must already be staged
        // so the stored image draft holds the resource before the formal save.
        if (drafts.sequence() <= 0) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "缺少草稿保护，无法保存"));
        }
        DraftMark mark = new DraftMark(draftId, drafts.sequence());
        staging = true;
        changed();
        return drafts.putNow(mark, draftSnapshot()).thenCompose(put -> {
            if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
            staging = false;
            changed();
            if (!mark.draft().equals(draftId) || mark.sequence() != sequence()) {
                return EditorResults.completedFailure(Code.STATE_CONFLICT);
            }
            if (put.status() != Status.OK) {
                return EditorResults.completed(new Result<Receipt>(put.status(), null, put.problem()));
            }
            return saves.save(this);
        });
    }

    @Override public Action action() { return Action.SAVE_ASSET; }

    @Override public boolean ownsPending(PendingOperation operation) {
        return SaveCoordinator.Target.super.ownsPending(operation)
                && operation.submitted().sequence() <= sequence()
                && state.targetFrame() != null && state.targetFrame().equals(operation.asset())
                && (operation.resource() == null || operation.resource().equals(state.contentResource()));
    }

    @Override
    public Result<Edit> encode(long frozenSequence) {
        if (needsFormatConfirmation()) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "请先确认实际图片格式", "file");
        }
        Result<AssetEdit> built = buildEdit(hasLivePreparation());
        if (built.status() != Status.OK) return new Result<>(built.status(), null, built.problem());
        return EditorResults.ok(built.value());
    }

    @Override
    public CompletionStage<Void> onSaveOk(Receipt receipt, SaveAttempt attempt) {
        AssetEdit submitted = attempt.snapshot() instanceof AssetEdit edit ? edit : null;
        Ref base = submitted == null ? state.base() : submitted.base();
        Binding binding = receipt.versions().stream().filter(item -> draftId.equals(item.local()))
                .findFirst().orElse(null);
        // A no-op can retain the exact submitted version without allocating a new binding.
        boolean unchanged = !receipt.changed() && receipt.versions().isEmpty();
        if (!live() || base == null || !attempt.key().equals(receipt.key())
                || !base.asset().equals(state.targetFrame()) || !attempt.submitted().draft().equals(draftId)
                || !unchanged && (binding == null || receipt.versions().size() != 1
                    || !base.asset().equals(binding.saved().asset())
                    || receipt.changed() == base.equals(binding.saved()))) {
            throw applyFailure("手修稿回执与目标不符");
        }
        Ref target = unchanged ? base : binding.saved();
        var detail = EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), target));
        var summary = EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), target.asset()));
        return ui.deliver(() -> detail.thenCombine(summary, SavedFrame::new)).thenCompose(read -> {
            if (!live() || read.detail().status() != Status.OK) throw applyFailure("无法读取已保存的画格");
            Detail value = read.detail().value();
            if (value.kind() != Kind.FRAME || !target.equals(value.info().ref())
                    || binding != null && value.info().versionNumber() != binding.versionNumber()
                    || !(value.content() instanceof ImageContent image)
                    || !state.contentResource().equals(image.resource())) {
                throw applyFailure("画格详情与回执不符");
            }
            // A completed formal write consumes its own preparation. Never release a newer hold.
            var prep = submitted == null ? null : submitted.preparation();
            var cleanup = prep != null && hasLivePreparation() && prep.equals(state.prepared().preparation())
                    ? release(prep) : EditorResults.completed(EditorResults.ok(Unit.DONE));
            return cleanup.thenCompose(released -> {
                if (!live() || released.status() != Status.OK) throw applyFailure("手修稿准备结清失败");
                if (prep != null && state.prepared() != null && prep.equals(state.prepared().preparation())) {
                    state.preparationReleased(true);
                }
                state.base(target);
                state.baseLinkRevision(value.linkRevision());
                state.baseChanged(!target.equals(value.info().current()));
                state.versionNumber(value.info().versionNumber());
                state.currentVersionNumber(value.info().currentVersionNumber());
                if (read.summary().status() == Status.OK && target.asset().equals(read.summary().value().id())) {
                    state.versionCount(read.summary().value().versionCount());
                    state.currentVersionNumber(read.summary().value().currentVersionNumber());
                }
                return rebindNewer(attempt);
            });
        }).thenAccept(ignored -> {
            if (!live()) throw applyFailure("手修页已关闭");
            state.savedRef(target);
            state.unchanged(!receipt.changed());
            state.lastReceipt(receipt);
            state.pendingProblem(null);
        });
    }

    private record SavedFrame(Result<Detail> detail, Result<Summary> summary) { }

    private static EditorApplyException applyFailure(String reason) {
        return new EditorApplyException(EditorResults.problem(Code.PENDING, reason + "，请核对原操作", null));
    }

    private CompletionStage<Void> rebindNewer(SaveAttempt attempt) {
        if (sequence() <= attempt.snapshotSeq()) return CompletableFuture.completedFuture(null);
        // Core clears holds through the submitted mark. A later, memory-only edit needs a
        // fresh hold for the very same file. Never substitute bytes if the file changed.
        if (!hasLivePreparation() && drafts.lastAckedSequence() <= attempt.snapshotSeq()) {
            if (selectedFile == null) {
                needsOriginalFile = true;
                throw applyFailure("请重新选择原手修文件");
            }
            return ui.deliver(() -> live() ? prepare(selectedFile)
                    : EditorResults.<PreparedImage>completedFailure(Code.SESSION_INVALID)).thenCompose(result -> {
                if (!live()) {
                    if (result.status() == Status.OK) release(result.value().preparation());
                    throw applyFailure("手修页已关闭");
                }
                if (result.status() != Status.OK) {
                    needsOriginalFile = true;
                    throw applyFailure("无法重新准备原手修文件");
                }
                PreparedImage prepared = result.value();
                if (!state.contentResource().equals(prepared.image().id())) {
                    needsOriginalFile = true;
                    return release(prepared.preparation()).thenCompose(released -> {
                        if (live() && released.status() != Status.OK) pendingRelease = prepared.preparation();
                        throw applyFailure("原手修文件已变化，请恢复原文件");
                    });
                }
                needsOriginalFile = false;
                state.prepared(prepared);
                state.preparationReleased(false);
                return stageNewer(attempt);
            });
        }
        return stageNewer(attempt);
    }

    private CompletionStage<Void> stageNewer(SaveAttempt attempt) {
        return drafts.rebindAfterSave(attempt.submitted(), draftSnapshot()).thenAccept(outcome -> {
            if (!live() || outcome == DraftRebase.CONFLICT || outcome == DraftRebase.READ_FAILED) {
                throw applyFailure("较新手修稿尚未暂存");
            }
        });
    }

    @Override public void onCheck(Problem problem, SaveAttempt attempt) {
        state.pendingProblem(problem);
        changed();
    }

    @Override public void onFailed(Problem problem, SaveAttempt attempt) {
        state.pendingProblem(problem);
        changed();
    }

    @Override public void onUnknown(SaveAttempt attempt) {
        state.pendingProblem(attempt.problem());
        changed();
    }

    @Override public boolean canRebase(Code code) {
        return code == Code.VERSION_CONFLICT || code == Code.STRUCTURE_CONFLICT;
    }

    @Override public void installRebase(Ref current, long linkRevision) {
        state.base(current);
        state.targetFrame(current.asset());
        state.baseLinkRevision(linkRevision);
        state.baseChanged(false);
        state.pendingProblem(null);
        changed();
    }

    public CompletionStage<Result<Receipt>> rebaseAndSave() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        PendingCheck check = saves.pendingCheck();
        if (check == null) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待重定的冲突"));
        Change change = check.problem().differences().isEmpty() ? null : check.problem().differences().getFirst();
        Ref current = change == null ? null : change.current();
        if (current == null) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "缺少当前版本"));
        if (busy() || releasePending()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        long token = baseToken.next();
        long revision = sequence();
        return ui.deliver(() -> EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), current)))
                .thenCompose(detail -> {
                    if (!live() || !baseToken.accepts(token) || revision != sequence() || pendingCheck() != check
                            || busy() || releasePending()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
                    if (detail.status() != Status.OK) {
                        return EditorResults.completed(new Result<Receipt>(detail.status(), null, detail.problem()));
                    }
                    if (detail.value().kind() != Kind.FRAME || !current.equals(detail.value().info().ref())
                            || !current.asset().equals(state.targetFrame())) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "当前版本不是画格"));
                    }
                    return saves.saveRebased(check, this, current, detail.value().linkRevision());
                });
    }

    public CompletionStage<Result<Receipt>> confirmDuplicate() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        PendingCheck check = saves.pendingCheck();
        if (check == null) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待确认的同名结果"));
        if (busy() || releasePending()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        return saves.confirmCheck(check, this);
    }

    public void cancelCheck() {
        if (!live()) return;
        saves.cancelCheck();
        state.pendingProblem(null);
        state.saveStatus(saves.status());
        changed();
    }

    public CompletionStage<Result<Lookup>> verifyUnknown() {
        if (releasePending() || cleaning || preparing) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        return saves.verifyUnknown(this);
    }

    public CompletionStage<Result<Lookup>> recover(PendingOperation operation) {
        if (releasePending() || cleaning || preparing) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        return saves.recover(operation, this);
    }

    private CompletionStage<Result<PreparedImage>> prepare(Path path) {
        try {
            return EditorResults.guard(resources.prepare(session, path));
        } catch (RuntimeException failure) {
            return EditorResults.completedFailure(Code.PERSISTENCE_ERROR);
        }
    }

    private CompletionStage<Result<Unit>> release(PreparationId id) {
        return ui.deliver(() -> EditorResults.guard(resources.release(session, id)))
                .exceptionally(error -> EditorResults.failed(Code.PERSISTENCE_ERROR, "准备释放失败，请重试"));
    }

    public CompletionStage<Result<Unit>> retryRelease() {
        if (!live() || cleaning || !releasePending()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        cleaning = true;
        changed();
        return release(pendingRelease).thenApply(result -> {
            if (!live()) return EditorResults.<Unit>failed(Code.SESSION_INVALID);
            if (result.status() == Status.OK) pendingRelease = null;
            cleaning = false;
            changed();
            return result;
        });
    }

    /** Transfer protection to this draft before giving up the last live preparation. */
    public CompletionStage<Result<Unit>> cancelAndRelease() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (busy() || releasePending()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        if (!hasLivePreparation()) return EditorResults.completed(EditorResults.ok(Unit.DONE));
        long revision = sequence();
        cleaning = true;
        changed();
        return drafts.putNow(new DraftMark(draftId, revision), draftSnapshot()).thenCompose(put -> {
            if (!live() || revision != sequence()) return EditorResults.<Unit>completedFailure(Code.STATE_CONFLICT);
            if (put.status() != Status.OK) return EditorResults.completed(new Result<Unit>(put.status(), null, put.problem()));
            return releaseCurrent();
        }).thenApply(this::finishCleanup);
    }

    public CompletionStage<Result<Unit>> discardConfirmed(long revision) {
        if (!live() || busy() || releasePending() || saves.acknowledging() || saves.hasPendingAck()
                || revision != sequence() || !dirty()) {
            return EditorResults.completedFailure(Code.STATE_CONFLICT);
        }
        cleaning = true;
        changed();
        return drafts.discard(new DraftMark(draftId, revision)).thenCompose(result -> {
            if (!live() || revision != sequence()) return EditorResults.<Unit>completedFailure(Code.STATE_CONFLICT);
            if (result.status() != Status.OK) return EditorResults.completed(result);
            saves.cancelCheck();
            return releaseCurrent();
        }).thenApply(this::finishCleanup);
    }

    private CompletionStage<Result<Unit>> releaseCurrent() {
        if (!hasLivePreparation()) return EditorResults.completed(EditorResults.ok(Unit.DONE));
        return release(state.prepared().preparation()).thenApply(result -> {
            if (!live()) return EditorResults.<Unit>failed(Code.SESSION_INVALID);
            if (result.status() == Status.OK) {
                state.preparationReleased(true);
                if (drafts.dirty()) drafts.replaceSnapshot(draftSnapshot());
            }
            return result;
        });
    }

    private Result<Unit> finishCleanup(Result<Unit> result) {
        if (!live()) return EditorResults.failed(Code.SESSION_INVALID);
        cleaning = false;
        if (result.status() != Status.OK) state.pendingProblem(result.problem());
        changed();
        return result;
    }

    // ---------------------------------------------------------------- draft restore

    private void loadDraft() {
        long token = baseToken.next();
        EditorResults.guard(drafts.restore()).whenComplete((stored, error) -> ui.run(() -> {
            if (!live() || !baseToken.accepts(token)) {
                loadDone.complete(null);
                return;
            }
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
                loadProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "没有可恢复的手修草稿", null);
                state.pendingProblem(loadProblem);
                state.saveStatus(SaveStatus.FAILED);
                changed();
                loadDone.complete(null);
                return;
            }
            Draft draft = stored.value().get();
            if (!(draft.edit() instanceof AssetEdit edit) || edit.kind() != Kind.FRAME
                    || !(edit.content() instanceof ImageContent image) || edit.base() == null
                    || edit.baseLinkRevision() == null) {
                loadProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "该草稿不是画格手修稿", null);
                state.pendingProblem(loadProblem);
                state.saveStatus(SaveStatus.FAILED);
                changed();
                loadDone.complete(null);
                return;
            }
            state.base(edit.base());
            state.baseLinkRevision(edit.baseLinkRevision());
            state.targetFrame(edit.base().asset());
            state.name(edit.name());
            state.sourceNote(edit.sourceNote() == null ? "" : edit.sourceNote());
            state.changeNote(edit.changeNote() == null ? "" : edit.changeNote());
            state.contentResource(image.resource());
            state.inputs().clear();
            state.inputs().addAll(edit.inputs());
            state.prepared(null);
            state.preparedInfo(null);
            state.preparationReleased(true);
            if (state.formatConfirmed() || cleaning) return;
        state.formatConfirmed(true);
            state.baseLoaded(true);
            state.sequence(draft.head().sequence());
            drafts.adoptRestored(draft);
            saves.onEdit(draft.head().sequence());
            saves.markDirty();
            state.saveStatus(SaveStatus.DIRTY);
            state.pendingProblem(null);
            changed();
            loadDone.complete(null);
            // Refresh display metadata and whether the base has moved.
            EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), edit.base()))
                    .whenComplete((detail, failure) -> ui.run(() -> {
                        if (!live() || !baseToken.accepts(token) || !edit.base().equals(state.base())
                                || detail == null || detail.status() != Status.OK) return;
                        state.versionNumber(detail.value().info().versionNumber());
                        state.currentVersionNumber(detail.value().info().currentVersionNumber());
                        state.baseChanged(!edit.base().equals(detail.value().info().current()));
                        changed();
                    }));
        }));
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        baseToken.invalidate();
        prepareToken.invalidate();
        if (!busy() && hasLivePreparation()) release(state.prepared().preparation());
        if (releasePending() && !cleaning) release(pendingRelease);
        saves.close();
        drafts.close();
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }
}

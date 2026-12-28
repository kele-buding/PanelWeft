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
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.ImageContent;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Lookup;
import org.panelweft.api.PendingOperation;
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
    public boolean saving() { return saves.saving(); }
    public boolean closed() { return closed; }
    public Problem loadProblem() { return loadProblem; }
    public CompletionStage<Void> loading() { return loadDone; }
    public Ref base() { return state.base(); }
    public Ref savedRef() { return state.savedRef(); }
    public DraftCoordinator drafts() { return drafts; }
    public SaveCoordinator saves() { return saves; }

    public boolean canSave() {
        return !closed && state.baseLoaded() && state.baseLinkRevision() != null && state.contentResource() != null
                && !hasPendingUnknown() && pendingCheck() == null && !saving()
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
        releasePreparedQuietly();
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

    public CompletionStage<Result<Detail>> selectTarget(AssetId frameId) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (frameId == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少目标画格"));
        return EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), frameId))
                .thenCompose(summary -> summary.status() == Status.OK
                        ? selectTarget(frameId, summary.value().current())
                        : CompletableFuture.completedFuture(new Result<Detail>(summary.status(), null, summary.problem())))
                .thenCompose(this::unwrapSummaryFailure);
    }

    private CompletionStage<Result<Detail>> unwrapSummaryFailure(Result<Detail> result) {
        return CompletableFuture.completedFuture(result);
    }

    public CompletionStage<Result<Detail>> selectTarget(AssetId frameId, Ref baseRef) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (baseRef == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少基准版本"));
        if (frameId != null && !frameId.equals(baseRef.asset())) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "基准版本不属于目标画格"));
        }
        long token = baseToken.next();
        var answer = new CompletableFuture<Result<Detail>>();
        EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), baseRef))
                .whenComplete((detail, error) -> ui.run(() -> {
                    if (!live() || !baseToken.accepts(token)) {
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
                    if (value.kind() != Kind.FRAME || !(value.content() instanceof ImageContent image)) {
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
        if (saves.saving() || saves.hasPendingUnknown()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "保存结果处理中，暂不能更换文件"));
        }
        long token = prepareToken.next();
        var answer = new CompletableFuture<Result<PreparedImage>>();
        EditorResults.guard(resources.prepare(session, file)).whenComplete((prepared, error) -> ui.run(() -> {
            if (!live()) {
                if (prepared != null && prepared.status() == Status.OK) releaseQuietly(prepared.value().preparation());
                answer.complete(EditorResults.failed(Code.SESSION_INVALID, "手修页已关闭"));
                return;
            }
            if (!prepareToken.accepts(token)) {
                if (prepared != null && prepared.status() == Status.OK) releaseQuietly(prepared.value().preparation());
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
            if (state.prepared() != null && !state.preparationReleased()
                    && !state.prepared().preparation().equals(next.preparation())) {
                releaseQuietly(state.prepared().preparation());
            }
            state.prepared(next);
            state.preparedInfo(next.image());
            state.contentResource(next.image().id());
            state.preparationReleased(false);
            state.formatConfirmed(false);
            state.pendingProblem(null);
            state.unchanged(false);
            markEdited();
            answer.complete(prepared);
        }));
        return answer;
    }

    public void confirmFormat() {
        if (!live() || state.prepared() == null || !state.prepared().extensionMismatch()) return;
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
                new ImageContent(state.contentResource()), List.copyOf(state.inputs()), null,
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
        var answer = new CompletableFuture<Result<Link>>();
        EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), ref))
                .whenComplete((detail, error) -> ui.run(() -> {
                    if (!live()) {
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
        if (saves.saving() || saves.hasPendingUnknown() || saves.pendingCheck() != null) {
            return saves.save(this);
        }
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
        return drafts.putNow(mark, draftSnapshot()).thenCompose(put -> {
            if (put.status() != Status.OK) {
                return EditorResults.completed(new Result<Receipt>(put.status(), null, put.problem()));
            }
            return saves.save(this);
        });
    }

    @Override public Action action() { return Action.SAVE_ASSET; }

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
        state.lastReceipt(receipt);
        state.unchanged(!receipt.changed());
        state.pendingProblem(null);
        Binding binding = receipt.versions().stream()
                .filter(item -> draftId.equals(item.local())).findFirst()
                .orElse(receipt.versions().isEmpty() ? null : receipt.versions().getFirst());
        Ref target = binding == null ? state.base() : binding.saved();
        if (binding != null) {
            state.savedRef(binding.saved());
            state.versionNumber(binding.versionNumber());
            state.base(binding.saved());
            state.targetFrame(binding.saved().asset());
        }
        if (target == null) return CompletableFuture.completedFuture(null);
        CompletionStage<Result<Detail>> detailStage =
                EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), target));
        CompletionStage<Result<Summary>> summaryStage =
                EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), target.asset()));
        var preparation = hasLivePreparation() ? state.prepared().preparation() : null;
        CompletionStage<Result<Unit>> releaseStage = preparation == null
                ? EditorResults.completed(EditorResults.ok(Unit.DONE))
                : EditorResults.guard(resources.release(session, preparation));
        return detailStage.thenCombine(summaryStage, (detail, summary) -> {
            if (detail != null && detail.status() == Status.OK) {
                Detail value = detail.value();
                state.baseLinkRevision(value.linkRevision());
                state.baseChanged(!value.info().ref().equals(value.info().current()));
                state.versionNumber(value.info().versionNumber());
                state.currentVersionNumber(value.info().currentVersionNumber());
            }
            if (summary != null && summary.status() == Status.OK) {
                state.versionCount(summary.value().versionCount());
                state.currentVersionNumber(summary.value().currentVersionNumber());
            }
            return null;
        }).thenCombine(releaseStage, (ignored, released) -> {
            if (released != null && released.status() == Status.OK) {
                state.preparationReleased(true);
            }
            if (drafts.sequence() > attempt.snapshotSeq()) {
                drafts.replaceSnapshot(draftSnapshot());
            }
            return null;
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
        return EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), current))
                .thenCompose(detail -> {
                    if (detail.status() != Status.OK) {
                        return EditorResults.completed(new Result<Receipt>(detail.status(), null, detail.problem()));
                    }
                    if (detail.value().kind() != Kind.FRAME) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "当前版本不是画格"));
                    }
                    return saves.saveRebased(check, this, current, detail.value().linkRevision());
                });
    }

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

    public CompletionStage<Result<Lookup>> verifyUnknown() {
        return saves.verifyUnknown(this);
    }

    public CompletionStage<Result<Lookup>> recover(PendingOperation operation) {
        return saves.recover(operation, this);
    }

    /** Cancels only when no submit is in flight and no result awaits verification. */
    public CompletionStage<Result<Unit>> cancelAndRelease() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (saves.saving()) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "保存正在进行"));
        if (saves.hasPendingUnknown()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "保存结果待核对，准备暂不能释放"));
        }
        CompletionStage<Result<Unit>> releaseStage;
        if (hasLivePreparation()) {
            releaseStage = EditorResults.guard(resources.release(session, state.prepared().preparation()));
        } else {
            releaseStage = EditorResults.completed(EditorResults.ok(Unit.DONE));
        }
        return releaseStage.thenCompose(released -> {
            if (released.status() != Status.OK) return EditorResults.completed(released);
            if (hasLivePreparation()) {
                state.preparationReleased(true);
                changed();
            }
            return EditorResults.completed(EditorResults.ok(Unit.DONE));
        });
    }

    private void releasePreparedQuietly() {
        if (state.prepared() != null && !state.preparationReleased()) {
            releaseQuietly(state.prepared().preparation());
            state.preparationReleased(true);
        }
    }

    private void releaseQuietly(org.panelweft.api.PreparationId preparation) {
        if (preparation == null) return;
        try {
            EditorResults.guard(resources.release(session, preparation));
        } catch (RuntimeException ignored) {
            // Best-effort cleanup; Core reclaims leftovers on session close.
        }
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
                        if (!live() || detail == null || detail.status() != Status.OK) return;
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
        if (!saves.saving() && !saves.hasPendingUnknown()) {
            releasePreparedQuietly();
        }
        saves.close();
        drafts.close();
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }
}

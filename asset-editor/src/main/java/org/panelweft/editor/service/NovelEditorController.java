package org.panelweft.editor.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Binding;
import org.panelweft.api.Change;
import org.panelweft.api.ChapterEdit;
import org.panelweft.api.ChapterEntry;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Kind;
import org.panelweft.api.Lookup;
import org.panelweft.api.NovelContent;
import org.panelweft.api.NovelEdit;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Problem;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Span;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Summary;
import org.panelweft.api.TextContent;
import org.panelweft.api.Unit;
import org.panelweft.editor.model.ChapterDraft;
import org.panelweft.editor.model.DraftState;
import org.panelweft.editor.model.NovelEditState;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.SaveAttempt;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;

/**
 * A-S2-05 / A-DD-W07 novel editor: restores the chapter combination M from the novel
 * version N, lets the user add/rename/proof/remove/reorder chapters, stages a whole-book
 * {@link NovelEdit} draft and submits through the shared SaveCoordinator. A chapter's own
 * current version C is read independently and never silently replaces B or M.
 */
public final class NovelEditorController implements SaveCoordinator.Target, AutoCloseable {
    private enum LoadKind { OPEN, DRAFT }

    private record LoadedChapter(ChapterEntry entry, Detail detail, Ref currentC) { }

    private record LoadData(Summary novelSummary, Detail novelDetail, List<LoadedChapter> chapters) { }

    private record DraftBookData(Summary novelSummary, Detail novelDetail, Map<AssetId, Ref> currentByAsset) { }

    private final Session session;
    private final AssetQueryService queries;
    private final StructureService structures;
    private final AssetCommandService commands;
    private final DraftService draftService;
    private final ProjectService projects;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;
    private final NovelEditState state = new NovelEditState();
    private final RequestToken loadToken = new RequestToken();
    private final CompletableFuture<Void> loadDone = new CompletableFuture<>();
    private final DraftId draftId;
    private final DraftCoordinator drafts;
    private final SaveCoordinator saves;

    private Problem loadProblem;
    private List<DraftId> orderCheckpoint;
    private boolean closed;
    /** True while a restored whole-book draft should be addressed by its draft id. */
    private boolean draftIdentity;

    private NovelEditorController(Session session, AssetQueryService queries, StructureService structures,
                                  AssetCommandService commands, DraftService draftService, ProjectService projects,
                                  UiScheduler ui, BooleanSupplier alive, Runnable listener, DraftId draftId) {
        this.session = Objects.requireNonNull(session, "session");
        this.queries = Objects.requireNonNull(queries, "queries");
        this.structures = Objects.requireNonNull(structures, "structures");
        this.commands = commands;
        this.draftService = Objects.requireNonNull(draftService, "draftService");
        this.projects = Objects.requireNonNull(projects, "projects");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
        this.draftId = Objects.requireNonNull(draftId, "draftId");
        state.draftId(draftId);
        this.drafts = new DraftCoordinator(session, draftId, draftService, ui, this.alive, this::onDraftState);
        this.saves = new SaveCoordinator(session, commands, structures, projects, drafts, ui,
                this.alive, this::onSaveState);
    }

    public static NovelEditorController open(Session session, Ref novelRef, AssetQueryService queries,
                                             StructureService structures, AssetCommandService commands,
                                             DraftService draftService, ProjectService projects,
                                             UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        Objects.requireNonNull(novelRef, "novelRef");
        var controller = new NovelEditorController(session, queries, structures, commands, draftService,
                projects, ui, alive, listener, new DraftId(UUID.randomUUID()));
        controller.load(novelRef);
        return controller;
    }

    public static NovelEditorController openDraft(Session session, DraftId draftId, AssetQueryService queries,
                                                  StructureService structures, AssetCommandService commands,
                                                  DraftService draftService, ProjectService projects,
                                                  UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        Objects.requireNonNull(draftId, "draftId");
        var controller = new NovelEditorController(session, queries, structures, commands, draftService,
                projects, ui, alive, listener, draftId);
        controller.draftIdentity = true;
        controller.loadDraft();
        return controller;
    }

    public NovelEditState state() { return state; }
    public Session session() { return session; }
    public DraftId draftId() { return draftId; }
    public long sequence() { return drafts.sequence(); }
    public AssetId assetId() { return state.assetId(); }
    public Ref baseN() { return state.baseN(); }
    public boolean dirty() { return drafts.dirty(); }
    public SaveStatus saveStatus() { return saves.status(); }
    public PendingCheck pendingCheck() { return saves.pendingCheck(); }
    public boolean hasPendingUnknown() { return saves.hasPendingUnknown(); }
    public boolean saving() { return saves.saving(); }
    public boolean closed() { return closed; }
    public boolean draftIdentity() { return draftIdentity; }
    public boolean readOnly() { return state.readOnly(); }
    public Problem loadProblem() { return loadProblem; }
    public CompletionStage<Void> loading() { return loadDone; }
    public boolean loaded() { return state.loaded(); }
    public Ref savedRef() { return state.savedRef(); }
    public DraftCoordinator drafts() { return drafts; }
    public SaveCoordinator saves() { return saves; }
    public boolean reorderPending() { return orderCheckpoint != null; }

    public boolean canSave() {
        return !closed && state.loaded() && !state.readOnly() && drafts.dirty()
                && !saves.hasPendingUnknown() && saves.pendingCheck() == null && !saves.saving();
    }

    private void changed() {
        if (!closed) listener.run();
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
    }

    private boolean editable() {
        return live() && state.loaded() && !state.readOnly();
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

    // ---------------------------------------------------------------- load

    public CompletionStage<Void> load(Ref novelRef) {
        long token = loadToken.next();
        CompletableFuture<Result<LoadData>> loadedData =
                EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), novelRef.asset()))
                .thenCompose(summary -> {
                    if (summary.status() != Status.OK) {
                        return CompletableFuture.<Result<LoadData>>completedFuture(
                                new Result<LoadData>(summary.status(), null, summary.problem()));
                    }
                    return EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), novelRef))
                            .thenCompose(detail -> {
                                if (detail.status() != Status.OK) {
                                    return CompletableFuture.<Result<LoadData>>completedFuture(
                                            new Result<LoadData>(detail.status(), null, detail.problem()));
                                }
                                Detail value = detail.value();
                                if (value.kind() != Kind.NOVEL || !(value.content() instanceof NovelContent content)) {
                                    return CompletableFuture.<Result<LoadData>>completedFuture(
                                            EditorResults.failed(Code.INVALID_ARGUMENT, "目标不是原文资产"));
                                }
                                return loadEntries(content.chapters(), 0, new ArrayList<>())
                                        .thenApply(entries -> {
                                            if (entries.status() == Status.OK) {
                                                return EditorResults.ok(new LoadData(summary.value(), value, entries.value()));
                                            }
                                            return new Result<LoadData>(entries.status(), null, entries.problem());
                                        });
                            });
                }).toCompletableFuture();
        loadedData
                .whenComplete((result, error) -> ui.run(() -> {
                    if (!live() || !loadToken.accepts(token)) {
                        loadDone.complete(null);
                        return;
                    }
                    applyLoad(result);
                    loadDone.complete(null);
                }));
        return loadDone;
    }

    private CompletionStage<Result<List<LoadedChapter>>> loadEntries(List<ChapterEntry> entries, int index,
                                                                      List<LoadedChapter> acc) {
        if (index >= entries.size()) return CompletableFuture.completedFuture(EditorResults.ok(List.copyOf(acc)));
        ChapterEntry entry = entries.get(index);
        return EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), entry.chapter()))
                .thenCompose(detail -> {
                    if (detail.status() != Status.OK) {
                        return CompletableFuture.completedFuture(new Result<List<LoadedChapter>>(detail.status(), null, detail.problem()));
                    }
                    Detail value = detail.value();
                    if (value.kind() != Kind.CHAPTER || !(value.content() instanceof TextContent)) {
                        return CompletableFuture.completedFuture(EditorResults.failed(Code.INVALID_ARGUMENT, "章节内容类型无效"));
                    }
                    return EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), entry.chapter().asset()))
                            .thenCompose(summary -> {
                                if (summary.status() != Status.OK) {
                                    return CompletableFuture.completedFuture(new Result<List<LoadedChapter>>(summary.status(), null, summary.problem()));
                                }
                                acc.add(new LoadedChapter(entry, value, summary.value().current()));
                                return loadEntries(entries, index + 1, acc);
                            });
                });
    }

    private void applyLoad(Result<LoadData> result) {
        if (result == null || result.status() != Status.OK) {
            loadProblem = result == null ? EditorResults.problem(Code.PERSISTENCE_ERROR, "读取原文失败", null)
                    : result.problem();
            state.loaded(false);
            state.pendingProblem(loadProblem);
            state.saveStatus(SaveStatus.FAILED);
            changed();
            return;
        }
        LoadData data = result.value();
        Detail detail = data.novelDetail();
        Summary summary = data.novelSummary();
        Ref requested = detail.info().ref();
        state.firstImport(false);
        state.name(detail.name());
        state.source(null);
        state.baseN(requested);
        state.currentNovel(summary.current());
        state.assetId(requested.asset());
        state.sourceNote(detail.info().sourceNote() == null ? "" : detail.info().sourceNote());
        state.changeNote(detail.info().changeNote() == null ? "" : detail.info().changeNote());
        state.versionNumber(detail.info().versionNumber());
        state.currentVersionNumber(detail.info().currentVersionNumber());
        state.versionCount(summary.versionCount());
        state.readOnly(!requested.equals(summary.current()));
        state.baseChanged(!requested.equals(summary.current()));
        var entries = new ArrayList<ChapterEntry>();
        var chapters = new ArrayList<ChapterDraft>();
        for (LoadedChapter loaded : data.chapters()) {
            entries.add(loaded.entry());
            String body = ((TextContent) loaded.detail().content()).text();
            chapters.add(new ChapterDraft(new DraftId(UUID.randomUUID()), loaded.entry().chapter().asset(),
                    loaded.entry().chapter(), loaded.entry().chapter(), loaded.currentC(),
                    loaded.entry().title(), body, null));
        }
        state.lockedEntries(entries);
        state.chapters(chapters);
        state.removed(Set.of());
        state.selectedLocal(chapters.isEmpty() ? null : chapters.getFirst().local());
        state.loaded(true);
        state.pendingProblem(null);
        state.saveStatus(SaveStatus.CLEAN);
        state.savedRef(null);
        state.unchanged(false);
        state.sequence(0);
        loadProblem = null;
        orderCheckpoint = null;
        changed();
    }

    private void loadDraft() {
        long token = loadToken.next();
        EditorResults.guard(drafts.restore()).whenComplete((stored, error) -> ui.run(() -> {
            if (!live() || !loadToken.accepts(token)) {
                loadDone.complete(null);
                return;
            }
            if (stored == null || stored.status() != Status.OK) {
                loadProblem = stored == null ? EditorResults.problem(Code.PERSISTENCE_ERROR, "草稿读取失败", null)
                        : stored.problem();
                state.loaded(false);
                state.pendingProblem(loadProblem);
                state.saveStatus(SaveStatus.FAILED);
                changed();
                loadDone.complete(null);
                return;
            }
            if (stored.value().isEmpty()) {
                loadProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "没有可恢复的整书草稿", null);
                state.loaded(false);
                state.pendingProblem(loadProblem);
                state.saveStatus(SaveStatus.FAILED);
                changed();
                loadDone.complete(null);
                return;
            }
            Draft draft = stored.value().get();
            if (!(draft.edit() instanceof NovelEdit edit)) {
                loadProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "该草稿不是整书草稿", null);
                state.loaded(false);
                state.pendingProblem(loadProblem);
                state.saveStatus(SaveStatus.FAILED);
                changed();
                loadDone.complete(null);
                return;
            }
            if (edit.base() == null) {
                applyImportDraft(draft, edit);
                loadDone.complete(null);
                return;
            }
            loadDraftBook(draft, edit, token).whenComplete((applied, failure) ->
                    ui.run(() -> loadDone.complete(null)));
        }));
    }

    private CompletionStage<Void> loadDraftBook(Draft draft, NovelEdit edit, long token) {
        Ref base = edit.base();
        return EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), base.asset()))
                .thenCompose(summary -> {
                    if (summary.status() != Status.OK) {
                        failDraft(summary.problem(), token);
                        return CompletableFuture.completedFuture(null);
                    }
                    return EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), base))
                            .thenCompose(detail -> {
                                if (detail.status() != Status.OK) {
                                    failDraft(detail.problem(), token);
                                    return CompletableFuture.completedFuture(null);
                                }
                                Detail value = detail.value();
                                if (value.kind() != Kind.NOVEL || !(value.content() instanceof NovelContent content)) {
                                    failDraft(EditorResults.problem(Code.INVALID_ARGUMENT, "草稿基准不是原文", null), token);
                                    return CompletableFuture.completedFuture(null);
                                }
                                List<ChapterEntry> entries = content.chapters();
                                return loadCurrentVersions(entries, 0, new LinkedHashMap<>()).thenApply(currents -> {
                                    if (currents.status() != Status.OK) {
                                        failDraft(currents.problem(), token);
                                        return null;
                                    }
                                    if (!live() || !loadToken.accepts(token)) return null;
                                    applyBookDraft(draft, edit, summary.value(), value, entries, currents.value());
                                    return null;
                                });
                            });
                });
    }

    private CompletionStage<Result<Map<AssetId, Ref>>> loadCurrentVersions(List<ChapterEntry> entries, int index,
                                                                           Map<AssetId, Ref> acc) {
        if (index >= entries.size()) return CompletableFuture.completedFuture(EditorResults.ok(acc));
        AssetId asset = entries.get(index).chapter().asset();
        return EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), asset))
                .thenCompose(summary -> {
                    if (summary.status() != Status.OK) {
                        return CompletableFuture.completedFuture(new Result<Map<AssetId, Ref>>(summary.status(), null, summary.problem()));
                    }
                    acc.put(asset, summary.value().current());
                    return loadCurrentVersions(entries, index + 1, acc);
                });
    }

    private void failDraft(Problem problem, long token) {
        if (!live() || !loadToken.accepts(token)) return;
        loadProblem = problem;
        state.loaded(false);
        state.pendingProblem(problem);
        state.saveStatus(SaveStatus.FAILED);
        changed();
    }

    private void applyImportDraft(Draft draft, NovelEdit edit) {
        state.firstImport(true);
        state.name(edit.name());
        state.source(edit.source());
        state.baseN(null);
        state.currentNovel(null);
        state.assetId(null);
        state.sourceNote(edit.sourceNote() == null ? "" : edit.sourceNote());
        state.changeNote(edit.changeNote() == null ? "" : edit.changeNote());
        var chapters = new ArrayList<ChapterDraft>();
        for (ChapterEdit ce : edit.chapters()) {
            chapters.add(new ChapterDraft(ce.local(), null, null, ce.base(), null, ce.title(), ce.body(), ce.original()));
        }
        state.chapters(chapters);
        state.lockedEntries(List.of());
        state.removed(Set.of());
        state.selectedLocal(chapters.isEmpty() ? null : chapters.getFirst().local());
        state.readOnly(false);
        state.baseChanged(false);
        state.versionNumber(0);
        state.currentVersionNumber(0);
        state.versionCount(0);
        state.sequence(draft.head().sequence());
        state.loaded(true);
        state.pendingProblem(null);
        state.savedRef(null);
        state.unchanged(false);
        drafts.adoptRestored(draft);
        saves.onEdit(draft.head().sequence());
        saves.markDirty();
        state.saveStatus(SaveStatus.DIRTY);
        loadProblem = null;
        orderCheckpoint = null;
        changed();
    }

    private void applyBookDraft(Draft draft, NovelEdit edit, Summary novelSummary, Detail baseDetail,
                                List<ChapterEntry> entries, Map<AssetId, Ref> currents) {
        Map<AssetId, ChapterEntry> locked = new LinkedHashMap<>();
        for (ChapterEntry entry : entries) locked.put(entry.chapter().asset(), entry);
        var chapters = new ArrayList<ChapterDraft>();
        for (ChapterEdit ce : edit.chapters()) {
            if (ce.base() == null) {
                chapters.add(new ChapterDraft(ce.local(), null, null, null, null, ce.title(), ce.body(), ce.original()));
                continue;
            }
            ChapterEntry m = locked.get(ce.base().asset());
            if (m == null) {
                failDraft(EditorResults.problem(Code.ILLEGAL_REFERENCE, "草稿章节不在原文组合中", null), loadToken.current());
                return;
            }
            chapters.add(new ChapterDraft(ce.local(), ce.base().asset(), m.chapter(), ce.base(),
                    currents.get(ce.base().asset()), ce.title(), ce.body(), null));
        }
        state.firstImport(false);
        state.name(edit.name());
        state.source(null);
        state.baseN(edit.base());
        state.currentNovel(novelSummary.current());
        state.assetId(edit.base().asset());
        state.sourceNote(edit.sourceNote() == null ? "" : edit.sourceNote());
        state.changeNote(edit.changeNote() == null ? "" : edit.changeNote());
        state.versionNumber(baseDetail.info().versionNumber());
        state.currentVersionNumber(baseDetail.info().currentVersionNumber());
        state.versionCount(novelSummary.versionCount());
        state.readOnly(false);
        state.baseChanged(!edit.base().equals(novelSummary.current()));
        state.lockedEntries(entries);
        state.chapters(chapters);
        state.removed(missingFrom(entries, chapters));
        state.selectedLocal(chapters.isEmpty() ? null : chapters.getFirst().local());
        state.sequence(draft.head().sequence());
        state.loaded(true);
        state.pendingProblem(null);
        state.saveStatus(SaveStatus.DIRTY);
        state.savedRef(null);
        state.unchanged(false);
        drafts.adoptRestored(draft);
        saves.onEdit(draft.head().sequence());
        saves.markDirty();
        loadProblem = null;
        orderCheckpoint = null;
        changed();
    }

    // ---------------------------------------------------------------- editing

    public void onNameChanged(String value) {
        if (!editable()) return;
        String next = value == null ? "" : value;
        if (next.equals(state.name())) return;
        state.name(next);
        markEdited();
    }

    public void onSourceNoteChanged(String value) {
        if (!editable()) return;
        String next = value == null ? "" : value;
        if (next.equals(state.sourceNote())) return;
        state.sourceNote(next);
        markEdited();
    }

    public void onChangeNoteChanged(String value) {
        if (!editable()) return;
        String next = value == null ? "" : value;
        if (next.equals(state.changeNote())) return;
        state.changeNote(next);
        markEdited();
    }

    public void selectChapter(int index) {
        if (!live() || !state.loaded()) return;
        if (index < 0 || index >= state.chapters().size()) return;
        state.selectedLocal(state.chapters().get(index).local());
        changed();
    }

    public void selectChapter(DraftId local) {
        if (!live() || !state.loaded() || state.indexOf(local) < 0) return;
        state.selectedLocal(local);
        changed();
    }

    public Result<Unit> renameChapter(DraftId local, String title) {
        if (!editable()) return EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑");
        ChapterDraft chapter = state.chapter(local);
        if (chapter == null) return EditorResults.failed(Code.INVALID_ARGUMENT, "章节不存在");
        String next = title == null ? "" : title;
        if (next.equals(chapter.title())) return EditorResults.ok(Unit.DONE);
        state.replaceChapter(chapter.withTitle(next));
        markEdited();
        return EditorResults.ok(Unit.DONE);
    }

    public Result<Unit> renameChapter(int index, String title) {
        if (index < 0 || index >= state.chapters().size()) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "章节不存在");
        }
        return renameChapter(state.chapters().get(index).local(), title);
    }

    public Result<Unit> editBody(DraftId local, String body) {
        if (!editable()) return EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑");
        ChapterDraft chapter = state.chapter(local);
        if (chapter == null) return EditorResults.failed(Code.INVALID_ARGUMENT, "章节不存在");
        String next = body == null ? "" : body;
        if (next.equals(chapter.body())) return EditorResults.ok(Unit.DONE);
        state.replaceChapter(chapter.withBody(next));
        markEdited();
        return EditorResults.ok(Unit.DONE);
    }

    public Result<Unit> editBody(int index, String body) {
        if (index < 0 || index >= state.chapters().size()) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "章节不存在");
        }
        return editBody(state.chapters().get(index).local(), body);
    }

    /** Adds a new local chapter at the end; B stays null so a save creates a fresh chapter asset. */
    public Result<ChapterDraft> addChapter() {
        if (!editable()) return EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑");
        var chapter = new ChapterDraft(new DraftId(UUID.randomUUID()), null, null, null, null,
                "新章节", "", null);
        state.chapters().add(chapter);
        state.selectedLocal(chapter.local());
        orderCheckpoint = null;
        markEdited();
        return EditorResults.ok(chapter);
    }

    public Result<Unit> moveChapter(int from, int to) {
        if (!editable()) return EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑");
        int size = state.chapters().size();
        if (from < 0 || from >= size || to < 0 || to >= size || from == to) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "章节位置无效");
        }
        if (orderCheckpoint == null) {
            orderCheckpoint = new ArrayList<>();
            for (ChapterDraft chapter : state.chapters()) orderCheckpoint.add(chapter.local());
        }
        ChapterDraft moved = state.chapters().remove(from);
        state.chapters().add(to, moved);
        markEdited();
        return EditorResults.ok(Unit.DONE);
    }

    public Result<Unit> moveChapterUp(int index) {
        if (index <= 0) return EditorResults.failed(Code.INVALID_ARGUMENT, "已在首位");
        return moveChapter(index, index - 1);
    }

    public Result<Unit> moveChapterDown(int index) {
        if (index < 0 || index >= state.chapters().size() - 1) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "已在末位");
        }
        return moveChapter(index, index + 1);
    }

    /** Restores the order from before the first pending move; selection and chapter bodies stay. */
    public Result<Unit> cancelReorder() {
        if (!editable()) return EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑");
        if (orderCheckpoint == null) return EditorResults.failed(Code.STATE_CONFLICT, "没有待取消的调序");
        Map<DraftId, ChapterDraft> byLocal = new HashMap<>();
        for (ChapterDraft chapter : state.chapters()) byLocal.put(chapter.local(), chapter);
        var restored = new ArrayList<ChapterDraft>();
        for (DraftId local : orderCheckpoint) {
            ChapterDraft chapter = byLocal.remove(local);
            if (chapter != null) restored.add(chapter);
        }
        for (ChapterDraft remaining : state.chapters()) {
            if (byLocal.containsKey(remaining.local())) restored.add(remaining);
        }
        orderCheckpoint = null;
        state.chapters(restored);
        markEdited();
        return EditorResults.ok(Unit.DONE);
    }

    /**
     * Removes a chapter from the current composition. Existing chapters are only recorded in
     * {@code removed} (their assets/current pointers/history stay in Core); new local chapters
     * simply disappear. The caller asks the user to confirm before invoking this.
     */
    public Result<ChapterDraft> removeChapter(int index) {
        if (!editable()) return EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑");
        if (index < 0 || index >= state.chapters().size()) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "章节不存在");
        }
        ChapterDraft removed = state.chapters().remove(index);
        if (removed.assetId() != null) state.removed().add(removed.assetId());
        orderCheckpoint = null;
        if (removed.local().equals(state.selectedLocal())) {
            state.selectedLocal(state.chapters().isEmpty() ? null
                    : state.chapters().get(Math.min(index, state.chapters().size() - 1)).local());
        }
        markEdited();
        return EditorResults.ok(removed);
    }

    public Result<ChapterDraft> removeChapter(DraftId local) {
        return removeChapter(state.indexOf(local));
    }

    private void markEdited() {
        if (closed || !state.loaded()) return;
        Result<NovelEdit> snapshot = draftSnapshot();
        if (snapshot.status() != Status.OK) {
            state.pendingProblem(snapshot.problem());
            changed();
            return;
        }
        DraftMark mark = drafts.markNewEdit(snapshot.value());
        state.sequence(mark.sequence());
        saves.onEdit(mark.sequence());
        state.saveStatus(saves.status());
        state.pendingProblem(null);
        changed();
    }

    /** Raw draft snapshot: blank titles are allowed so the user can clear and retype them. */
    private Result<NovelEdit> draftSnapshot() {
        var chapters = new ArrayList<ChapterEdit>();
        for (ChapterDraft chapter : state.chapters()) {
            chapters.add(new ChapterEdit(chapter.local(), chapter.baseB(), chapter.title(), chapter.body(),
                    state.firstImport() ? chapter.original() : null));
        }
        Set<AssetId> removed = state.firstImport() ? Set.of()
                : missingFrom(state.lockedEntries(), state.chapters());
        return EditorResults.ok(new NovelEdit(state.firstImport() ? null : state.baseN(),
                state.name() == null ? "" : state.name(),
                state.firstImport() ? state.source() : null, chapters, removed,
                blankToNull(state.sourceNote()), blankToNull(state.changeNote())));
    }

    /** Formal validation and construction of the NovelEdit submitted to StructureService.saveNovel. */
    public Result<NovelEdit> buildNovelEdit(long sequence) {
        if (closed) return EditorResults.failed(Code.SESSION_INVALID, "编辑页已关闭");
        if (!state.loaded()) return EditorResults.failed(Code.STATE_CONFLICT, "原文尚未加载完成");
        if (state.readOnly()) return EditorResults.failed(Code.STATE_CONFLICT, "只读版本不能保存");
        String name = state.name() == null ? "" : state.name().strip();
        if (name.isEmpty()) return EditorResults.failed(Code.INVALID_ARGUMENT, "名称不能为空", "name");
        if (state.chapters().isEmpty()) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "至少保留一章", "chapters");
        }
        var chapters = new ArrayList<ChapterEdit>();
        if (state.firstImport()) {
            String source = state.source();
            if (source == null || source.isEmpty()) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "缺少原文", "source");
            }
            int offset = 0;
            for (ChapterDraft chapter : state.chapters()) {
                if (chapter.title().strip().isEmpty()) {
                    return EditorResults.failed(Code.INVALID_ARGUMENT, "章节标题不能为空", "chapterTitle");
                }
                Span span = chapter.original();
                if (chapter.baseB() != null || span == null || span.start() != offset || span.end() > source.length()) {
                    return EditorResults.failed(Code.INVALID_ARGUMENT, "章节区间不连续", "chapters");
                }
                offset = span.end();
                chapters.add(new ChapterEdit(chapter.local(), null, chapter.title().strip(), chapter.body(), span));
            }
            if (offset != source.length()) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "章节区间未覆盖全文", "chapters");
            }
            return EditorResults.ok(new NovelEdit(null, name, source, chapters, Set.of(),
                    blankToNull(state.sourceNote()), blankToNull(state.changeNote())));
        }
        if (state.baseN() == null) return EditorResults.failed(Code.STATE_CONFLICT, "缺少原文基准", "base");
        Map<AssetId, ChapterEntry> locked = new HashMap<>();
        for (ChapterEntry entry : state.lockedEntries()) locked.put(entry.chapter().asset(), entry);
        for (ChapterDraft chapter : state.chapters()) {
            if (chapter.title().strip().isEmpty()) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "章节标题不能为空", "chapterTitle");
            }
            if (chapter.isNew()) {
                if (chapter.baseB() != null) {
                    return EditorResults.failed(Code.STATE_CONFLICT, "新章节不能冒用旧基准", "chapter");
                }
                chapters.add(new ChapterEdit(chapter.local(), null, chapter.title().strip(), chapter.body(), null));
            } else {
                if (!locked.containsKey(chapter.assetId())) {
                    return EditorResults.failed(Code.ILLEGAL_REFERENCE, "章节不属于原文组合", "chapter");
                }
                if (chapter.baseB() == null) {
                    return EditorResults.failed(Code.STATE_CONFLICT, "章节缺少编辑基准", "chapter");
                }
                chapters.add(new ChapterEdit(chapter.local(), chapter.baseB(), chapter.title().strip(),
                        chapter.body(), null));
            }
        }
        Set<AssetId> removed = missingFrom(state.lockedEntries(), state.chapters());
        return EditorResults.ok(new NovelEdit(state.baseN(), name, null, chapters, removed,
                blankToNull(state.sourceNote()), blankToNull(state.changeNote())));
    }

    private static Set<AssetId> missingFrom(List<ChapterEntry> locked, List<ChapterDraft> chapters) {
        Set<AssetId> present = new HashSet<>();
        for (ChapterDraft chapter : chapters) if (chapter.assetId() != null) present.add(chapter.assetId());
        Set<AssetId> missing = new LinkedHashSet<>();
        for (ChapterEntry entry : locked) {
            AssetId asset = entry.chapter().asset();
            if (!present.contains(asset)) missing.add(asset);
        }
        return missing;
    }

    // ---------------------------------------------------------------- SaveCoordinator.Target

    @Override public Action action() { return Action.SAVE_NOVEL; }

    @Override
    public boolean ownsPending(PendingOperation operation) {
        if (operation == null || operation.submitted() == null) return false;
        if (operation.key().action() != Action.SAVE_NOVEL) return false;
        if (!session.project().equals(operation.key().project())) return false;
        if (!draftId.equals(operation.submitted().draft())) return false;
        if (operation.asset() != null && state.assetId() != null && !operation.asset().equals(state.assetId())) {
            return false;
        }
        return true;
    }

    @Override
    public Result<Edit> encode(long frozenSequence) {
        Result<NovelEdit> built = buildNovelEdit(frozenSequence);
        if (built.status() != Status.OK) return new Result<>(built.status(), null, built.problem());
        return EditorResults.ok(built.value());
    }

    @Override
    public CompletionStage<Void> onSaveOk(Receipt receipt, SaveAttempt attempt) {
        state.unchanged(!receipt.changed());
        state.pendingProblem(null);
        var bindings = new HashMap<DraftId, Binding>();
        for (Binding binding : receipt.versions()) bindings.put(binding.local(), binding);
        Binding root = bindings.get(draftId);
        Ref savedN = root != null ? root.saved() : null;
        if (savedN == null && !receipt.versions().isEmpty()) savedN = receipt.versions().getFirst().saved();
        if (savedN != null) {
            state.baseN(savedN);
            state.currentNovel(savedN);
            state.assetId(savedN.asset());
            state.savedRef(savedN);
            if (root != null) state.versionNumber(root.versionNumber());
        }
        NovelEdit submitted = attempt.snapshot() instanceof NovelEdit edit ? edit : null;
        List<ChapterEntry> newLocked;
        if (submitted != null) {
            newLocked = new ArrayList<>();
            for (ChapterEdit ce : submitted.chapters()) {
                Binding binding = bindings.get(ce.local());
                Ref exact = binding != null ? binding.saved() : ce.base();
                if (exact != null) newLocked.add(new ChapterEntry(exact, ce.title().strip()));
            }
        } else {
            newLocked = new ArrayList<>();
            for (ChapterDraft chapter : state.chapters()) {
                Binding binding = bindings.get(chapter.local());
                Ref exact = binding != null ? binding.saved()
                        : chapter.baseB() != null ? chapter.baseB() : chapter.baseM();
                if (exact != null) newLocked.add(new ChapterEntry(exact, chapter.title().strip()));
            }
        }
        var rebound = new ArrayList<ChapterDraft>();
        for (ChapterDraft chapter : state.chapters()) {
            Binding binding = bindings.get(chapter.local());
            ChapterDraft next;
            if (binding != null) {
                next = chapter.withAsset(binding.saved().asset(), binding.saved(), binding.saved(), binding.saved());
            } else if (!chapter.isNew()) {
                Ref m = chapter.baseB() != null ? chapter.baseB() : chapter.baseM();
                next = chapter.withBaseM(m);
            } else {
                next = chapter;
            }
            rebound.add(next.withoutOriginal());
        }
        state.chapters(rebound);
        state.firstImport(false);
        state.source(null);
        state.lockedEntries(newLocked);
        state.removed(missingFrom(newLocked, rebound));
        state.baseChanged(false);
        orderCheckpoint = null;
        draftIdentity = false;
        if (state.indexOf(state.selectedLocal()) < 0) {
            state.selectedLocal(rebound.isEmpty() ? null : rebound.getFirst().local());
        }
        if (drafts.sequence() > attempt.snapshotSeq()) {
            Result<NovelEdit> snapshot = draftSnapshot();
            if (snapshot.status() == Status.OK) drafts.replaceSnapshot(snapshot.value());
        }
        if (state.assetId() == null) {
            changed();
            return CompletableFuture.completedFuture(null);
        }
        return EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), state.assetId()))
                .thenCompose(summary -> ui.deliver(() -> {
                    if (!live()) return CompletableFuture.completedFuture(null);
                    if (summary != null && summary.status() == Status.OK) {
                        state.versionCount(summary.value().versionCount());
                        state.currentVersionNumber(summary.value().currentVersionNumber());
                        state.currentNovel(summary.value().current());
                    }
                    changed();
                    return CompletableFuture.completedFuture(null);
                }));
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

    @Override
    public void installRebase(Ref current, long linkRevision) {
        if (current == null) return;
        if (state.assetId() != null && state.assetId().equals(current.asset())) {
            state.baseN(current);
            state.currentNovel(current);
        } else {
            for (int i = 0; i < state.chapters().size(); i++) {
                ChapterDraft chapter = state.chapters().get(i);
                if (chapter.assetId() != null && chapter.assetId().equals(current.asset())) {
                    state.chapters().set(i, chapter.withBaseB(current).withCurrentC(current));
                }
            }
        }
        state.baseChanged(false);
        state.pendingProblem(null);
        changed();
    }

    public CompletionStage<Result<Receipt>> save() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!state.loaded() || state.readOnly()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前不能保存"));
        }
        return saves.save(this);
    }

    public CompletionStage<Result<Receipt>> confirmDuplicate() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        PendingCheck check = saves.pendingCheck();
        if (check == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待确认的同名结果"));
        }
        return saves.confirmCheck(check, this);
    }

    public void cancelCheck() {
        if (!live()) return;
        saves.cancelCheck();
        state.pendingProblem(null);
        state.saveStatus(saves.status());
        changed();
    }

    public CompletionStage<Result<Receipt>> rebaseAndSave() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        PendingCheck check = saves.pendingCheck();
        if (check == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待重定的冲突"));
        }
        Change change = check.problem().differences().isEmpty() ? null : check.problem().differences().getFirst();
        Ref current = change == null ? null : change.current();
        if (current == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "缺少当前版本"));
        }
        if (state.baseN() != null && (change.seen().equals(state.baseN())
                || (state.assetId() != null && state.assetId().equals(current.asset())))) {
            return rebaseBook(check, current);
        }
        int index = -1;
        for (int i = 0; i < state.chapters().size(); i++) {
            ChapterDraft chapter = state.chapters().get(i);
            if (chapter.assetId() != null && chapter.assetId().equals(current.asset())
                    && (change.seen().equals(chapter.baseB()) || chapter.baseB() == null
                    || !chapter.baseB().equals(current))) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "无法定位冲突章节"));
        }
        ChapterDraft chapter = state.chapters().get(index);
        state.chapters().set(index, chapter.withBaseB(current).withCurrentC(current));
        state.pendingProblem(null);
        changed();
        return saves.saveRebased(check, this, current, 0L);
    }

    private CompletionStage<Result<Receipt>> rebaseBook(PendingCheck check, Ref current) {
        return EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), current))
                .thenCompose(detail -> {
                    if (detail.status() != Status.OK) {
                        return EditorResults.completed(new Result<Receipt>(detail.status(), null, detail.problem()));
                    }
                    Detail value = detail.value();
                    if (value.kind() != Kind.NOVEL || !(value.content() instanceof NovelContent content)) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "当前版本不是原文"));
                    }
                    List<ChapterEntry> entries = content.chapters();
                    Set<AssetId> newAssets = new HashSet<>();
                    Map<AssetId, ChapterEntry> byAsset = new HashMap<>();
                    for (ChapterEntry entry : entries) {
                        newAssets.add(entry.chapter().asset());
                        byAsset.put(entry.chapter().asset(), entry);
                    }
                    Set<AssetId> localAssets = new HashSet<>();
                    for (ChapterDraft chapter : state.chapters()) {
                        if (chapter.assetId() != null) localAssets.add(chapter.assetId());
                    }
                    for (AssetId asset : localAssets) {
                        if (!newAssets.contains(asset)) {
                            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT,
                                    "现行组合缺少本地章节，请重新载入对照"));
                        }
                    }
                    for (AssetId asset : newAssets) {
                        if (!localAssets.contains(asset) && !state.removed().contains(asset)) {
                            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT,
                                    "现行组合包含本地未列出的章节，请重新载入对照"));
                        }
                    }
                    state.baseN(current);
                    state.currentNovel(current);
                    state.lockedEntries(entries);
                    var updated = new ArrayList<ChapterDraft>();
                    for (ChapterDraft chapter : state.chapters()) {
                        if (chapter.assetId() == null) {
                            updated.add(chapter);
                            continue;
                        }
                        ChapterEntry entry = byAsset.get(chapter.assetId());
                        Ref oldM = chapter.baseM();
                        Ref newM = entry.chapter();
                        Ref newB = chapter.baseB();
                        if (newB != null && newB.equals(oldM)) newB = newM;
                        updated.add(new ChapterDraft(chapter.local(), chapter.assetId(), newM, newB,
                                chapter.currentC(), chapter.title(), chapter.body(), chapter.original()));
                    }
                    state.chapters(updated);
                    state.removed(missingFrom(entries, updated));
                    state.baseChanged(false);
                    state.pendingProblem(null);
                    changed();
                    return saves.saveRebased(check, this, current, 0L);
                });
    }

    public CompletionStage<Result<Lookup>> verifyUnknown() {
        return saves.verifyUnknown(this);
    }

    public CompletionStage<Result<Lookup>> recover(PendingOperation operation) {
        return saves.recover(operation, this);
    }

    /** Confirms discarding local input; only the confirmed draft sequence is removed. */
    public CompletionStage<Result<Unit>> discardConfirmed() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (saves.hasPendingUnknown() || saves.saving()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "保存结果待核对"));
        }
        DraftMark mark = new DraftMark(draftId, drafts.sequence());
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

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        loadToken.invalidate();
        saves.close();
        drafts.close();
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }
}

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
import org.panelweft.api.Access;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Binding;
import org.panelweft.api.Change;
import org.panelweft.api.ChapterEntry;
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
import org.panelweft.api.Problem;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Summary;
import org.panelweft.api.TextContent;
import org.panelweft.api.Unit;
import org.panelweft.api.Use;
import org.panelweft.editor.model.DraftState;
import org.panelweft.editor.model.LinkSlot;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.SaveAttempt;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.model.ScriptEditState;
import org.panelweft.editor.model.SourceSelection;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;

/**
 * A-S3-02 / A-DD-W08 script editor: name, plot/action/dialogue, exact novel or chapter
 * source (with its book version and chapter index verified locally before saving), exact
 * version references (CHARACTER/SCENE/PROP and MATERIAL to readable IMAGE/FRAME), shared
 * draft and SaveCoordinator pipeline. The old source never follows a newer novel version.
 */
public final class ScriptEditorController implements SaveCoordinator.Target, AutoCloseable {
    public record RebasePreview(PendingCheck check, long sequence, Ref current, long linkRevision, Detail detail) { }

    private record DetailSummary(Result<Detail> detail, Result<Summary> summary) { }

    private final Session session;
    private final AssetQueryService queries;
    private final StructureService structures;
    private final AssetCommandService commands;
    private final ProjectService projects;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;
    private final DraftCoordinator drafts;
    private final SaveCoordinator saves;
    private final ScriptEditState state = new ScriptEditState();
    private final RequestToken loadToken = new RequestToken();
    private final RequestToken referenceToken = new RequestToken();
    private final RequestToken sourceToken = new RequestToken();
    private final CompletableFuture<Void> loadDone = new CompletableFuture<>();

    private boolean closed;
    private Problem loadProblem;
    private boolean recoveryDisplay;
    private boolean draftIdentity;
    private boolean placeholderDraft;
    private RebasePreview rebasePreview;

    private ScriptEditorController(Session session, DraftId draftId, AssetQueryService queries,
                                   StructureService structures, AssetCommandService commands,
                                   DraftService draftsService, ProjectService projects, UiScheduler ui,
                                   BooleanSupplier alive, Runnable listener) {
        this.session = Objects.requireNonNull(session, "session");
        this.queries = Objects.requireNonNull(queries, "queries");
        this.structures = structures;
        this.commands = Objects.requireNonNull(commands, "commands");
        this.projects = Objects.requireNonNull(projects, "projects");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
        state.draftId(draftId);
        this.drafts = new DraftCoordinator(session, draftId, draftsService, ui, this.alive, this::onDraftState);
        this.saves = new SaveCoordinator(session, commands, structures, projects, drafts, ui, this.alive,
                this::onSaveState);
    }

    public static ScriptEditorController open(Session session, Ref exact, AssetQueryService queries,
                                              StructureService structures, AssetCommandService commands,
                                              DraftService drafts, ProjectService projects,
                                              UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        Objects.requireNonNull(exact, "exact");
        var controller = new ScriptEditorController(session, new DraftId(UUID.randomUUID()), queries,
                structures, commands, drafts, projects, ui, alive, listener);
        controller.load(exact);
        return controller;
    }

    public static ScriptEditorController newDraft(Session session, DraftId draftId, AssetQueryService queries,
                                                  StructureService structures, AssetCommandService commands,
                                                  DraftService drafts, ProjectService projects,
                                                  UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        Objects.requireNonNull(draftId, "draftId");
        var controller = new ScriptEditorController(session, draftId, queries, structures, commands, drafts,
                projects, ui, alive, listener);
        controller.state.loaded(true);
        controller.state.saveStatus(SaveStatus.CLEAN);
        controller.draftIdentity = true;
        controller.placeholderDraft = true;
        controller.loadDone.complete(null);
        return controller;
    }

    public static ScriptEditorController openDraft(Session session, DraftId draftId, AssetQueryService queries,
                                                   StructureService structures, AssetCommandService commands,
                                                   DraftService drafts, ProjectService projects,
                                                   UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        Objects.requireNonNull(draftId, "draftId");
        var controller = new ScriptEditorController(session, draftId, queries, structures, commands, drafts,
                projects, ui, alive, listener);
        controller.draftIdentity = true;
        controller.loadDraft();
        return controller;
    }

    /** Builds a display-only editor for a pending SAVE_ASSET operation (script draft). */
    public static ScriptEditorController forRecovery(Session session, DraftId draftId, AssetQueryService queries,
                                                     StructureService structures, AssetCommandService commands,
                                                     DraftService drafts, ProjectService projects,
                                                     UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        Objects.requireNonNull(draftId, "draftId");
        var controller = new ScriptEditorController(session, draftId, queries, structures, commands, drafts,
                projects, ui, alive, listener);
        controller.state.saveStatus(SaveStatus.AWAITING_VERIFY);
        controller.recoveryDisplay = true;
        controller.draftIdentity = true;
        controller.loadDone.complete(null);
        return controller;
    }

    public ScriptEditState state() { return state; }
    public Session session() { return session; }
    public AssetQueryService queries() { return queries; }
    public StructureService structures() { return structures; }
    public UiScheduler scheduler() { return ui; }
    public DraftId draftId() { return drafts.draftId(); }
    public AssetId assetId() { return state.assetId(); }
    public Ref base() { return state.base(); }
    public long sequence() { return drafts.sequence(); }
    public boolean dirty() { return drafts.dirty(); }
    public boolean closed() { return closed; }
    public SaveStatus saveStatus() { return saves.status(); }
    public PendingCheck pendingCheck() { return saves.pendingCheck(); }
    public boolean hasPendingUnknown() { return saves.hasPendingUnknown(); }
    public boolean saving() { return saves.status() == SaveStatus.SAVING; }
    public boolean leaveBlocked() {
        return saving() || hasPendingUnknown() || saves.acknowledging() || saves.hasPendingAck();
    }
    public boolean readOnly() { return state.readOnly(); }
    public boolean draftIdentity() { return draftIdentity; }
    public boolean draftConflict() { return drafts.conflict(); }
    public Problem draftProblem() { return drafts.lastProblem(); }
    public boolean hasPendingAck() { return saves.hasPendingAck(); }
    public CompletionStage<Void> loading() { return loadDone; }
    public Problem loadProblem() { return loadProblem; }
    public DraftCoordinator drafts() { return drafts; }
    public SaveCoordinator saves() { return saves; }
    public RebasePreview rebasePreview() { return rebasePreview; }
    public boolean loaded() { return state.loaded(); }

    public boolean canSave() {
        return !closed && state.loaded() && dirty() && !state.readOnly() && !hasPendingUnknown()
                && pendingCheck() == null && !saving() && !drafts.conflict() && saves.planAllowsSave();
    }

    public boolean fieldsEditable() {
        return !closed && state.loaded() && !state.readOnly();
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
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

    private <T> CompletionStage<T> onUi(Supplier<CompletionStage<T>> work) {
        return ui.deliver(work);
    }

    /** Runs a UI callback only while this editor is still live. */
    public void onUi(Runnable action) {
        ui.run(() -> {
            if (live()) action.run();
        });
    }

    private void invalidateRebase() {
        rebasePreview = null;
    }

    // ---------------------------------------------------------------- loading

    private void load(Ref exact) {
        long token = loadToken.next();
        state.saveStatus(SaveStatus.DIRTY);
        EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), exact))
                .whenComplete((detail, error) -> ui.run(() -> {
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
                    Detail value = detail.value();
                    if (value.kind() != Kind.SCRIPT) {
                        loadProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "目标不是脚本资产", null);
                        state.pendingProblem(loadProblem);
                        state.saveStatus(SaveStatus.FAILED);
                        changed();
                        loadDone.complete(null);
                        return;
                    }
                    boolean historical = !exact.equals(value.info().current());
                    applyDetail(value, historical);
                    loadSummaryCount(exact.asset());
                    changed();
                    loadDone.complete(null);
                }));
    }

    private void loadSummaryCount(AssetId assetId) {
        EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), assetId))
                .whenComplete((summary, error) -> ui.run(() -> {
                    if (!live() || state.assetId() == null || !state.assetId().equals(assetId)) return;
                    if (summary != null && summary.status() == Status.OK) {
                        state.versionCount(summary.value().versionCount());
                        state.currentVersionNumber(summary.value().currentVersionNumber());
                        changed();
                    }
                }));
    }

    private void applyDetail(Detail detail, boolean historical) {
        if (detail.kind() != Kind.SCRIPT) {
            loadProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "目标不是脚本资产", null);
            state.saveStatus(SaveStatus.FAILED);
            state.pendingProblem(loadProblem);
            return;
        }
        state.loaded(true);
        state.name(detail.name());
        TextContent content = detail.content() instanceof TextContent text ? text : new TextContent("", "", "");
        state.plot(content.text());
        state.action(content.action());
        state.dialogue(content.dialogue());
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
        state.source(SourceSelection.none());
        state.sourceVerified(true);
        for (Link link : links) {
            if (link.use() == Use.SOURCE) {
                if (link.sourceNovel() != null) {
                    state.source(SourceSelection.chapter(link.sourceNovel(), link.input(), link.chapterIndex(),
                            "", link.note() == null ? "" : link.note()));
                    // The chapter must still exist at its recorded zero-based position in that exact book version.
                    state.sourceVerified(false);
                } else {
                    state.source(SourceSelection.whole(link.input(), link.note() == null ? "" : link.note()));
                }
            } else {
                state.references().add(new LinkSlot(link.position(), link.input(), link.use(), link.note(),
                        "", 0, link));
            }
        }
        if (!state.source().isNone()) resolveSourceLocation(true);
    }

    private record SourceLookup(Result<List<ChapterEntry>> chapters, Result<Detail> novel) { }

    /**
     * Resolves the exact source for display and (when asked) verifies that a chapter source is
     * still present at its recorded zero-based position in the referenced historical book
     * version. Stored links are never silently rewritten to a newer book version.
     */
    private void resolveSourceLocation(boolean validateChapter) {
        SourceSelection source = state.source();
        if (source.isNone() || source.novelRef() == null) return;
        long token = sourceToken.next();
        if (validateChapter && source.mode() == SourceSelection.Mode.CHAPTER) {
            state.sourceVerified(false);
        }
        CompletionStage<Result<List<ChapterEntry>>> chapterStage;
        if (source.mode() == SourceSelection.Mode.CHAPTER) {
            chapterStage = ui.deliver(() -> {
                if (structures == null) {
                    return CompletableFuture.completedFuture(
                            EditorResults.<List<ChapterEntry>>failed(Code.STATE_CONFLICT, "缺少章节服务"));
                }
                return EditorResults.guard(structures.chapters(new Query(session, UUID.randomUUID()),
                        source.novelRef()));
            });
        } else {
            chapterStage = CompletableFuture.completedFuture(EditorResults.ok(List.of()));
        }
        CompletionStage<Result<Detail>> novelStage = ui.deliver(() ->
                EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), source.novelRef())));
        chapterStage.thenCombine(novelStage, SourceLookup::new).whenComplete((lookup, error) -> ui.run(() -> {
            if (!live() || !sourceToken.accepts(token) || lookup == null) return;
            SourceSelection current = state.source();
            if (current.mode() != source.mode() || !source.novelRef().equals(current.novelRef())) return;
            if (source.mode() == SourceSelection.Mode.CHAPTER
                    && !source.chapterRef().equals(current.chapterRef())) return;
            applySourceLocation(current, source, lookup, validateChapter);
            changed();
        }));
    }

    private void applySourceLocation(SourceSelection current, SourceSelection captured, SourceLookup lookup,
                                     boolean validateChapter) {
        String novelName = current.novelName();
        Result<Detail> novel = lookup.novel();
        if (novel != null && novel.status() == Status.OK && novel.value() != null
                && novel.value().kind() == Kind.NOVEL && captured.novelRef().equals(novel.value().info().ref())) {
            novelName = novel.value().name();
        }
        if (current.mode() == SourceSelection.Mode.WHOLE_NOVEL) {
            state.source(SourceSelection.whole(current.novelRef(), novelName));
            if (validateChapter) state.sourceVerified(true);
            return;
        }
        boolean found = false;
        String chapterTitle = current.chapterTitle();
        Result<List<ChapterEntry>> chapters = lookup.chapters();
        if (current.mode() == SourceSelection.Mode.CHAPTER
                && chapters != null && chapters.status() == Status.OK && chapters.value() != null) {
            List<ChapterEntry> entries = chapters.value();
            int index = current.chapterIndex();
            if (index >= 0 && index < entries.size()) {
                ChapterEntry entry = entries.get(index);
                if (entry.chapter().equals(current.chapterRef())) {
                    found = true;
                    chapterTitle = entry.title();
                }
            }
        }
        state.source(SourceSelection.chapter(current.novelRef(), current.chapterRef(), current.chapterIndex(),
                novelName, chapterTitle));
        if (validateChapter) state.sourceVerified(found);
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
                state.pendingProblem(loadProblem);
                state.saveStatus(SaveStatus.FAILED);
                changed();
                loadDone.complete(null);
                return;
            }
            if (stored.value().isEmpty()) {
                loadProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "没有可恢复的脚本草稿", null);
                state.loaded(false);
                state.saveStatus(SaveStatus.FAILED);
                changed();
                loadDone.complete(null);
                return;
            }
            Draft draft = stored.value().get();
            if (!(draft.edit() instanceof AssetEdit edit) || edit.kind() != Kind.SCRIPT) {
                loadProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "该草稿不是脚本类型", null);
                state.loaded(false);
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
        state.loaded(true);
        state.name(edit.name());
        TextContent content = edit.content() instanceof TextContent text ? text : new TextContent("", "", "");
        state.plot(content.text());
        state.action(content.action());
        state.dialogue(content.dialogue());
        state.base(edit.base());
        state.baseLinkRevision(edit.baseLinkRevision());
        state.sourceNote(edit.sourceNote() == null ? "" : edit.sourceNote());
        state.changeNote(edit.changeNote() == null ? "" : edit.changeNote());
        state.assetId(edit.base() == null ? null : edit.base().asset());
        state.sequence(draft.head().sequence());
        state.readOnly(false);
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

    public void onNameChanged(String value) { setField(state.name(), value, state::name); }
    public void onPlotChanged(String value) { setField(state.plot(), value, state::plot); }
    public void onActionChanged(String value) { setField(state.action(), value, state::action); }
    public void onDialogueChanged(String value) { setField(state.dialogue(), value, state::dialogue); }
    public void onSourceNoteChanged(String value) { setField(state.sourceNote(), value, state::sourceNote); }
    public void onChangeNoteChanged(String value) { setField(state.changeNote(), value, state::changeNote); }

    private void setField(String current, String value, java.util.function.Consumer<String> setter) {
        if (!fieldsEditable()) return;
        String next = value == null ? "" : value;
        if (next.equals(current)) return;
        setter.accept(next);
        edited();
    }

    private void edited() {
        placeholderDraft = false;
        invalidateRebase();
        DraftMark mark = drafts.markNewEdit(encodeRaw());
        state.sequence(mark.sequence());
        saves.onEdit(mark.sequence());
        state.saveStatus(saves.status());
        state.pendingProblem(null);
        changed();
    }

    // ---------------------------------------------------------------- source

    public Result<Unit> clearSource() {
        if (!fieldsEditable()) return EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑");
        if (state.source().isNone()) return EditorResults.ok(Unit.DONE);
        state.source(SourceSelection.none());
        state.sourceVerified(true);
        edited();
        return EditorResults.ok(Unit.DONE);
    }

    /** Selects a whole novel version after verifying the exact Ref is a readable NOVEL version. */
    public CompletionStage<Result<SourceSelection>> chooseWholeNovel(Ref novelRef) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!fieldsEditable()) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "只读版本不能修改来源"));
        if (novelRef == null) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少原文版本", "source"));
        }
        long token = referenceToken.next();
        return ui.deliver(() -> EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), novelRef)))
                .thenCompose(detail -> ui.deliver(() -> {
                    if (!live() || !referenceToken.accepts(token)) return EditorResults.completedFailure(Code.SESSION_INVALID);
                    if (detail.status() != Status.OK) return EditorResults.completed(new Result<>(detail.status(), null, detail.problem()));
                    Detail value = detail.value();
                    if (value.kind() != Kind.NOVEL || !novelRef.equals(value.info().ref())) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT,
                                "来源必须是原文的具体版本", "source"));
                    }
                    if (value.info().content() != Access.AVAILABLE || !value.info().ability().readable()) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT,
                                "所选原文版本不可用", "source"));
                    }
                    SourceSelection selection = SourceSelection.whole(novelRef, value.name());
                    state.source(selection);
                    state.sourceVerified(true);
                    edited();
                    resolveSourceLocation(false);
                    return EditorResults.completed(EditorResults.ok(state.source()));
                }));
    }

    /**
     * Selects one chapter of a specific novel version. The chapter must exist at its exact
     * version in that book version; invalid chapter/order keeps the previous selection.
     */
    public CompletionStage<Result<SourceSelection>> chooseChapter(Ref novelRef, Ref chapterRef) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!fieldsEditable()) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "只读版本不能修改来源"));
        if (novelRef == null || chapterRef == null || structures == null) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少原文或章节版本", "source"));
        }
        long token = referenceToken.next();
        return ui.deliver(() -> EditorResults.guard(
                        structures.chapters(new Query(session, UUID.randomUUID()), novelRef)))
                .thenCompose(chapters -> ui.deliver(() -> {
                    if (!live() || !referenceToken.accepts(token)) return EditorResults.completedFailure(Code.SESSION_INVALID);
                    if (chapters.status() != Status.OK) {
                        return EditorResults.completed(new Result<>(chapters.status(), null, chapters.problem()));
                    }
                    List<ChapterEntry> entries = chapters.value();
                    int index = -1;
                    for (int i = 0; i < entries.size(); i++) {
                        if (entries.get(i).chapter().equals(chapterRef)) {
                            index = i;
                            break;
                        }
                    }
                    if (index < 0) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT,
                                "来源章节不存在于所选原文版本", "source"));
                    }
                    SourceSelection selection = SourceSelection.chapter(novelRef, chapterRef, index, "",
                            entries.get(index).title());
                    state.source(selection);
                    state.sourceVerified(true);
                    edited();
                    resolveSourceLocation(false);
                    return EditorResults.completed(EditorResults.ok(state.source()));
                }));
    }

    /** Selects a chapter by its zero-based position in the chosen novel version. */
    public CompletionStage<Result<SourceSelection>> chooseChapterAt(Ref novelRef, int index) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!fieldsEditable()) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "只读版本不能修改来源"));
        if (novelRef == null || structures == null) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少原文版本", "source"));
        }
        long token = referenceToken.next();
        return ui.deliver(() -> EditorResults.guard(
                        structures.chapters(new Query(session, UUID.randomUUID()), novelRef)))
                .thenCompose(chapters -> ui.deliver(() -> {
                    if (!live() || !referenceToken.accepts(token)) return EditorResults.completedFailure(Code.SESSION_INVALID);
                    if (chapters.status() != Status.OK) {
                        return EditorResults.completed(new Result<>(chapters.status(), null, chapters.problem()));
                    }
                    List<ChapterEntry> entries = chapters.value();
                    if (index < 0 || index >= entries.size()) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT,
                                "来源章节序号无效", "source"));
                    }
                    ChapterEntry entry = entries.get(index);
                    SourceSelection selection = SourceSelection.chapter(novelRef, entry.chapter(), index, "",
                            entry.title());
                    state.source(selection);
                    state.sourceVerified(true);
                    edited();
                    resolveSourceLocation(false);
                    return EditorResults.completed(EditorResults.ok(state.source()));
                }));
    }

    /** Reads the chapter list of one exact novel version for the source chooser. */
    public CompletionStage<Result<List<ChapterEntry>>> chapterOptions(Ref novelRef) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (novelRef == null || structures == null) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少原文版本", "source"));
        }
        return ui.deliver(() -> EditorResults.guard(
                structures.chapters(new Query(session, UUID.randomUUID()), novelRef)));
    }

    // ---------------------------------------------------------------- references

    /** Adds one exact reference after checking the use/target kind and version availability. */
    public CompletionStage<Result<LinkSlot>> addReference(Ref ref, Use use, String note,
                                                         String displayName, long versionNumber) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!fieldsEditable()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "只读版本不能修改引用"));
        }
        if (ref == null || use == null) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少引用版本或用途", "references"));
        }
        if (!allowedUse(use)) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT,
                    "脚本不支持该引用用途", "references"));
        }
        long token = referenceToken.next();
        return ui.deliver(() -> EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), ref)))
                .thenCompose(detail -> ui.deliver(() -> {
                    if (!live() || !referenceToken.accepts(token)) return EditorResults.completedFailure(Code.SESSION_INVALID);
                    if (detail.status() != Status.OK) {
                        return EditorResults.completed(new Result<>(detail.status(), null, detail.problem()));
                    }
                    Detail value = detail.value();
                    if (!ref.equals(value.info().ref())) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "所选版本不一致", "references"));
                    }
                    if (value.info().content() != Access.AVAILABLE || !value.info().ability().readable()) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT,
                                "所选版本当前不可用", "references"));
                    }
                    String mismatch = kindMismatch(use, value.kind(), value.content());
                    if (mismatch != null) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, mismatch, "references"));
                    }
                    boolean duplicate = state.references().stream()
                            .anyMatch(slot -> !slot.removalPending() && slot.ref().equals(ref) && slot.use() == use);
                    if (duplicate) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "重复引用", "references"));
                    }
                    int number = state.references().size() + 1;
                    String position = "ref-" + number;
                    while (referencePositionTaken(position)) position = "ref-" + (++number);
                    var slot = new LinkSlot(position, ref, use, note,
                            displayName == null || displayName.isBlank() ? value.name() : displayName,
                            versionNumber > 0 ? versionNumber : value.info().versionNumber());
                    state.references().add(slot);
                    edited();
                    return EditorResults.completed(EditorResults.ok(slot));
                }));
    }

    public CompletionStage<Result<LinkSlot>> addReference(Ref ref, Use use) {
        return addReference(ref, use, null, null, 0);
    }

    public CompletionStage<Result<LinkSlot>> addReference(Ref ref, Use use, String note) {
        return addReference(ref, use, note, null, 0);
    }

    private static boolean allowedUse(Use use) {
        return use == Use.CHARACTER || use == Use.SCENE || use == Use.PROP || use == Use.MATERIAL;
    }

    private static String kindMismatch(Use use, Kind kind, org.panelweft.api.Content content) {
        return switch (use) {
            case CHARACTER -> kind == Kind.CHARACTER ? null : "角色引用只能指向角色版本";
            case SCENE -> kind == Kind.SCENE ? null : "场景引用只能指向场景版本";
            case PROP -> kind == Kind.PROP ? null : "道具引用只能指向道具版本";
            case MATERIAL -> kind == Kind.IMAGE || kind == Kind.FRAME
                    ? (content instanceof ImageContent ? null : "素材引用必须是图像或画格")
                    : "素材引用只能指向图像或画格版本";
            default -> "该用途不适用于脚本";
        };
    }

    private boolean referencePositionTaken(String position) {
        return state.references().stream().anyMatch(slot -> slot.position().equals(position));
    }

    public void toggleReferenceRemoval(LinkSlot slot) {
        if (!fieldsEditable() || slot == null) return;
        if (!state.references().contains(slot)) return;
        slot.toggleRemoval();
        edited();
    }

    /** Builds the raw snapshot used for drafts; formal validation happens in encode(). */
    private AssetEdit encodeRaw() {
        String name = state.name() == null ? "" : state.name().strip();
        List<Link> links = new ArrayList<>();
        SourceSelection source = state.source();
        if (source.mode() == SourceSelection.Mode.WHOLE_NOVEL) {
            links.add(new Link(source.novelRef(), Use.SOURCE, "source", null, null, null));
        } else if (source.mode() == SourceSelection.Mode.CHAPTER && source.chapterRef() != null
                && source.chapterIndex() != null) {
            links.add(new Link(source.chapterRef(), Use.SOURCE, "source", null,
                    source.novelRef(), source.chapterIndex()));
        }
        for (LinkSlot slot : state.references()) {
            if (!slot.removalPending()) links.add(slot.toLink());
        }
        TextContent content = new TextContent(
                state.plot() == null ? "" : state.plot(),
                state.action() == null ? "" : state.action(),
                state.dialogue() == null ? "" : state.dialogue());
        return new AssetEdit(Kind.SCRIPT, state.base(), state.baseLinkRevision(), name, content, links, null,
                blankToNull(state.sourceNote()), blankToNull(state.changeNote()));
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    /** Formal local validation and construction of the AssetEdit submitted to Core. */
    public Result<AssetEdit> validateAndBuild(long sequence) {
        if (closed) return EditorResults.failed(Code.SESSION_INVALID, "编辑页已关闭");
        if (!state.loaded()) return EditorResults.failed(Code.STATE_CONFLICT, "脚本尚未加载完成");
        if (state.readOnly()) return EditorResults.failed(Code.STATE_CONFLICT, "只读版本不能保存");
        String name = state.name() == null ? "" : state.name().strip();
        if (name.isEmpty()) return EditorResults.failed(Code.INVALID_ARGUMENT, "名称不能为空", "name");
        if (isBlank(state.plot()) && isBlank(state.action()) && isBlank(state.dialogue())) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "剧情、动作、对白至少一项非空", "content");
        }
        SourceSelection source = state.source();
        if (source.mode() == SourceSelection.Mode.CHAPTER) {
            if (source.novelRef() == null || source.chapterRef() == null || source.chapterIndex() == null
                    || source.chapterIndex() < 0 || !state.sourceVerified()) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "来源章节不存在于所选原文版本", "source");
            }
        } else if (source.mode() == SourceSelection.Mode.WHOLE_NOVEL && source.novelRef() == null) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "缺少原文版本", "source");
        }
        return EditorResults.ok(encodeRaw());
    }

    private static boolean isBlank(String value) {
        return value == null || value.strip().isEmpty();
    }

    // ---------------------------------------------------------------- SaveCoordinator.Target

    @Override public Action action() { return Action.SAVE_ASSET; }

    @Override
    public boolean ownsPending(PendingOperation operation) {
        if (operation == null || operation.submitted() == null) return false;
        if (operation.key().action() != Action.SAVE_ASSET) return false;
        if (!session.project().equals(operation.key().project())) return false;
        DraftMark mark = operation.submitted();
        if (!mark.draft().equals(drafts.draftId())) return false;
        if (!recoveryDisplay && drafts.sequence() > 0 && mark.sequence() > drafts.sequence()) return false;
        AssetId target = state.assetId() != null ? state.assetId()
                : state.base() != null ? state.base().asset() : null;
        if (operation.asset() != null && target != null && !operation.asset().equals(target)) return false;
        if (operation.asset() != null && target == null && drafts.sequence() > 0) return false;
        return true;
    }

    @Override
    public Result<Edit> encode(long sequence) {
        Result<AssetEdit> built = validateAndBuild(sequence);
        if (built.status() != Status.OK) return new Result<>(built.status(), null, built.problem());
        return EditorResults.ok(built.value());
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
            return failedApply(Code.PENDING, "保存已提交，读取保存版本失败，请重试核对原操作");
        }
        Detail value = detail.value();
        if (value.kind() != Kind.SCRIPT || !value.info().ref().equals(saved)
                || value.info().versionNumber() != binding.versionNumber()) {
            return failedApply(Code.PENDING, "保存版本与回执不一致，请重试核对原操作");
        }
        boolean noNewerInput = drafts.sequence() <= attempt.snapshotSeq();
        if (noNewerInput) {
            state.name(value.name());
            TextContent content = value.content() instanceof TextContent text ? text : new TextContent("", "", "");
            state.plot(content.text());
            state.action(content.action());
            state.dialogue(content.dialogue());
            state.sourceNote(value.info().sourceNote() == null ? "" : value.info().sourceNote());
            state.changeNote("");
            applyLinks(value.effective());
        }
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
        draftIdentity = false;
        placeholderDraft = false;
        recoveryDisplay = false;
        invalidateRebase();
        state.saveStatus(noNewerInput ? SaveStatus.SAVED : SaveStatus.DIRTY);
        if (!noNewerInput) {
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
        var problem = EditorResults.problem(code == Code.SESSION_INVALID ? Code.SESSION_INVALID : Code.PENDING,
                message, null);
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

    public boolean rebaseReady() {
        PendingCheck check = saves.pendingCheck();
        RebasePreview preview = rebasePreview;
        if (check == null || preview == null) return false;
        Ref current = conflictCurrent(check);
        return preview.check() == check && preview.sequence() == drafts.sequence()
                && current != null && current.equals(preview.current());
    }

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
                        state.readOnly(true);
                        state.currentVersionNumber(detail.value().info().currentVersionNumber());
                    } else {
                        applyDetail(detail.value(), false);
                    }
                    loadSummaryCount(assetId);
                    changed();
                }));
    }

    public boolean isUntouchedPlaceholder() {
        return placeholderDraft && !closed && drafts.sequence() == 0 && !drafts.dirty()
                && state.base() == null && state.assetId() == null
                && state.name().isEmpty() && state.plot().isEmpty() && state.action().isEmpty()
                && state.dialogue().isEmpty() && state.references().isEmpty() && state.source().isNone();
    }

    /** Removes the untouched placeholder draft; only valid before the first edit or save. */
    public CompletionStage<Result<Unit>> cleanupPlaceholder() {
        if (!isUntouchedPlaceholder()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有未编辑的占位稿"));
        }
        placeholderDraft = false;
        return drafts.discardPlaceholder();
    }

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

    public void retryDraft() {
        if (!live()) return;
        drafts.retryAutosave();
        changed();
    }

    public CompletionStage<Result<Unit>> retryAcknowledge() {
        return saves.retryAcknowledge().thenCompose(result -> onUi(() -> {
            changed();
            return EditorResults.completed(result);
        }));
    }

    public CompletionStage<Result<Lookup>> verifyUnknown() {
        return saves.verifyUnknown(this);
    }

    public CompletionStage<Result<Lookup>> recover(PendingOperation operation) {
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
        referenceToken.invalidate();
        sourceToken.invalidate();
        saves.close();
        drafts.close();
    }
}

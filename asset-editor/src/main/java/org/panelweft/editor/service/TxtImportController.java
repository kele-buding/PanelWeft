package org.panelweft.editor.service;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.Binding;
import org.panelweft.api.ChapterEdit;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Job;
import org.panelweft.api.Lookup;
import org.panelweft.api.NovelEdit;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Problem;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Span;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.TaskManager;
import org.panelweft.api.Unit;
import org.panelweft.editor.model.DraftRebase;
import org.panelweft.editor.model.DraftState;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.SaveAttempt;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.model.TextReadLimits;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;

/**
 * A-S2-01: TXT selection, background strict reading, single-chapter preview and the
 * first-import {@code saveNovel} submission. The whole text always becomes one chapter
 * in P0; automatic splitting is P1 (W06B) and is not enabled here.
 */
public final class TxtImportController implements SaveCoordinator.Target, AutoCloseable {
    private final Session session;
    private final TaskManager tasks;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;
    private final TextReadLimits limits;
    private final DraftId draftId = new DraftId(UUID.randomUUID());
    private final DraftId chapterDraftId = new DraftId(UUID.randomUUID());
    private final DraftCoordinator drafts;
    private final SaveCoordinator saves;
    private final RequestToken readToken = new RequestToken();

    private Path file;
    private String source;
    private String name = "";
    private String chapterTitle = "第一章";
    private String sourceNote = "";
    private String changeNote = "";
    private boolean reading;
    private Problem readProblem;
    private boolean previewing;
    private long sequence;
    private SaveStatus saveStatus = SaveStatus.CLEAN;
    private Problem saveProblem;
    private Receipt lastReceipt;
    private Ref savedRef;
    private Ref savedChapterRef;
    private boolean imported;
    private Job<String> readJob;
    private CompletableFuture<Result<String>> readDelivery;
    private long editRevision;
    private boolean formEdited;
    private boolean discarding;
    private boolean closed;

    public TxtImportController(Session session, AssetCommandService commands, StructureService structures,
                               DraftService draftService, ProjectService projects, TaskManager tasks,
                               UiScheduler ui, BooleanSupplier alive, Runnable listener, TextReadLimits limits) {
        this.session = Objects.requireNonNull(session, "session");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
        this.limits = limits == null ? TextReadLimits.DEFAULT : limits;
        this.drafts = new DraftCoordinator(session, draftId, draftService, ui, this.alive, this::onDraftState);
        this.saves = new SaveCoordinator(session, commands, structures, projects, drafts, ui,
                this.alive, this::onSaveState);
    }

    public Session session() { return session; }
    public Path file() { return file; }
    public String source() { return source; }
    public String name() { return name; }
    public String chapterTitle() { return chapterTitle; }
    public String sourceNote() { return sourceNote; }
    public String changeNote() { return changeNote; }
    public boolean reading() { return reading; }
    public Problem readProblem() { return readProblem; }
    public boolean previewing() { return previewing; }
    public DraftId draftId() { return draftId; }
    public DraftId chapterDraftId() { return chapterDraftId; }
    public long sequence() { return sequence; }
    public SaveStatus saveStatus() { return saveStatus; }
    public Problem saveProblem() { return saveProblem; }
    public PendingCheck pendingCheck() { return saves.pendingCheck(); }
    public boolean hasPendingUnknown() { return saves.hasPendingUnknown(); }
    public boolean saving() { return saves.status() == SaveStatus.SAVING; }
    public boolean imported() { return imported; }
    public boolean closed() { return closed; }
    public boolean dirty() { return formEdited || drafts.dirty(); }
    public long editRevision() { return editRevision; }
    public boolean discarding() { return discarding; }
    public boolean canChooseFile() {
        return live() && !reading && !discarding && !saving() && !hasPendingUnknown()
                && !dirty() && savedRef == null && pendingCheck() == null;
    }
    public Ref savedRef() { return savedRef; }
    public Ref savedChapterRef() { return savedChapterRef; }
    public Receipt lastReceipt() { return lastReceipt; }
    public DraftCoordinator drafts() { return drafts; }
    public SaveCoordinator saves() { return saves; }

    /** Confirmation is allowed once a complete source is previewed and no write is blocked. */
    public boolean canConfirm() {
        return live() && previewing && !reading && !discarding && !imported && !saves.hasPendingUnknown()
                && saves.pendingCheck() == null && !saving() && !drafts.conflict();
    }

    private void changed() {
        if (!closed) listener.run();
    }

    private void onDraftState(DraftState snapshot) {
        sequence = snapshot.sequence();
        changed();
    }

    private void onSaveState() {
        saveStatus = saves.status();
        if (saves.lastProblem() != null) saveProblem = saves.lastProblem();
        changed();
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
    }

    /** Chooses a TXT file and pre-fills the import name from the file name. Does not read yet. */
    public void chooseFile(Path path) {
        if (!canChooseFile()) return;
        this.file = path;
        this.source = null;
        this.previewing = false;
        this.readProblem = null;
        this.imported = false;
        this.chapterTitle = "第一章";
        this.name = defaultName(path);
        changed();
    }

    private static String defaultName(Path path) {
        if (path == null || path.getFileName() == null) return "";
        String fileName = path.getFileName().toString();
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    public void onNameChanged(String value) {
        if (!live() || imported) return;
        String next = value == null ? "" : value;
        if (next.equals(name)) return;
        name = next;
        fieldsEdited();
    }

    public void onChapterTitleChanged(String value) {
        if (!live() || imported) return;
        String next = value == null ? "" : value;
        if (next.equals(chapterTitle)) return;
        chapterTitle = next;
        fieldsEdited();
    }

    public void onSourceNoteChanged(String value) {
        if (!live() || imported) return;
        String next = value == null ? "" : value;
        if (next.equals(sourceNote)) return;
        sourceNote = next;
        fieldsEdited();
    }

    public void onChangeNoteChanged(String value) {
        if (!live() || imported) return;
        String next = value == null ? "" : value;
        if (next.equals(changeNote)) return;
        changeNote = next;
        fieldsEdited();
    }

    private void fieldsEdited() {
        editRevision++;
        formEdited = true;
        saveProblem = null;
        if (previewing) {
            DraftMark mark = drafts.markNewEdit(snapshot());
            sequence = mark.sequence();
            saves.onEdit(mark.sequence());
            saveStatus = saves.status();
        }
        changed();
    }

    /** Starts (or returns the running) background read of the chosen file. */
    public CompletionStage<Result<String>> readSource() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (readDelivery != null) return readDelivery;
        if (file == null) {
            readProblem = EditorResults.problem(Code.INVALID_ARGUMENT, "请选择 TXT 文件", "file");
            saveProblem = readProblem;
            changed();
            return EditorResults.completed(new Result<>(Status.FAILED, null, readProblem));
        }
        if (saving() || saves.hasPendingUnknown() || imported || discarding || previewing) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前不能重新读取原文"));
        }
        long token = readToken.next();
        Path selected = file;
        var answer = new CompletableFuture<Result<String>>();
        readDelivery = answer;
        reading = true;
        readProblem = null;
        CompletionStage<Result<String>> raw;
        try {
            readJob = tasks.submit(session, "读取原文", true,
                    control -> CompletableFuture.completedFuture(Utf8TxtReader.read(selected, control, limits)));
            raw = EditorResults.guard(readJob.completion());
        } catch (RuntimeException failure) {
            raw = EditorResults.completed(EditorResults.failed(Code.INTERNAL, "读取原文未完成，请重试"));
        }
        changed();
        raw.whenComplete((result, error) -> ui.run(() -> {
            if (!live() || !readToken.accepts(token)) {
                answer.complete(EditorResults.failed(Code.CANCELLED));
                return;
            }
            reading = false;
            readJob = null;
            readDelivery = null;
            if (result.status() == Status.OK) {
                source = result.value();
                previewing = true;
                fieldsEdited();
            } else {
                readProblem = result.problem();
                saveProblem = readProblem;
                changed();
            }
            answer.complete(result);
        }));
        return answer;
    }

    /** Chapter title defaults to 第一章 and stays editable in the preview form. */
    public void applySingleChapterMode() {
        if (!live() || imported) return;
        // P0 always keeps a single chapter; this only resets an edited title if asked.
        if (chapterTitle == null || chapterTitle.isBlank()) {
            chapterTitle = "第一章";
            fieldsEdited();
        }
    }

    /** Builds the first-import edit. Raw drafts may have blank fields; formal save validates them. */
    public Result<NovelEdit> buildNovelEdit(Long frozenSequence) {
        if (source == null || !previewing) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "尚未读取原文", "file");
        }
        if (name == null || name.strip().isEmpty()) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "名称不能为空", "name");
        }
        if (chapterTitle == null || chapterTitle.strip().isEmpty()) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "章节标题不能为空", "chapterTitle");
        }
        return EditorResults.ok(snapshot());
    }

    // After an import commits, newer form edits belong to that book and chapter.
    private NovelEdit snapshot() {
        ChapterEdit chapter = new ChapterEdit(chapterDraftId, savedChapterRef, chapterTitle.strip(), source,
                savedRef == null ? new Span(0, source.length()) : null);
        return new NovelEdit(savedRef, name.strip(), savedRef == null ? source : null,
                List.of(chapter), Set.of(), blankToNull(sourceNote), blankToNull(changeNote));
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    /** Confirms the import through the shared SaveCoordinator (SAVE_NOVEL). */
    public CompletionStage<Result<Receipt>> confirmImport() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (imported) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "原文已导入"));
        }
        if (reading || discarding) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "原文读取或清理尚未完成"));
        }
        if (!previewing || source == null) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "尚未读取原文", "file"));
        }
        return saves.save(this);
    }

    public CompletionStage<Result<Receipt>> confirmDuplicate() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (discarding) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        PendingCheck check = saves.pendingCheck();
        if (check == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待确认的同名结果"));
        }
        return saves.confirmCheck(check, this);
    }

    public void cancelCheck() {
        if (!live()) return;
        saves.cancelCheck();
        saveProblem = null;
        saveStatus = saves.status();
        changed();
    }

    public CompletionStage<Result<Lookup>> verifyUnknown() {
        return saves.verifyUnknown(this);
    }

    public CompletionStage<Result<Lookup>> recover(PendingOperation operation) {
        return saves.recover(operation, this);
    }

    /** Cancels a running read and clears the preview without creating formal assets. */
    public CompletionStage<Result<Unit>> cancel() {
        if (!live() || saving() || hasPendingUnknown() || discarding || saves.acknowledging()
                || saves.hasPendingAck()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        if (reading) {
            stopRead();
            changed();
            return EditorResults.completed(EditorResults.ok(Unit.DONE));
        }
        long revision = editRevision;
        discarding = true;
        changed();
        var cleanup = drafts.dirty() ? drafts.discard(new DraftMark(draftId, sequence))
                : EditorResults.completed(EditorResults.ok(Unit.DONE));
        return cleanup.thenApply(result -> {
            if (!live()) return EditorResults.<Unit>failed(Code.SESSION_INVALID);
            discarding = false;
            if (result.status() != Status.OK) {
                saveProblem = result.problem();
            } else if (editRevision != revision) {
                result = EditorResults.failed(Code.STATE_CONFLICT, "原文输入已变化，已保留新输入");
            } else {
                formEdited = false;
                previewing = false;
                source = null;
                file = null;
                name = sourceNote = changeNote = "";
                chapterTitle = "第一章";
                readProblem = saveProblem = null;
                saves.cancelCheck();
                saveStatus = SaveStatus.CLEAN;
            }
            changed();
            return result;
        });
    }

    private void stopRead() {
        readToken.invalidate();
        var job = readJob;
        var answer = readDelivery;
        readJob = null;
        readDelivery = null;
        reading = false;
        if (job != null) {
            try {
                tasks.cancel(session, job.id());
            } catch (RuntimeException unavailable) {
                // The read has no side effects and the generation was invalidated above.
            }
        }
        if (answer != null) answer.complete(EditorResults.failed(Code.CANCELLED));
    }

    // ---------------------------------------------------------------- SaveCoordinator.Target

    @Override public Action action() { return Action.SAVE_NOVEL; }

    @Override
    public Result<Edit> encode(long frozenSequence) {
        Result<NovelEdit> built = buildNovelEdit(frozenSequence);
        if (built.status() != Status.OK) return new Result<>(built.status(), null, built.problem());
        return EditorResults.ok(built.value());
    }

    @Override
    public CompletionStage<Void> onSaveOk(Receipt receipt, SaveAttempt attempt) {
        var bindings = NovelBindings.validate(receipt, attempt);
        Binding root = bindings.root();
        Binding chapter = bindings.chapters().get(chapterDraftId);
        if (!live() || root == null || !draftId.equals(root.local()) || bindings.chapters().size() > 1
                || chapter == null && (savedChapterRef == null || !bindings.chapters().isEmpty())) {
            throw new EditorApplyException(EditorResults.problem(Code.PENDING, "原文或章节绑定不完整，请核对原操作", null));
        }
        savedRef = root.saved();
        if (chapter != null) savedChapterRef = chapter.saved();
        var rebind = sequence > attempt.snapshotSeq()
                ? drafts.rebindAfterSave(attempt.submitted(), snapshot())
                : CompletableFuture.completedFuture(DraftRebase.NONE);
        return rebind.thenAccept(outcome -> {
            if (!live() || outcome == DraftRebase.CONFLICT || outcome == DraftRebase.READ_FAILED) {
                throw new EditorApplyException(drafts.lastProblem());
            }
            lastReceipt = receipt;
            imported = sequence <= attempt.snapshotSeq();
            formEdited = !imported;
            saveProblem = null;
        });
    }

    @Override
    public void onCheck(Problem problem, SaveAttempt attempt) {
        saveProblem = problem;
        changed();
    }

    @Override
    public void onFailed(Problem problem, SaveAttempt attempt) {
        saveProblem = problem;
        changed();
    }

    @Override
    public void onUnknown(SaveAttempt attempt) {
        saveProblem = attempt.problem();
        changed();
    }

    @Override public boolean canRebase(Code code) { return false; }
    @Override public void installRebase(Ref current, long linkRevision) { }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        stopRead();
        saves.close();
        drafts.close();
    }
}

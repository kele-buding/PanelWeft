package org.panelweft.app;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.panelweft.api.DraftMark;
import org.panelweft.api.PendingOperation;
import org.panelweft.generation.page.PageTab;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.ui.Leave;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.WorkspaceTab;

/** Finish saves and collect all confirmations before any tab discards its input. */
final class LeaveChecks {
    private final Executor ui;
    private final BooleanSupplier valid;
    private final Function<WorkspaceTab, CompletionStage<Result<Boolean>>> confirm;
    enum EditorChoice { SAVE, KEEP, DISCARD, CANCEL }

    private final Function<WorkspaceTab, CompletionStage<EditorChoice>> askEditor;
    private final Map<WorkspaceTab, Leave> choices = new IdentityHashMap<>();
    private final Map<PageTab, DraftMark> savePages = new IdentityHashMap<>();
    private final Map<PageTab, DraftMark> keepPages = new IdentityHashMap<>();
    private final Map<EditTab, Long> keep = new IdentityHashMap<>();
    private final Map<EditTab, Long> discard = new IdentityHashMap<>();
    private final Map<EditTab, Long> retired = new IdentityHashMap<>();

    LeaveChecks(Executor ui, BooleanSupplier valid, Function<WorkspaceTab, CompletionStage<Result<Boolean>>> confirm) {
        this(ui, valid, confirm, page -> CompletableFuture.completedFuture(EditorChoice.CANCEL));
    }

    LeaveChecks(Executor ui, BooleanSupplier valid, Function<WorkspaceTab, CompletionStage<Result<Boolean>>> confirm,
                Function<WorkspaceTab, CompletionStage<EditorChoice>> askEditor) {
        this.askEditor = askEditor;
        this.ui = ui;
        this.valid = valid;
        this.confirm = confirm;
    }

    static boolean settled(Result<List<PendingOperation>> pending) {
        return pending.status() == Status.OK
                && pending.value().stream().noneMatch(item -> item.status() == Status.UNKNOWN);
    }

    // A retained draft is intentionally still dirty. A new keystroke or pending operation
    // invalidates this permission, including during the last asynchronous inbox check.
    boolean ready(WorkspaceTab page) {
        if (page instanceof PageTab layout && keepPages.containsKey(layout)) {
            return keepPages.get(layout).equals(layout.leaveMark()) && layout.staged();
        }
        if (page instanceof EditTab editor) {
            if (editor.leaveBlocked()) return false;
            if (keep.containsKey(editor)) return keep.get(editor) == editor.sequence();
        }
        return !page.dirty();
    }

    // A decision alone is reversible. A successful discard retired the draft even if
    // a later editor or final pending-operation check prevented the window from closing.
    boolean discarded(WorkspaceTab page) {
        if (page instanceof PageTab layout) return layout.discarded();
        return page instanceof EditTab editor && retired.containsKey(editor)
                && retired.get(editor) == editor.sequence() && !editor.dirty();
    }

    private CompletionStage<Boolean> choose(PageTab page, DraftMark mark) {
        return askEditor.apply(page).thenApplyAsync(choice -> {
            if (!valid.getAsBoolean() || !mark.equals(page.leaveMark())) return false;
            switch (choice) {
                case CANCEL -> { return false; }
                case SAVE -> {
                    savePages.put(page, mark);
                    choices.put(page, Leave.SAVE);
                }
                case KEEP -> keepPages.put(page, mark);
                case DISCARD -> {
                    page.confirmDiscard(mark);
                    choices.put(page, Leave.DISCARD);
                }
            }
            return true;
        }, ui);
    }

    private CompletionStage<Boolean> choose(EditTab page) {
        long approved = page.sequence();
        return askEditor.apply(page).thenApplyAsync(choice -> {
            if (!valid.getAsBoolean() || approved != page.sequence() || page.leaveBlocked()) return false;
            switch (choice) {
                case CANCEL -> { return false; }
                case SAVE -> choices.put(page, Leave.SAVE);
                case KEEP -> keep.put(page, approved);
                case DISCARD -> discard.put(page, approved);
            }
            return true;
        }, ui);
    }

    CompletionStage<Boolean> prepare(List<WorkspaceTab> pages) {
        CompletionStage<Boolean> ready = CompletableFuture.completedFuture(true);
        for (var page : pages) {
            ready = ready.thenComposeAsync(ok -> {
                if (!ok || !valid.getAsBoolean()) return CompletableFuture.completedFuture(false);
                if (page instanceof PageTab layout && layout.leaveMark() != null) {
                    return choose(layout, layout.leaveMark());
                }
                return page.requestLeave().thenApplyAsync(answer -> {
                    if (!valid.getAsBoolean() || answer.status() != Status.OK || answer.value() == Leave.CANCEL) {
                        return false;
                    }
                    choices.put(page, answer.value());
                    return answer.value() != Leave.CLEAN || !page.dirty();
                }, ui);
            }, ui);
        }
        for (var page : pages) {
            if (!(page instanceof EditTab editor)) continue;
            ready = ready.thenComposeAsync(ok -> ok && valid.getAsBoolean() && choices.get(editor) == Leave.DISCARD
                    ? choose(editor) : CompletableFuture.completedFuture(ok), ui);
        }
        for (var action : List.of(Leave.SAVE, Leave.DISCARD)) {
            for (var page : pages) {
                ready = ready.thenComposeAsync(ok -> {
                    if (!ok || !valid.getAsBoolean()) return CompletableFuture.completedFuture(false);
                    if (action == Leave.SAVE && page instanceof PageTab layout && keepPages.containsKey(layout)) {
                        return layout.keepDraft(keepPages.get(layout)).thenApplyAsync(stored ->
                                valid.getAsBoolean() && stored && ready(layout), ui);
                    }
                    if (choices.get(page) != action) return CompletableFuture.completedFuture(true);
                    if (action == Leave.SAVE && page instanceof PageTab layout && savePages.containsKey(layout)
                            && !savePages.get(layout).equals(layout.leaveMark())) return CompletableFuture.completedFuture(false);
                    if (action == Leave.SAVE) return page.execute(TabAction.SAVE).thenApplyAsync(result ->
                            valid.getAsBoolean() && result.status() == Status.OK && !page.dirty(), ui);
                    if (page instanceof EditTab editor) {
                        if (keep.containsKey(editor)) {
                            if (!ready(editor)) return CompletableFuture.completedFuture(false);
                            return editor.keepDraft().thenApplyAsync(result ->
                                    valid.getAsBoolean() && result.status() == Status.OK && ready(editor), ui);
                        }
                        return CompletableFuture.completedFuture(discard.containsKey(editor)
                                && discard.get(editor) == editor.sequence() && !editor.leaveBlocked());
                    }
                    if (page instanceof PageTab) return CompletableFuture.completedFuture(true);
                    return confirm.apply(page).thenApplyAsync(answer ->
                            valid.getAsBoolean() && answer.status() == Status.OK && answer.value(), ui);
                }, ui);
            }
        }
        for (var page : pages) {
            ready = ready.thenComposeAsync(ok -> {
                if (!ok || !valid.getAsBoolean()) return CompletableFuture.completedFuture(false);
                if (choices.get(page) != Leave.DISCARD || keep.containsKey(page)) return CompletableFuture.completedFuture(true);
                return page.discardConfirmed().thenApplyAsync(result -> {
                    if (result.status() != Status.OK || page.dirty()) return false;
                    if (page instanceof EditTab editor) retired.put(editor, editor.sequence());
                    return valid.getAsBoolean();
                }, ui);
            }, ui);
        }
        // Session shutdown precedes disposal of the FX nodes. Retire untouched sequence-zero
        // drafts while the owning session is still live, after all leave decisions have succeeded.
        for (var page : pages) {
            if (!(page instanceof EditTab editor)) continue;
            ready = ready.thenComposeAsync(ok -> {
                if (!ok || !valid.getAsBoolean() || !ready(editor)) return CompletableFuture.completedFuture(false);
                return editor.cleanupPlaceholder().thenApplyAsync(result ->
                        valid.getAsBoolean() && result.status() == Status.OK && ready(editor), ui);
            }, ui);
        }
        return ready.thenApplyAsync(ok -> ok && valid.getAsBoolean() && pages.stream().allMatch(this::ready), ui)
                .exceptionally(error -> false);
    }
}

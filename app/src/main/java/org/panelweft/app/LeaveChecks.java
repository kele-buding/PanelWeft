package org.panelweft.app;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.ui.Leave;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.WorkspaceTab;

/** Finish saves and collect all confirmations before any tab discards its input. */
final class LeaveChecks {
    private final Executor ui;
    private final BooleanSupplier valid;
    private final Function<WorkspaceTab, CompletionStage<Result<Boolean>>> confirm;
    private final Map<WorkspaceTab, Leave> choices = new IdentityHashMap<>();

    LeaveChecks(Executor ui, BooleanSupplier valid, Function<WorkspaceTab, CompletionStage<Result<Boolean>>> confirm) {
        this.ui = ui;
        this.valid = valid;
        this.confirm = confirm;
    }

    static boolean settled(Result<List<PendingOperation>> pending) {
        return pending.status() == Status.OK
                && pending.value().stream().noneMatch(item -> item.status() == Status.UNKNOWN);
    }

    CompletionStage<Boolean> prepare(List<WorkspaceTab> pages) {
        CompletionStage<Boolean> ready = CompletableFuture.completedFuture(true);
        for (var page : pages) {
            ready = ready.thenComposeAsync(ok -> {
                if (!ok || !valid.getAsBoolean()) return CompletableFuture.completedFuture(false);
                return page.requestLeave().thenApplyAsync(answer -> {
                    if (!valid.getAsBoolean() || answer.status() != Status.OK || answer.value() == Leave.CANCEL) {
                        return false;
                    }
                    choices.put(page, answer.value());
                    return answer.value() != Leave.CLEAN || !page.dirty();
                }, ui);
            }, ui);
        }
        for (var action : List.of(Leave.SAVE, Leave.DISCARD)) {
            for (var page : pages) {
                ready = ready.thenComposeAsync(ok -> {
                    if (!ok || !valid.getAsBoolean()) return CompletableFuture.completedFuture(false);
                    if (choices.get(page) != action) return CompletableFuture.completedFuture(true);
                    if (action == Leave.SAVE) return page.execute(TabAction.SAVE).thenApplyAsync(result ->
                            valid.getAsBoolean() && result.status() == Status.OK && !page.dirty(), ui);
                    return confirm.apply(page).thenApplyAsync(answer ->
                            valid.getAsBoolean() && answer.status() == Status.OK && answer.value(), ui);
                }, ui);
            }
        }
        for (var page : pages) {
            ready = ready.thenComposeAsync(ok -> {
                if (!ok || !valid.getAsBoolean()) return CompletableFuture.completedFuture(false);
                if (choices.get(page) != Leave.DISCARD) return CompletableFuture.completedFuture(true);
                return page.discardConfirmed().thenApplyAsync(result ->
                        valid.getAsBoolean() && result.status() == Status.OK && !page.dirty(), ui);
            }, ui);
        }
        return ready.thenApplyAsync(ok -> ok && valid.getAsBoolean() && pages.stream().noneMatch(WorkspaceTab::dirty), ui)
                .exceptionally(error -> false);
    }
}

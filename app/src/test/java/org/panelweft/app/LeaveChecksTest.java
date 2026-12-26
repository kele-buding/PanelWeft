package org.panelweft.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import javafx.scene.Node;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.ui.*;

import static org.junit.jupiter.api.Assertions.*;

class LeaveChecksTest {
    private final List<String> calls = new ArrayList<>();

    private final class Page implements WorkspaceTab {
        private final Leave choice;
        private boolean dirty = true;
        private final CompletableFuture<Result<Unit>> save = new CompletableFuture<>();
        Page(Leave choice) { this.choice = choice; }
        @Override public Location location() { return StartViews.HOME; }
        @Override public Node content() { throw new UnsupportedOperationException(); }
        @Override public void activate(Location target) {}
        @Override public void deactivate() {}
        @Override public boolean dirty() { return dirty; }
        @Override public Set<TabAction> enabled() { return Set.of(TabAction.SAVE); }
        @Override public CompletionStage<Result<Unit>> execute(TabAction action) {
            assertEquals(TabAction.SAVE, action);
            calls.add("save");
            return save;
        }
        @Override public CompletionStage<Result<Leave>> requestLeave() {
            calls.add("ask");
            return FxWorkbench.success(choice);
        }
        @Override public CompletionStage<Result<Unit>> discardConfirmed() {
            calls.add("discard");
            dirty = false;
            return FxWorkbench.success(Unit.DONE);
        }
        @Override public void close() { fail("prepare must not dispose pages"); }
    }

    private CompletionStage<Boolean> prepare(Page... pages) {
        return new LeaveChecks(Runnable::run, () -> true, ignored -> {
            calls.add("confirm");
            return FxWorkbench.success(true);
        }).prepare(List.of(pages));
    }

    @Test void collectsEveryChoiceAndFinishesSavesBeforeExplicitDiscard() {
        var saving = new Page(Leave.SAVE);
        var allowed = prepare(new Page(Leave.DISCARD), saving);
        assertEquals(List.of("ask", "ask", "save"), calls);
        saving.dirty = false;
        saving.save.complete(new Result<>(Status.OK, Unit.DONE, null));
        assertTrue(allowed.toCompletableFuture().join());
        assertEquals(List.of("ask", "ask", "save", "confirm", "discard"), calls);
    }

    @Test void laterInputOrFailedSaveStopsTheLeaveAndProtectsOtherTabs() {
        for (var result : List.of(new Result<>(Status.OK, Unit.DONE, null), Feedback.<Unit>failed(Code.STATE_CONFLICT))) {
            var saving = new Page(Leave.SAVE);
            var allowed = prepare(saving, new Page(Leave.DISCARD));
            saving.dirty = result.status() == Status.OK;
            saving.save.complete(result);
            assertFalse(allowed.toCompletableFuture().join());
            assertFalse(calls.contains("discard"));
        }
    }

    @Test void cancelAndDirtyCleanNeverProceed() {
        assertFalse(prepare(new Page(Leave.DISCARD), new Page(Leave.CANCEL)).toCompletableFuture().join());
        assertFalse(prepare(new Page(Leave.CLEAN)).toCompletableFuture().join());
        assertFalse(calls.contains("discard"));
    }
}

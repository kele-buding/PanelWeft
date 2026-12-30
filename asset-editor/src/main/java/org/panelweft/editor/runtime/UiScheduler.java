package org.panelweft.editor.runtime;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** Runs callbacks on the UI thread and schedules debounce timers without blocking it. */
public interface UiScheduler {
    void run(Runnable action);

    ScheduledHandle schedule(Runnable action, long delayMillis);

    interface ScheduledHandle {
        void cancel();
    }

    /**
     * Runs the supplier on the UI thread, then delivers its result back on the UI thread.
     * State changes and listeners must only run inside the delivered callbacks, never on the
     * thread that completed the underlying service future.
     */
    default <T> CompletionStage<T> deliver(Supplier<CompletionStage<T>> work) {
        var out = new CompletableFuture<T>();
        run(() -> {
            try {
                CompletionStage<T> stage = work.get();
                if (stage == null) {
                    out.complete(null);
                    return;
                }
                stage.whenComplete((value, error) -> run(() -> {
                    if (error != null) out.completeExceptionally(error);
                    else out.complete(value);
                }));
            } catch (RuntimeException failure) {
                out.completeExceptionally(failure);
            }
        });
        return out;
    }

    /** Test helper: run callbacks inline and execute scheduled work immediately. */
    static UiScheduler direct() {
        return new UiScheduler() {
            @Override public void run(Runnable action) {
                action.run();
            }

            @Override public ScheduledHandle schedule(Runnable action, long delayMillis) {
                action.run();
                return () -> { };
            }
        };
    }
}

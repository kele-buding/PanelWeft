package org.panelweft.editor.runtime;

/** Runs callbacks on the UI thread and schedules debounce timers without blocking it. */
public interface UiScheduler {
    void run(Runnable action);

    ScheduledHandle schedule(Runnable action, long delayMillis);

    interface ScheduledHandle {
        void cancel();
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

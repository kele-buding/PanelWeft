package org.panelweft.editor.support;

import java.util.ArrayList;
import java.util.List;
import org.panelweft.editor.runtime.UiScheduler;

/** Deterministic UI scheduler: callbacks run inline, timers fire only when the test asks. */
public final class ManualUiScheduler implements UiScheduler {
    private final List<Task> tasks = new ArrayList<>();
    private int runCount;

    @Override
    public void run(Runnable action) {
        runCount++;
        action.run();
    }

    @Override
    public ScheduledHandle schedule(Runnable action, long delayMillis) {
        var task = new Task(action, delayMillis);
        tasks.add(task);
        return () -> tasks.remove(task);
    }

    public int runCount() { return runCount; }
    public int pendingScheduled() { return tasks.size(); }
    public long lastDelay() { return tasks.isEmpty() ? -1 : tasks.get(tasks.size() - 1).delay; }

    /** Runs all currently scheduled tasks once (new tasks scheduled during the run stay queued). */
    public int fireAll() {
        var due = List.copyOf(tasks);
        tasks.clear();
        for (Task task : due) task.action.run();
        return due.size();
    }

    public int fireNext() {
        if (tasks.isEmpty()) return 0;
        var task = tasks.remove(0);
        task.action.run();
        return 1;
    }

    public void clear() {
        tasks.clear();
    }

    private record Task(Runnable action, long delay) { }
}

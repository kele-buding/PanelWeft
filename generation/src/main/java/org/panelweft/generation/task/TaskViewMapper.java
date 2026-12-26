package org.panelweft.generation.task;

import java.util.Objects;

import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.store.TaskRecord;

/** Maps the immutable task snapshot to the public redacted TaskView. */
public final class TaskViewMapper {
    private TaskViewMapper() {}

    public static TaskView view(TaskRecord task) {
        Objects.requireNonNull(task, "task");
        return new TaskView(task.taskId(), task.shot(), task.endpoint().mode(),
                task.currentAttemptNo(), task.state(), task.requestedCount(),
                task.availableCount(), task.percent(), task.canQuery(), task.canCancel(),
                task.message());
    }
}

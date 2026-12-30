package org.panelweft.generation.store;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import org.panelweft.api.Endpoint;
import org.panelweft.api.OperationId;
import org.panelweft.api.Parameters;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Ref;
import org.panelweft.api.Support;
import org.panelweft.api.TaskId;
import org.panelweft.generation.api.TaskState;

/** Immutable value read from or written to {@code gen_task}. */
public record TaskRecord(
        TaskId taskId,
        ProjectId projectId,
        OperationId submitOperationId,
        TaskState state,
        UUID planId,
        UUID planStepId,
        Ref shot,
        Ref originalFrame,
        Endpoint endpoint,
        long configRevision,
        String prompt,
        Parameters parameters,
        Integer requestedCount,
        int availableCount,
        Integer percent,
        Support canQuery,
        Support canCancel,
        int currentAttemptNo,
        Instant createdAt,
        Instant confirmedAt,
        Instant updatedAt,
        String message) {

    public TaskRecord {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(submitOperationId, "submitOperationId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(shot, "shot");
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(prompt, "prompt");
        Objects.requireNonNull(parameters, "parameters");
        Objects.requireNonNull(canQuery, "canQuery");
        Objects.requireNonNull(canCancel, "canCancel");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(confirmedAt, "confirmedAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if ((planId == null) != (planStepId == null)) {
            throw new IllegalArgumentException("plan and step must be paired");
        }
        if (configRevision < 0) {
            throw new IllegalArgumentException("invalid config revision");
        }
        if (prompt.isBlank()) {
            throw new IllegalArgumentException("prompt cannot be blank");
        }
        if (requestedCount != null && requestedCount <= 0) {
            throw new IllegalArgumentException("invalid requested count");
        }
        if (availableCount < 0) {
            throw new IllegalArgumentException("invalid available count");
        }
        if (percent != null && (percent < 0 || percent > 100)) {
            throw new IllegalArgumentException("invalid percentage");
        }
        if (currentAttemptNo <= 0) {
            throw new IllegalArgumentException("invalid current attempt");
        }
    }

    @Override
    public String toString() {
        return "TaskRecord[redacted]";
    }
}

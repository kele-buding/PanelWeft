package org.panelweft.generation.store;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import org.panelweft.api.OperationId;
import org.panelweft.api.TaskId;

/** Immutable value of an attempt: transport boundary, remote result and local delivery are separate. */
public record AttemptRecord(
        TaskId taskId,
        int attemptNo,
        Phase phase,
        RemoteOutcome remoteOutcome,
        DeliveryState deliveryState,
        OperationId operationId,
        Instant confirmedAt,
        Instant startedAt,
        Instant finishedAt,
        String externalJobId,
        Integer retryOf,
        String errorCode,
        String message,
        int fetchFailures,
        UUID planId,
        UUID planStepId,
        Long planRevisionSeen,
        OperationId startFeedbackOperationId,
        OperationId readyFeedbackOperationId,
        String feedbackState) {

    public enum Phase {
        PREPARED, PLAN_STARTING, READY_TO_SEND, SENDING, RESPONSE_RECEIVED, DELIVERING, CLOSED
    }

    public enum RemoteOutcome {
        NOT_SENT, ACCEPTED, SUCCEEDED, FAILED, CANCELLED, UNKNOWN
    }

    public enum DeliveryState {
        NOT_STARTED, RETRIEVING, READY, FAILED_RETRYABLE, UNRECOVERABLE
    }

    public AttemptRecord {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(remoteOutcome, "remoteOutcome");
        Objects.requireNonNull(deliveryState, "deliveryState");
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(confirmedAt, "confirmedAt");
        Objects.requireNonNull(feedbackState, "feedbackState");
        if (attemptNo <= 0) {
            throw new IllegalArgumentException("invalid attempt number");
        }
        if (retryOf != null && (retryOf <= 0 || retryOf >= attemptNo)) {
            throw new IllegalArgumentException("invalid retry reference");
        }
        if (fetchFailures < 0) {
            throw new IllegalArgumentException("invalid fetch failure count");
        }
        if ((planId == null) != (planStepId == null)) {
            throw new IllegalArgumentException("plan and step must be paired");
        }
        if ((planId == null) != (planRevisionSeen == null)) {
            throw new IllegalArgumentException("plan revision requires a plan");
        }
        if (finishedAt != null && startedAt != null && finishedAt.isBefore(startedAt)) {
            throw new IllegalArgumentException("finished before started");
        }
    }
}

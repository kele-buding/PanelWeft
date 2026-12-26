package org.panelweft.generation.store;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import org.panelweft.api.Mode;
import org.panelweft.api.TaskId;

/** A provisional send intent; only provider evidence may promote it to an actual call. */
public record SendIntentRecord(
        UUID intentId,
        boolean clientLookup,
        TaskId taskId,
        int attemptNo,
        int callNo,
        Mode mode,
        UUID endpointId,
        String model,
        long configRevision,
        String payloadDigest,
        State state,
        SendEvidence sendEvidence,
        Instant createdAt,
        Instant dispatchStartedAt,
        Instant confirmedAt,
        String errorCode,
        String message) {

    public enum State {
        PREPARED, SENDING, CONFIRMED_NOT_SENT, CONFIRMED_SENT, UNKNOWN
    }

    public enum SendEvidence {
        NOT_STARTED, TRANSPORT_NOT_CALLED, PROVIDER_RESPONSE, PROVIDER_RECORD, UNKNOWN
    }

    public SendIntentRecord {
        Objects.requireNonNull(intentId, "intentId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(endpointId, "endpointId");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(payloadDigest, "payloadDigest");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(sendEvidence, "sendEvidence");
        Objects.requireNonNull(createdAt, "createdAt");
        if (attemptNo <= 0 || callNo <= 0) {
            throw new IllegalArgumentException("invalid attempt or call number");
        }
        if (configRevision < 0) {
            throw new IllegalArgumentException("invalid config revision");
        }
        if (model.isBlank() || payloadDigest.isBlank()) {
            throw new IllegalArgumentException("empty provider snapshot");
        }
    }
}

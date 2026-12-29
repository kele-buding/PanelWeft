package org.panelweft.generation.store;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import org.panelweft.api.Mode;
import org.panelweft.api.TaskId;

/** One actual, evidenced provider request. Missing usage stays null, never zero. */
public record CallRecord(
        UUID callId,
        UUID intentId,
        TaskId taskId,
        int attemptNo,
        int callNo,
        Mode mode,
        UUID endpointId,
        String model,
        SendIntentRecord.SendEvidence sentEvidence,
        AttemptRecord.RemoteOutcome remoteOutcome,
        String providerRequestId,
        Integer httpStatus,
        String errorCode,
        Instant startedAt,
        Instant remoteAckAt,
        Instant endedAt,
        Integer inputTokens,
        Integer outputTokens,
        Integer totalTokens,
        Integer reportedImageCount,
        BigDecimal costAmount,
        String currency,
        String usageSource) {

    public CallRecord {
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(intentId, "intentId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(endpointId, "endpointId");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(sentEvidence, "sentEvidence");
        Objects.requireNonNull(remoteOutcome, "remoteOutcome");
        Objects.requireNonNull(startedAt, "startedAt");
        Objects.requireNonNull(usageSource, "usageSource");
        if (attemptNo <= 0 || callNo <= 0) {
            throw new IllegalArgumentException("invalid attempt or call number");
        }
        if (sentEvidence != SendIntentRecord.SendEvidence.PROVIDER_RESPONSE
                && sentEvidence != SendIntentRecord.SendEvidence.PROVIDER_RECORD) {
            throw new IllegalArgumentException("an actual call needs send evidence");
        }
        if (remoteOutcome == AttemptRecord.RemoteOutcome.NOT_SENT) {
            throw new IllegalArgumentException("a call cannot be NOT_SENT");
        }
        if (httpStatus != null && (httpStatus < 100 || httpStatus > 599)) {
            throw new IllegalArgumentException("invalid HTTP status");
        }
        if ((inputTokens != null && inputTokens < 0)
                || (outputTokens != null && outputTokens < 0)
                || (totalTokens != null && totalTokens < 0)
                || (reportedImageCount != null && reportedImageCount < 0)) {
            throw new IllegalArgumentException("negative usage");
        }
        if (costAmount != null && costAmount.signum() < 0) {
            throw new IllegalArgumentException("negative cost");
        }
        if (costAmount != null && (currency == null || currency.isBlank())) {
            throw new IllegalArgumentException("cost requires currency");
        }
        if (endedAt != null && endedAt.isBefore(startedAt)) {
            throw new IllegalArgumentException("ended before started");
        }
    }
}

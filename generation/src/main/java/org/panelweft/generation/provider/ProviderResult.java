package org.panelweft.generation.provider;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.SendIntentRecord;

/** A provider's direct response/evaluation, never an inferred local success. */
public record ProviderResult(
        SendIntentRecord.SendEvidence sendEvidence,
        AttemptRecord.RemoteOutcome remoteOutcome,
        List<RawImage> images,
        String providerRequestId,
        String externalJobId,
        Integer httpStatus,
        String errorCode,
        String message,
        Integer inputTokens,
        Integer outputTokens,
        Integer totalTokens,
        Integer reportedImageCount,
        BigDecimal costAmount,
        String currency,
        String usageSource,
        List<RemoteImage> remoteImages) {

    /** Compatibility constructor for providers that return bytes directly. */
    public ProviderResult(SendIntentRecord.SendEvidence sendEvidence,
                          AttemptRecord.RemoteOutcome remoteOutcome, List<RawImage> images,
                          String providerRequestId, String externalJobId, Integer httpStatus,
                          String errorCode, String message, Integer inputTokens,
                          Integer outputTokens, Integer totalTokens, Integer reportedImageCount,
                          BigDecimal costAmount, String currency, String usageSource) {
        this(sendEvidence, remoteOutcome, images, providerRequestId, externalJobId, httpStatus,
                errorCode, message, inputTokens, outputTokens, totalTokens, reportedImageCount,
                costAmount, currency, usageSource, List.of());
    }

    public ProviderResult {
        Objects.requireNonNull(sendEvidence, "sendEvidence");
        Objects.requireNonNull(remoteOutcome, "remoteOutcome");
        images = List.copyOf(images);
        remoteImages = List.copyOf(remoteImages);
        Objects.requireNonNull(usageSource, "usageSource");
        if (remoteOutcome == AttemptRecord.RemoteOutcome.NOT_SENT) {
            throw new IllegalArgumentException("provider result cannot be NOT_SENT");
        }
        if (sendEvidence != SendIntentRecord.SendEvidence.PROVIDER_RESPONSE
                && sendEvidence != SendIntentRecord.SendEvidence.PROVIDER_RECORD) {
            throw new IllegalArgumentException("provider result needs response evidence");
        }
        if (httpStatus != null && (httpStatus < 100 || httpStatus > 599)) {
            throw new IllegalArgumentException("invalid HTTP status");
        }
        if (inputTokens != null && inputTokens < 0 || outputTokens != null && outputTokens < 0
                || totalTokens != null && totalTokens < 0
                || reportedImageCount != null && reportedImageCount < 0) {
            throw new IllegalArgumentException("negative usage");
        }
        if (costAmount != null && (costAmount.signum() < 0
                || currency == null || currency.isBlank())) {
            throw new IllegalArgumentException("invalid cost");
        }
    }

    @Override
    public String toString() {
        return "ProviderResult[redacted]";
    }
}

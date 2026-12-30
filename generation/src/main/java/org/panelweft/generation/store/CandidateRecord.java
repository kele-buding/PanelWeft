package org.panelweft.generation.store;

import java.time.Instant;
import java.util.Objects;

import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.CandidateId;
import org.panelweft.api.Media;
import org.panelweft.api.OperationId;
import org.panelweft.api.PreparationId;
import org.panelweft.api.ResourceId;
import org.panelweft.api.TaskId;
import org.panelweft.api.VersionId;

/** Persistent candidate state; only Core prepare/retain/adopt may make it reviewable or formal. */
public record CandidateRecord(
        CandidateId candidateId,
        TaskId taskId,
        int attemptNo,
        int ordinal,
        State state,
        String externalItemId,
        String tempRef,
        String downloadedSha256,
        Long byteSize,
        int fetchAttemptCount,
        String lastFetchError,
        Media media,
        Integer width,
        Integer height,
        Access access,
        ResourceId resourceId,
        PreparationId preparationId,
        long revision,
        OperationId retainOperationId,
        OperationId adoptOperationId,
        AssetId adoptedAssetId,
        VersionId adoptedVersionId,
        OperationId cleanupOperationId,
        Instant createdAt,
        Instant retainedAt,
        Instant adoptedAt,
        Instant cleanedAt,
        String message) {

    public enum State {
        EXPECTED, DOWNLOADING, TEMP_READY, PREPARING, RETAIN_PENDING, AVAILABLE,
        UNREADABLE, RETAIN_FAILED, ADOPTED, CLEANED, REJECTED
    }

    public CandidateRecord {
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "createdAt");
        if (attemptNo <= 0 || ordinal <= 0) {
            throw new IllegalArgumentException("invalid attempt or ordinal");
        }
        if (fetchAttemptCount < 0 || byteSize != null && byteSize < 0 || revision < 0) {
            throw new IllegalArgumentException("invalid candidate counters");
        }
        if ((width == null) != (height == null)) {
            throw new IllegalArgumentException("width and height must be paired");
        }
        if ((adoptedAssetId == null) != (adoptedVersionId == null)) {
            throw new IllegalArgumentException("adopted asset and version must be paired");
        }
        if (width != null && (width <= 0 || height <= 0)) {
            throw new IllegalArgumentException("invalid image dimensions");
        }
    }
}

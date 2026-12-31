package org.panelweft.generation.store;

import java.time.Instant;
import java.util.Objects;

import org.panelweft.api.CandidateId;
import org.panelweft.api.Media;

/** A provider-returned image reference persisted before any download is attempted. */
public record RemoteImageRecord(
        CandidateId candidateId,
        String sourceUrl,
        Media media,
        int fetchAttemptCount,
        String lastFetchError,
        Instant createdAt,
        Instant fetchedAt,
        String fetchClaim) {

    public RemoteImageRecord {
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(sourceUrl, "sourceUrl");
        Objects.requireNonNull(media, "media");
        Objects.requireNonNull(createdAt, "createdAt");
        if (sourceUrl.isBlank() || fetchAttemptCount < 0) {
            throw new IllegalArgumentException("invalid remote image reference");
        }
    }

    @Override
    public String toString() {
        return "RemoteImageRecord[redacted]";
    }
}

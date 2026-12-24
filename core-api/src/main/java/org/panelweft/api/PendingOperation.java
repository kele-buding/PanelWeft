package org.panelweft.api;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record PendingOperation(OpKey key, DraftMark submitted, AssetId asset, UUID batch,
                               ResourceId resource, CandidateId candidate, UUID subject,
                               Path directory, Status status, Instant recorded) {
    public PendingOperation {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(recorded, "recorded");
        if ((key.action() == Action.CREATE_PROJECT) != (directory != null)) {
            throw new IllegalArgumentException("only project creation has an initialization directory");
        }
        if (key.action() == Action.IMPORT_IMAGE && (batch == null || resource == null)) {
            throw new IllegalArgumentException("missing import identity");
        }
        if ((key.action() == Action.ADOPT
                || key.action() == Action.RETAIN
                || key.action() == Action.CLEAN)
                && candidate == null) {
            throw new IllegalArgumentException("missing candidate identity");
        }
        if (key.action() == Action.ADOPT && subject == null) {
            throw new IllegalArgumentException("missing adoption task");
        }
    }

    @Override
    public String toString() {
        return "PendingOperation[redacted]";
    }
}

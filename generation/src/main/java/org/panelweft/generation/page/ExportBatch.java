package org.panelweft.generation.page;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.panelweft.api.Problem;
import org.panelweft.api.Result;
import org.panelweft.api.Unit;

/** Per-file export result. Overall failure is separate from per-file states. */
public record ExportBatch(List<FileOutcome> files, Problem failure, boolean leaseReleased,
                          List<CleanupFailure> cleanupFailures) {
    public ExportBatch {
        files = List.copyOf(files);
        cleanupFailures = List.copyOf(cleanupFailures);
    }

    /** A null stamp identifies releaseExport. A non-null stamp identifies a failed abandon. */
    public record CleanupFailure(UUID stamp, Result<Unit> result) {
        public CleanupFailure {
            Objects.requireNonNull(result.problem(), "problem");
        }

        public Problem problem() {
            return result.problem();
        }
    }

    public enum FileState { PUBLISHED, FAILED, NOT_PUBLISHED, UNKNOWN }

    public record FileOutcome(int pageNumber, Path path, FileState state, Problem problem) {
        public FileOutcome {
            if (pageNumber <= 0) throw new IllegalArgumentException("invalid page number");
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(state, "state");
            if (state == FileState.PUBLISHED && problem != null) {
                throw new IllegalArgumentException("published file cannot carry a problem");
            }
        }
    }

    public boolean allPublished() {
        return failure == null && cleanupFailures.isEmpty() && leaseReleased && files.stream()
                .allMatch(file -> file.state() == FileState.PUBLISHED);
    }

    public List<FileOutcome> published() {
        return files.stream().filter(file -> file.state() == FileState.PUBLISHED).toList();
    }
}

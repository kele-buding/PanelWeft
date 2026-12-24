package org.panelweft.api;

import java.util.Objects;

public record Result<T>(Status status, T value, Problem problem) {
    public Result {
        Objects.requireNonNull(status, "status");
        if (status == Status.OK) {
            if (value == null || problem != null) {
                throw new IllegalArgumentException("OK requires a value and no problem");
            }
        } else {
            if (value != null || problem == null) {
                throw new IllegalArgumentException("non-OK results require a problem and no value");
            }
            Status expected = switch (problem.code()) {
                case DUPLICATE_NAME, VERSION_CONFLICT, STRUCTURE_CONFLICT -> Status.CHECK;
                case PENDING -> Status.UNKNOWN;
                case SESSION_INVALID, FORBIDDEN, INVALID_ARGUMENT, STALE_QUERY,
                     ASSET_MISSING, VERSION_MISSING, RESOURCE_UNREADABLE, RESOURCE_BUSY,
                     ILLEGAL_REFERENCE, REFERENCE_CYCLE, WAIT_CYCLE, OPERATION_MISMATCH,
                     CREDENTIAL_UNAVAILABLE, PROVIDER_UNAVAILABLE, PERSISTENCE_ERROR,
                     CANCELLED, STATE_CONFLICT, INTERNAL -> Status.FAILED;
            };
            if (status != expected) {
                throw new IllegalArgumentException(problem.code() + " requires " + expected);
            }
        }
    }
}

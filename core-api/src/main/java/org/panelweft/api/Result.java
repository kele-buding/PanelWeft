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
            if ((status == Status.UNKNOWN) != (problem.code() == Code.PENDING)) {
                throw new IllegalArgumentException("UNKNOWN and PENDING must be paired");
            }
        }
    }
}

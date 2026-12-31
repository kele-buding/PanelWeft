package org.panelweft.generation.page;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.panelweft.api.Code;
import org.panelweft.api.Problem;
import org.panelweft.api.Result;
import org.panelweft.api.Status;

/** Result factory for B's page editing services. */
final class PageResults {
    private PageResults() {}

    static <T> Result<T> ok(T value) {
        return new Result<>(Status.OK, Objects.requireNonNull(value, "value"), null);
    }

    static <T> Result<T> failed(Code code, String message) {
        return new Result<>(Status.FAILED, null, new Problem(code, message, null,
                UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }

    static <T> Result<T> copyFailure(Result<?> source) {
        if (source.status() == Status.OK) {
            throw new IllegalArgumentException("not a failure");
        }
        return new Result<>(source.status(), null, source.problem());
    }

    static <T> Result<T> unknown(String message) {
        return new Result<>(Status.UNKNOWN, null, new Problem(Code.PENDING, message, null,
                UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }
}

package org.panelweft.generation.task;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

import org.panelweft.api.Code;
import org.panelweft.api.Problem;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.persistence.StorageException;

/** Task results. Delivery uses the same storage failure classification as task acceptance. */
public final class TaskResults {
    private TaskResults() {}

    static <T> Result<T> ok(T value) {
        return new Result<>(Status.OK, Objects.requireNonNull(value, "value"), null);
    }

    static <T> Result<T> failed(Code code, String message) {
        return failed(code, message, null);
    }

    static <T> Result<T> failed(Code code, String message, String location) {
        return new Result<>(Status.FAILED, null, new Problem(code, message, location,
                UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }

    static <T> Result<T> unknown(String message) {
        return new Result<>(Status.UNKNOWN, null, new Problem(Code.PENDING, message, null,
                UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }

    static <T> Result<T> copyFailure(Result<?> failed) {
        if (failed.status() == Status.OK) {
            throw new IllegalArgumentException("cannot copy a successful result as a failure");
        }
        return new Result<>(failed.status(), null, failed.problem());
    }

    public static <T> Result<T> storageFailure(Throwable failure) {
        Throwable cause = failure;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException)
                && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof StorageException storage) {
            return switch (storage.reason()) {
                case SESSION_INVALID -> failed(Code.SESSION_INVALID, "当前项目会话已失效");
                case FORBIDDEN -> failed(Code.FORBIDDEN, "项目存储拒绝访问");
                case BUSY -> failed(Code.RESOURCE_BUSY, "项目正在执行其他写入");
                case COMMIT_UNKNOWN -> unknown("写入结果不明，请以原确认号核对");
                case PERSISTENCE_ERROR, INVALID_PROJECT ->
                        failed(Code.PERSISTENCE_ERROR, "项目存储不可用或记录不一致");
            };
        }
        return failed(Code.PERSISTENCE_ERROR, "项目存储不可用");
    }
}

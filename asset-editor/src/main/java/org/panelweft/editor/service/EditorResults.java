package org.panelweft.editor.service;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.Code;
import org.panelweft.api.Problem;
import org.panelweft.api.Result;
import org.panelweft.api.Status;

/** Local (pre-Core) results and defensive wrappers for broken service stages. */
public final class EditorResults {
    private EditorResults() { }

    public static <T> Result<T> ok(T value) {
        return new Result<>(Status.OK, value, null);
    }

    public static <T> Result<T> failed(Code code, String message) {
        return failed(code, message, null);
    }

    public static <T> Result<T> failed(Code code, String message, String location) {
        Status status = switch (code) {
            case PENDING -> Status.UNKNOWN;
            case DUPLICATE_NAME, VERSION_CONFLICT, STRUCTURE_CONFLICT -> Status.CHECK;
            default -> Status.FAILED;
        };
        return new Result<>(status, null, problem(code, message, location));
    }

    public static <T> Result<T> failed(Code code) {
        return failed(code, code.name());
    }

    public static Problem problem(Code code, String message, String location) {
        return new Problem(code, message == null ? code.name() : message, location, UUID.randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null);
    }

    public static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }

    public static <T> CompletionStage<Result<T>> completedFailure(Code code) {
        return completed(failed(code));
    }

    /** Keeps an unexpected stage failure as a safe local Result instead of leaking exception text. */
    public static <T> CompletionStage<Result<T>> guard(CompletionStage<Result<T>> stage) {
        if (stage == null) return completedFailure(Code.INTERNAL);
        return stage.handle((result, error) ->
                error != null || result == null ? EditorResults.<T>failed(Code.PERSISTENCE_ERROR) : result);
    }

    /**
     * A dispatched write whose future fails exceptionally is not a definitive failure:
     * the command may have committed. Keep the original key and report UNKNOWN so callers
     * verify through receipt()/creation()/current() before allowing a new operation.
     */
    public static <T> CompletionStage<Result<T>> guardWrite(CompletionStage<Result<T>> stage) {
        if (stage == null) {
            return completed(new Result<>(Status.UNKNOWN, null,
                    problem(Code.PENDING, "写入结果待核对", null)));
        }
        return stage.handle((result, error) -> error != null || result == null
                ? new Result<T>(Status.UNKNOWN, null, problem(Code.PENDING, "写入结果待核对", null))
                : result);
    }
}

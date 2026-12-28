package org.panelweft.core;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import org.panelweft.api.*;
import org.panelweft.persistence.StorageException;

/** Only stable, non-sensitive failure information crosses the service boundary. */
public final class Results {
    private Results() {}

    public static <T> Result<T> ok(T value) {
        return new Result<>(Status.OK, value, null);
    }

    public static <T> Result<T> fail(Code code) {
        return fail(code, UUID.randomUUID());
    }

    public static <T> Result<T> fail(Code code, UUID diagnostic) {
        var status = switch (code) {
            case PENDING -> Status.UNKNOWN;
            case DUPLICATE_NAME, VERSION_CONFLICT, STRUCTURE_CONFLICT -> Status.CHECK;
            default -> Status.FAILED;
        };
        var message = switch (code) {
            case SESSION_INVALID -> "项目会话已失效";
            case FORBIDDEN -> "没有访问权限";
            case INVALID_ARGUMENT -> "请核对输入和项目标识";
            case RESOURCE_BUSY -> "项目或资源正在使用";
            case STATE_CONFLICT -> "当前状态不允许此操作";
            case OPERATION_MISMATCH -> "请求与原操作不一致";
            case PENDING -> "结果待核对，请保留原操作号";
            case STALE_QUERY -> "数据已变化，请重新查询";
            case ASSET_MISSING -> "找不到资产";
            case VERSION_MISSING -> "找不到指定版本";
            case PERSISTENCE_ERROR -> "无法读写或核实项目数据";
            default -> "操作未完成";
        };
        return new Result<>(status, null, new Problem(code, message, null, diagnostic,
                List.of(), List.of(), List.of(), List.of(), null));
    }

    public static <T> Result<T> storageFailure(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        if (error instanceof StorageException storage) {
            return fail(switch (storage.reason()) {
                case SESSION_INVALID -> Code.SESSION_INVALID;
                case BUSY -> Code.RESOURCE_BUSY;
                case FORBIDDEN -> Code.FORBIDDEN;
                case COMMIT_UNKNOWN -> Code.PENDING;
                default -> Code.PERSISTENCE_ERROR;
            });
        }
        return fail(Code.PERSISTENCE_ERROR);
    }
}

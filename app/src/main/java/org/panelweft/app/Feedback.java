package org.panelweft.app;

import java.util.List;
import java.util.UUID;
import org.panelweft.api.Code;
import org.panelweft.api.Problem;
import org.panelweft.api.Result;
import org.panelweft.api.Status;

/** Never interpolate exception text, Problem.message/location or service payloads. */
final class Feedback {
    private Feedback() {}

    static String describe(Code code) {
        return switch (code) {
            case SESSION_INVALID -> "项目会话已失效，请重新打开项目";
            case FORBIDDEN -> "权限不足，请检查目录权限";
            case INVALID_ARGUMENT -> "请检查输入内容";
            case STALE_QUERY -> "列表已更新，请重新查询";
            case DUPLICATE_NAME -> "已有同名资产，请核对后确认";
            case ASSET_MISSING, VERSION_MISSING -> "找不到指定资产或版本，请刷新";
            case RESOURCE_UNREADABLE -> "资源不可读，请检查原件";
            case RESOURCE_BUSY -> "资源正被占用，请稍后重试";
            case VERSION_CONFLICT, STRUCTURE_CONFLICT -> "内容已变更，请核对差异";
            case ILLEGAL_REFERENCE, REFERENCE_CYCLE, WAIT_CYCLE -> "请检查引用与依赖关系";
            case OPERATION_MISMATCH -> "操作号与原请求不匹配，请核对原操作";
            case PENDING -> "操作结果待核对，请勿重复提交";
            case CREDENTIAL_UNAVAILABLE, PROVIDER_UNAVAILABLE -> "服务暂不可用，请检查配置";
            case PERSISTENCE_ERROR -> "存储操作失败，请检查项目目录";
            case CANCELLED -> "操作已取消";
            case STATE_CONFLICT -> "当前状态不允许此操作";
            case INTERNAL -> "操作未完成，请保留输入并核对结果";
        };
    }

    static <T> Result<T> failed(Code code) {
        var problem = new Problem(code, describe(code), null, UUID.randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null);
        return new Result<>(Status.FAILED, null, problem);
    }
}

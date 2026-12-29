package org.panelweft.app;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import org.panelweft.api.*;

/** Check the original creation key only. Reading a result and acknowledging its display are separate actions. */
record CreationCheck(OpKey key, Status seen, String message) {
    static CompletionStage<Optional<List<PendingOperation>>> pending(ProjectService projects) {
        return read(() -> projects.pending(Optional.empty()));
    }

    static CompletionStage<CreationCheck> lookup(ProjectService projects, OpKey key) {
        return read(() -> projects.creation(key)).thenApply(result -> {
            if (result.isEmpty() || !result.get().key().equals(key)) {
                return new CreationCheck(key, null, "无法读取创建结果，请检查原文件夹后重试。");
            }
            var outcome = result.get().outcome();
            return switch (outcome.status()) {
                case OK -> new CreationCheck(key, Status.OK, "项目已创建，可以打开项目。");
                case FAILED -> new CreationCheck(key, Status.FAILED, "项目未创建。" + switch (outcome.problem().code()) {
                    case FORBIDDEN -> "请检查保存位置的访问权限。";
                    case RESOURCE_BUSY -> "请关闭占用该文件夹的程序。";
                    case INVALID_ARGUMENT -> "请检查项目名称和保存位置。";
                    default -> "请检查保存位置后重新创建。";
                });
                case CHECK, UNKNOWN -> new CreationCheck(key, null, "结果仍未确定，请稍后再检查，勿重复创建。");
            };
        });
    }

    boolean confirmedResult() { return seen == Status.OK || seen == Status.FAILED; }

    CompletionStage<Boolean> acknowledge(ProjectService projects) {
        if (!confirmedResult()) return CompletableFuture.completedFuture(false);
        return read(() -> projects.acknowledge(Optional.empty(), key, seen)).thenApply(Optional::isPresent);
    }

    /** An unavailable read must not become a successful empty inbox or a failed creation. */
    private static <T> CompletionStage<Optional<T>> read(Supplier<CompletionStage<Result<T>>> request) {
        try {
            return request.get().handle((reply, error) -> error == null && reply != null && reply.status() == Status.OK
                    ? Optional.of(reply.value()) : Optional.empty());
        } catch (RuntimeException unavailable) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
    }
}

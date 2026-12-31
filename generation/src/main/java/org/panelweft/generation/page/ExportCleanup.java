package org.panelweft.generation.page;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

import org.panelweft.api.Code;
import org.panelweft.api.OutputTarget;
import org.panelweft.api.PlatformService;
import org.panelweft.api.Problem;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;

/** All grants are attempted, even if a prior release fails. Report both the primary and cleanup errors. */
record ExportCleanup(boolean leaseReleased, List<ExportBatch.CleanupFailure> failures) {
    static CompletionStage<ExportCleanup> finish(Session session, ResourceService resources,
                                                   UUID lease, PlatformService platform,
                                                   List<OutputTarget> unused) {
        var errors = new ArrayList<ExportBatch.CleanupFailure>();
        CompletionStage<Void> stage = CompletableFuture.completedFuture(null);
        for (var target : unused) {
            stage = stage.thenCompose(ignored -> call(() -> platform.abandon(session, target),
                    PageResults.failed(Code.PERSISTENCE_ERROR, "临时导出占用释放失败"))
                    .thenAccept(result -> {
                        if (result.status() != Status.OK) {
                            errors.add(new ExportBatch.CleanupFailure(target.stamp(), result));
                        }
                    }));
        }
        return stage.thenCompose(ignored -> release(resources, session, lease, errors));
    }

    static CompletionStage<ExportCleanup> release(ResourceService resources, Session session, UUID lease) {
        return release(resources, session, lease, new ArrayList<>());
    }

    private static CompletionStage<ExportCleanup> release(ResourceService resources, Session session,
                                                            UUID lease, List<ExportBatch.CleanupFailure> errors) {
        return call(() -> resources.releaseExport(session, lease),
                PageResults.failed(Code.PERSISTENCE_ERROR, "导出占用释放失败")).thenApply(released -> {
            if (released.status() != Status.OK) {
                errors.add(new ExportBatch.CleanupFailure(null, released));
            }
            return new ExportCleanup(released.status() == Status.OK, List.copyOf(errors));
        });
    }

    <T> void deliver(CompletableFuture<Result<T>> reply, Result<T> primary) {
        if (!reply.complete(combine(primary))) {
            failures.forEach(error -> reportUndelivered(error.problem()));
        }
    }

    static CompletionStage<Result<Unit>> delivery(CompletionStage<ExportCleanup> cleanup) {
        var reply = new CompletableFuture<Result<Unit>>();
        cleanup.thenAccept(cleaned -> cleaned.deliver(reply, PageResults.ok(Unit.DONE)));
        return reply;
    }

    /** Treat a missing reply as an error too. Only the publishing caller may classify it as UNKNOWN. */
    static <T> CompletionStage<Result<T>> call(Supplier<CompletionStage<Result<T>>> operation,
                                                Result<T> fallback) {
        try {
            return operation.get().handle((result, error) ->
                    error == null && result != null ? result : fallback);
        } catch (RuntimeException failure) {
            return CompletableFuture.completedFuture(fallback);
        }
    }

    private <T> Result<T> combine(Result<T> primary) {
        if (failures.isEmpty()) return primary;
        var problem = combine(primary.problem());
        Status status = primary.status() == Status.OK
                ? failures.getFirst().result().status() : primary.status();
        return new Result<>(status, null, problem);
    }

    Problem combine(Problem primary) {
        if (failures.isEmpty()) return primary;
        var first = primary == null ? failures.getFirst().problem() : primary;
        var message = new StringBuilder(primary == null ? "" : primary.message() + "。");
        message.append("导出清理未完成");
        for (var failure : failures) {
            message.append(failure.stamp() == null ? "，原件占用" : "，临时文件")
                    .append("未释放（").append(failure.problem().message()).append("）");
        }
        return new Problem(first.code(), message.toString(), first.location(), first.diagnostic(),
                first.matches(), first.differences(), first.cycle(), first.waiting(), first.evidence());
    }

    /** A closed window has no recipient. Preserve a diagnostic without exposing paths or image data. */
    static void reportUndelivered(Problem problem) {
        if (problem != null && problem.code() != Code.CANCELLED) {
            System.getLogger(ExportCleanup.class.getName()).log(System.Logger.Level.WARNING,
                    "导出结果未送达 {0} {1}", problem.code(), problem.diagnostic());
        }
    }
}

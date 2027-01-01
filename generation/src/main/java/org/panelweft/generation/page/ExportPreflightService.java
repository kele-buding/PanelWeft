package org.panelweft.generation.page;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;

import org.panelweft.api.Access;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Code;
import org.panelweft.api.ExportPage;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.ImageHandle;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.PageRange;
import org.panelweft.api.Position;
import org.panelweft.api.Problem;
import org.panelweft.api.Query;
import org.panelweft.api.ReadImage;
import org.panelweft.api.ReadUse;
import org.panelweft.api.ResourceId;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;

/**
 * Two-phase export preflight: preview (freeze/check/release) and confirm (freeze again, compare
 * the fingerprint, verify the sample consent, verify readable originals). The confirmation holds
 * its new export lease; the rendering phase must release it when finished.
 */
public final class ExportPreflightService {
    private final AssetQueryService queries;
    private final ResourceService resources;

    public ExportPreflightService(AssetQueryService queries, ResourceService resources) {
        this.queries = Objects.requireNonNull(queries, "queries");
        this.resources = Objects.requireNonNull(resources, "resources");
    }

    public CompletionStage<Result<ExportFingerprint>> preview(Session session,
                                                              PageRange requested) {
        return preflight(session, normalize(requested), null, false,
                (snapshot, fingerprint) -> fingerprint);
    }

    public CompletionStage<Result<ExportConfirmation>> confirm(
            Session session, PageRange requested, ExportFingerprint previous,
            boolean sampleConfirmed) {
        Objects.requireNonNull(previous, "previous");
        PageRange range = normalize(requested);
        if (!range.equals(previous.range())) {
            return completed(PageResults.failed(Code.INVALID_ARGUMENT,
                    "确认范围与预览范围不一致，请重新预览"));
        }
        return preflight(session, range, previous, sampleConfirmed,
                (snapshot, fingerprint) -> new ExportConfirmation(snapshot, fingerprint, sampleConfirmed));
    }

    /** The reply may be cancelled. The private chain must still close handles and return the lease. */
    private <T> CompletionStage<Result<T>> preflight(
            Session session, PageRange range, ExportFingerprint previous, boolean sampleConfirmed,
            BiFunction<ExportSnapshot, ExportFingerprint, T> deliver) {
        Objects.requireNonNull(session, "session");
        var reply = new CompletableFuture<Result<T>>();
        ExportCleanup.call(() -> queries.freezeExport(new Query(session, UUID.randomUUID()), range),
                PageResults.failed(Code.PERSISTENCE_ERROR, "导出冻结失败")).thenAccept(frozen -> {
            if (frozen.status() != Status.OK) {
                reply.complete(PageResults.copyFailure(frozen));
                return;
            }
            ExportSnapshot snapshot = frozen.value();
            if (!session.equals(snapshot.session())) {
                reply.complete(PageResults.failed(Code.SESSION_INVALID, "导出快照不属于当前会话"));
                return;
            }
            // An accepted confirmation is the only way to transfer the lease to the caller.
            completed(snapshot).thenCompose(value -> check(session, range, value, previous,
                            sampleConfirmed, reply))
                    .thenApply(checked -> checked.status() == Status.OK
                            ? PageResults.ok(deliver.apply(snapshot, checked.value()))
                            : PageResults.<T>copyFailure(checked))
                    .exceptionally(error -> PageResults.failed(Code.PERSISTENCE_ERROR, "导出原件预检异常"))
                    .thenAccept(result -> {
                        if (previous != null && result.status() == Status.OK && reply.complete(result)) {
                            return;
                        }
                        ExportCleanup.release(resources, session, snapshot.lease())
                                .thenAccept(cleanup -> cleanup.deliver(reply, result));
                    });
        });
        return reply;
    }

    private CompletionStage<Result<ExportFingerprint>> check(
            Session session, PageRange range, ExportSnapshot snapshot, ExportFingerprint previous,
            boolean sampleConfirmed, CompletableFuture<?> reply) {
        Result<ExportFingerprint> checked = checkSnapshot(range, snapshot);
        if (checked.status() != Status.OK) return completed(checked);
        if (previous != null && !checked.value().equals(previous)) {
            return completed(new Result<>(Status.CHECK, null, new Problem(Code.VERSION_CONFLICT,
                    "导出快照自预览后发生变化，请重新预览并确认", null,
                    UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null)));
        }
        if (previous != null && snapshot.sampleRequired() && !sampleConfirmed) {
            return completed(PageResults.failed(Code.STATE_CONFLICT,
                    "本次导出需要样稿，必须单独确认这是样稿"));
        }
        return verifyImages(session, snapshot, reply).thenApply(verified ->
                verified.status() == Status.OK ? checked : PageResults.copyFailure(verified));
    }

    /** Release an unused confirmation. Inspection consumes it even if no target can be authorized. */
    public CompletionStage<Result<Unit>> releaseConfirmation(Session session,
                                                              ExportConfirmation confirmation) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(confirmation, "confirmation");
        if (!session.equals(confirmation.snapshot().session())) {
            return completed(PageResults.failed(Code.SESSION_INVALID, "导出确认不属于当前会话"));
        }
        if (!confirmation.take()) {
            return completed(PageResults.failed(Code.STATE_CONFLICT, "导出确认已使用"));
        }
        return ExportCleanup.delivery(ExportCleanup.release(resources, session, confirmation.snapshot().lease()));
    }

    private Result<ExportFingerprint> checkSnapshot(PageRange range, ExportSnapshot snapshot) {
        List<ExportPage> pages = snapshot.pages();
        if (pages.isEmpty()) {
            return PageResults.failed(Code.STATE_CONFLICT, "导出范围没有页面");
        }
        if (range.first() != null) {
            if (pages.size() != range.last() - range.first() + 1) {
                return PageResults.failed(Code.STATE_CONFLICT,
                        "导出快照页数不符合请求的范围");
            }
        }
        int expectedNumber = range.first() == null ? pages.getFirst().number() : range.first();
        for (int index = 0; index < pages.size(); index++) {
            ExportPage page = pages.get(index);
            int expected = expectedNumber + index;
            if (page.number() != expected
                    || range.last() != null && index == pages.size() - 1
                    && page.number() != range.last()) {
                return PageResults.failed(Code.STATE_CONFLICT,
                        "导出快照页码不连续或不符范围");
            }
            try {
                PageLayoutModel.requireDraft(page.layout());
            } catch (IllegalArgumentException invalid) {
                return PageResults.failed(Code.INVALID_ARGUMENT,
                        "第" + page.number() + "页布局无效");
            }
            if (page.layout().slots().size() != page.originals().size()) {
                return PageResults.failed(Code.RESOURCE_UNREADABLE,
                        "第" + page.number() + "页原件数与槽位数不一致，无法确定缺图位置");
            }
            for (int slot = 0; slot < page.layout().slots().size(); slot++) {
                if (page.layout().slots().get(slot).frame() == null) {
                    return PageResults.failed(Code.RESOURCE_UNREADABLE,
                            "第" + page.number() + "页"
                                    + positionName(page.layout().slots().get(slot).position())
                                    + "为空槽位，已阻止整批导出");
                }
            }
        }
        try {
            return PageResults.ok(ExportFingerprint.of(range, snapshot));
        } catch (RuntimeException invalid) {
            return PageResults.failed(Code.INVALID_ARGUMENT, "导出快照摘要无效");
        }
    }

    private CompletionStage<Result<Unit>> verifyImages(
            Session session, ExportSnapshot snapshot, CompletableFuture<?> reply) {
        CompletionStage<Result<Unit>> stage = completed(PageResults.ok(Unit.DONE));
        for (ExportPage page : snapshot.pages()) {
            for (int index = 0; index < page.layout().slots().size(); index++) {
                var ref = new ResourceRef(page.number(), page.layout().slots().get(index).position(),
                        page.originals().get(index));
                stage = stage.thenCompose(previous -> {
                    if (previous.status() != Status.OK) return completed(previous);
                    if (reply.isDone()) return completed(PageResults.failed(Code.CANCELLED, "预检已取消"));
                    return ExportCleanup.call(() -> resources.acquire(new Query(session, UUID.randomUUID()),
                                    new ReadImage(ref.resource(), ReadUse.EXPORT, null, null, snapshot.lease())),
                            PageResults.failed(Code.RESOURCE_UNREADABLE, "原件读取失败"))
                            .thenApply(result -> result.status() == Status.OK
                                    ? readHandle(result.value(), ref)
                                    : locatedFailure(result, ref.where()));
                });
            }
        }
        return stage;
    }

    private static Result<Unit> readHandle(ImageHandle handle, ResourceRef ref) {
        String where = ref.where();
        try (handle) {
            ImageInfo info = handle.info();
            if (info == null || !ref.resource().equals(info.id()) || info.access() != Access.AVAILABLE
                    || info.width() <= 0 || info.height() <= 0) {
                return PageResults.failed(Code.RESOURCE_UNREADABLE, where + "原件不可用");
            }
            try (InputStream stream = handle.stream()) {
                if (stream == null) {
                    return PageResults.failed(Code.RESOURCE_UNREADABLE,
                            where + "原件没有可读内容");
                }
                long bytes = stream.transferTo(OutputStream.nullOutputStream());
                if (bytes == 0) {
                    return PageResults.failed(Code.RESOURCE_UNREADABLE, where + "原件为空");
                }
            }
            return PageResults.ok(Unit.DONE);
        } catch (IOException | RuntimeException failure) {
            return PageResults.failed(Code.RESOURCE_UNREADABLE, where + "原件读取失败");
        }
    }

    private <T> Result<T> locatedFailure(Result<?> source, String where) {
        if (source.problem() == null) {
            return PageResults.failed(Code.RESOURCE_UNREADABLE, where + "原件读取失败");
        }
        Problem problem = source.problem();
        String message = where + (problem.message() == null
                ? "原件读取失败" : "：" + problem.message());
        return new Result<>(source.status(), null, new Problem(problem.code(), message, null,
                UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }

    private static PageRange normalize(PageRange requested) {
        return requested == null ? new PageRange(null, null) : requested;
    }

    private static String positionName(Position position) {
        return switch (position) {
            case FULL -> "整页";
            case TOP -> "上格";
            case BOTTOM -> "下格";
        };
    }

    private record ResourceRef(int pageNumber, Position position, ResourceId resource) {
        String where() {
            return "第" + pageNumber + "页" + positionName(position);
        }
    }

    private static <T> CompletionStage<T> completed(T result) {
        return CompletableFuture.completedFuture(result);
    }
}

package org.panelweft.generation.page;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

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
        Objects.requireNonNull(session, "session");
        PageRange range = normalize(requested);
        return freeze(session, range).thenCompose(result -> {
            if (result.status() != Status.OK) {
                return completed(PageResults.copyFailure(result));
            }
            ExportSnapshot snapshot = result.value();
            Result<ExportFingerprint> checked = checkSnapshot(session, range, snapshot);
            if (checked.status() != Status.OK) {
                return releaseAfter(session, snapshot.lease(), checked);
            }
            return verifyImages(session, snapshot).exceptionally(failure ->
                            PageResults.failed(Code.PERSISTENCE_ERROR, "导出原件预检异常"))
                    .thenCompose(verified -> {
                if (verified.status() != Status.OK) {
                    return releaseAfter(session, snapshot.lease(),
                            PageResults.<ExportFingerprint>copyFailure(verified));
                }
                return releaseAfter(session, snapshot.lease(),
                        PageResults.ok(checked.value()));
            });
        });
    }

    public CompletionStage<Result<ExportConfirmation>> confirm(
            Session session, PageRange requested, ExportFingerprint previous,
            boolean sampleConfirmed) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(previous, "previous");
        PageRange range = normalize(requested);
        if (!range.equals(previous.range())) {
            return completed(PageResults.failed(Code.INVALID_ARGUMENT,
                    "确认范围与预览范围不一致，请重新预览"));
        }
        return freeze(session, range).thenCompose(result -> {
            if (result.status() != Status.OK) {
                return completed(PageResults.<ExportConfirmation>copyFailure(result));
            }
            ExportSnapshot snapshot = result.value();
            Result<ExportFingerprint> checked = checkSnapshot(session, range, snapshot);
            if (checked.status() != Status.OK) {
                return releaseAfter(session, snapshot.lease(),
                        PageResults.<ExportConfirmation>copyFailure(checked));
            }
            if (!checked.value().equals(previous)) {
                Result<ExportConfirmation> changed = new Result<>(Status.CHECK, null,
                        new Problem(Code.VERSION_CONFLICT,
                                "导出快照自预览后发生变化，请重新预览并确认", null,
                                UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(),
                                null));
                return releaseAfter(session, snapshot.lease(), changed);
            }
            if (snapshot.sampleRequired() && !sampleConfirmed) {
                return releaseAfter(session, snapshot.lease(),
                        PageResults.<ExportConfirmation>failed(Code.STATE_CONFLICT,
                                "本次导出需要样稿，必须单独确认这是样稿"));
            }
            return verifyImages(session, snapshot).exceptionally(failure ->
                            PageResults.failed(Code.PERSISTENCE_ERROR, "导出原件预检异常"))
                    .thenCompose(verified -> {
                if (verified.status() != Status.OK) {
                    return releaseAfter(session, snapshot.lease(),
                            PageResults.<ExportConfirmation>copyFailure(verified));
                }
                try {
                    return completed(PageResults.ok(new ExportConfirmation(snapshot,
                            checked.value(), sampleConfirmed)));
                } catch (RuntimeException invalid) {
                    return releaseAfter(session, snapshot.lease(),
                            PageResults.<ExportConfirmation>failed(Code.STATE_CONFLICT,
                                    "导出确认数据已变化"));
                }
            });
        });
    }

    /** Release the lease held by a successful confirmation after rendering/publishing ends. */
    public CompletionStage<Result<Unit>> releaseConfirmation(Session session,
                                                              ExportConfirmation confirmation) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(confirmation, "confirmation");
        if (!session.equals(confirmation.snapshot().session())) {
            return completed(PageResults.failed(Code.SESSION_INVALID, "导出确认不属于当前会话"));
        }
        return releaseExport(session, confirmation.snapshot().lease());
    }

    private CompletionStage<Result<ExportSnapshot>> freeze(Session session, PageRange range) {
        CompletionStage<Result<ExportSnapshot>> frozen;
        try {
            frozen = queries.freezeExport(new Query(session, UUID.randomUUID()), range);
            if (frozen == null) {
                return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                        "导出冻结没有返回结果"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.failed(Code.PERSISTENCE_ERROR, "导出冻结失败"));
        }
        return frozen.exceptionally(failure -> PageResults.failed(
                Code.PERSISTENCE_ERROR, "导出冻结失败"));
    }

    private Result<ExportFingerprint> checkSnapshot(Session session, PageRange range,
                                                     ExportSnapshot snapshot) {
        if (snapshot == null || !session.equals(snapshot.session())) {
            return PageResults.failed(Code.SESSION_INVALID, "导出快照不属于当前会话");
        }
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

    private CompletionStage<Result<Unit>> verifyImages(Session session, ExportSnapshot snapshot) {
        List<ResourceRef> refs = new ArrayList<>();
        for (ExportPage page : snapshot.pages()) {
            for (int index = 0; index < page.layout().slots().size(); index++) {
                refs.add(new ResourceRef(page.number(),
                        page.layout().slots().get(index).position(),
                        page.originals().get(index)));
            }
        }
        return verifyAt(session, snapshot.lease(), refs, 0);
    }

    private CompletionStage<Result<Unit>> verifyAt(Session session, UUID lease,
                                                    List<ResourceRef> refs, int index) {
        if (index >= refs.size()) return completed(PageResults.ok(Unit.DONE));
        ResourceRef ref = refs.get(index);
        CompletionStage<Result<ImageHandle>> acquired;
        try {
            acquired = resources.acquire(new Query(session, UUID.randomUUID()),
                    new ReadImage(ref.resource(), ReadUse.EXPORT, null, null, lease));
            if (acquired == null) {
                return completed(PageResults.failed(Code.RESOURCE_UNREADABLE,
                        ref.where() + "原件读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.failed(Code.RESOURCE_UNREADABLE,
                    ref.where() + "原件读取失败"));
        }
        return acquired.exceptionally(failure -> PageResults.failed(
                        Code.RESOURCE_UNREADABLE, ref.where() + "原件读取失败"))
                .thenCompose(result -> {
                    if (result.status() != Status.OK) {
                        return completed(locatedFailure(result, ref.where()));
                    }
                    ImageHandle handle = result.value();
                    if (handle == null) {
                        return completed(PageResults.failed(Code.RESOURCE_UNREADABLE,
                                ref.where() + "原件不可读"));
                    }
                    Result<Unit> checked = readHandle(handle, ref.where());
                    if (checked.status() != Status.OK) {
                        return completed(checked);
                    }
                    return verifyAt(session, lease, refs, index + 1);
                });
    }

    private static Result<Unit> readHandle(ImageHandle handle, String where) {
        try (handle) {
            ImageInfo info = handle.info();
            if (info == null || info.access() != Access.AVAILABLE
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

    private <T> CompletionStage<Result<T>> releaseAfter(Session session, UUID lease,
                                                         Result<T> outcome) {
        return releaseExport(session, lease).thenApply(released -> {
            if (released.status() != Status.OK) {
                return PageResults.copyFailure(released);
            }
            return outcome;
        });
    }

    private CompletionStage<Result<Unit>> releaseExport(Session session, UUID lease) {
        CompletionStage<Result<Unit>> released;
        try {
            released = resources.releaseExport(session, lease);
            if (released == null) {
                return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                        "导出占用释放没有返回结果"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.failed(Code.PERSISTENCE_ERROR, "导出占用释放失败"));
        }
        return released.exceptionally(failure -> PageResults.failed(
                Code.PERSISTENCE_ERROR, "导出占用释放失败"));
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

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }
}

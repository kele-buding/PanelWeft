package org.panelweft.generation.page;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import javax.imageio.ImageIO;

import org.panelweft.api.Code;
import org.panelweft.api.OutputTarget;
import org.panelweft.api.PlatformService;
import org.panelweft.api.Problem;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.generation.page.ExportBatch.FileOutcome;
import org.panelweft.generation.page.ExportBatch.FileState;

import static java.util.concurrent.CompletableFuture.completedFuture;

/**
 * Inspection consumes a live confirmation. Only delivery of a plan transfers the lease and grants.
 * Publish and cancel consume that plan once. Closing a window cancels the wait, never an in-flight
 * platform write or its cleanup. UNKNOWN is retained for platform reconciliation.
 */
public final class ExportService {
    private final PlatformService platform;
    private final ResourceService resources;
    private final PngPageRenderer renderer;
    private final CandidateReader readBack;

    @FunctionalInterface
    interface CandidateReader {
        byte[] read(Path temporary, int length) throws IOException;
    }

    public ExportService(PlatformService platform, ResourceService resources) {
        this(platform, resources, (temporary, length) -> {
            try (var in = Files.newInputStream(temporary, LinkOption.NOFOLLOW_LINKS)) {
                return in.readNBytes(length + 1);
            }
        });
    }

    ExportService(PlatformService platform, ResourceService resources, CandidateReader readBack) {
        this.platform = Objects.requireNonNull(platform, "platform");
        this.resources = Objects.requireNonNull(resources, "resources");
        this.renderer = new PngPageRenderer(resources);
        this.readBack = Objects.requireNonNull(readBack, "readBack");
    }

    public CompletionStage<Result<ExportPlan>> inspectDefault(Session session,
                                                               ExportConfirmation confirmation,
                                                               PageRenderProfile profile) {
        return inspectTargets(session, confirmation, profile, () ->
                ExportCleanup.call(() -> platform.exportDirectory(session),
                        PageResults.failed(Code.PERSISTENCE_ERROR, "导出目录读取失败"))
                        .thenApply(directory -> {
                            if (directory.status() != Status.OK) return PageResults.copyFailure(directory);
                            if (directory.value().toString().isBlank()) {
                                return PageResults.failed(Code.INVALID_ARGUMENT, "未指定导出目录");
                            }
                            String prefix = confirmation.snapshot().sampleRequired()
                                    ? "PanelWeft-样稿-" : "PanelWeft-成品-";
                            return PageResults.ok(confirmation.snapshot().pages().stream()
                                    .map(page -> directory.value().resolve(prefix
                                            + String.format(Locale.ROOT, "%04d.png", page.number())))
                                    .toList());
                        }));
    }

    public CompletionStage<Result<ExportPlan>> inspect(Session session,
                                                        ExportConfirmation confirmation,
                                                        PageRenderProfile profile,
                                                        List<Path> requestedTargets) {
        return inspectTargets(session, confirmation, profile, () -> completedFuture(
                PageResults.ok(requestedTargets == null ? List.of() : requestedTargets)));
    }

    private CompletionStage<Result<ExportPlan>> inspectTargets(
            Session session, ExportConfirmation confirmation, PageRenderProfile profile,
            Supplier<CompletionStage<Result<List<Path>>>> paths) {
        if (!Objects.requireNonNull(session, "session").equals(confirmation.snapshot().session())) {
            return completedFuture(PageResults.failed(Code.SESSION_INVALID, "导出确认不属于当前会话"));
        }
        if (!confirmation.take()) {
            return completedFuture(PageResults.failed(Code.STATE_CONFLICT, "导出确认已使用"));
        }
        var reply = new CompletableFuture<Result<ExportPlan>>();
        var seen = new ArrayList<OutputTarget>();
        ExportCleanup.call(paths, PageResults.failed(Code.PERSISTENCE_ERROR, "导出路径读取失败"))
                .thenCompose(requested -> requested.status() == Status.OK
                        ? authorize(session, confirmation, profile, requested.value(), seen, reply)
                        : completedFuture(PageResults.<ExportPlan>copyFailure(requested)))
                .exceptionally(error -> PageResults.failed(Code.PERSISTENCE_ERROR, "导出目标检查失败"))
                .thenAccept(result -> {
                    if (result.status() == Status.OK && reply.complete(result)) return;
                    cleanup(confirmation, seen).thenAccept(cleaned -> cleaned.deliver(reply, result));
                });
        return reply;
    }

    private CompletionStage<Result<ExportPlan>> authorize(
            Session session, ExportConfirmation confirmation, PageRenderProfile profile,
            List<Path> requested, List<OutputTarget> seen, CompletableFuture<?> reply) {
        var pages = confirmation.snapshot().pages();
        if (profile == null || requested.isEmpty() || requested.size() != pages.size()) {
            return completedFuture(PageResults.failed(Code.INVALID_ARGUMENT, "请指定渲染配置和每页的导出路径"));
        }
        List<Path> paths = new ArrayList<>();
        Set<Path> distinct = new HashSet<>();
        try {
            for (Path path : requested) {
                Path normalized = path.toAbsolutePath().normalize();
                if (path.toString().isBlank() || normalized.getFileName() == null) {
                    return completedFuture(PageResults.failed(Code.INVALID_ARGUMENT, "导出路径无效"));
                }
                if (!distinct.add(normalized)) {
                    return completedFuture(PageResults.failed(Code.INVALID_ARGUMENT, "导出路径不能重复"));
                }
                paths.add(normalized);
            }
        } catch (RuntimeException invalid) {
            return completedFuture(PageResults.failed(Code.INVALID_ARGUMENT, "导出路径无效"));
        }

        CompletionStage<Result<Unit>> stage = completedFuture(PageResults.ok(Unit.DONE));
        for (Path path : paths) {
            stage = stage.thenCompose(previous -> {
                if (previous.status() != Status.OK) return completedFuture(previous);
                if (reply.isDone()) return completedFuture(PageResults.failed(Code.CANCELLED, "导出已取消"));
                return ExportCleanup.call(() -> platform.inspectOutput(session, path),
                        PageResults.failed(Code.PERSISTENCE_ERROR, "导出目标检查失败")).thenApply(result -> {
                    if (result.status() != Status.OK) return PageResults.copyFailure(result);
                    OutputTarget target = result.value();
                    seen.add(target);
                    if (!path.equals(target.path()) || !distinct.add(target.temporary().toAbsolutePath().normalize())) {
                        return PageResults.failed(Code.STATE_CONFLICT, "导出目标检查结果无效");
                    }
                    return PageResults.ok(Unit.DONE);
                });
            });
        }
        return stage.thenApply(result -> {
            if (result.status() != Status.OK) return PageResults.copyFailure(result);
            var targets = new ArrayList<ExportPlan.Target>();
            for (int i = 0; i < pages.size(); i++) targets.add(new ExportPlan.Target(pages.get(i), seen.get(i)));
            return PageResults.ok(new ExportPlan(session, confirmation, profile, targets));
        });
    }

    public CompletionStage<ExportBatch> publish(Session session, ExportPlan plan,
                                                 Set<UUID> overwriteConfirmedStamps) {
        return publish(session, plan, overwriteConfirmedStamps, () -> false);
    }

    /** Cooperative cancellation is checked between writes. A started publish always gets its reply. */
    public CompletionStage<ExportBatch> publish(Session session, ExportPlan plan,
                                                 Set<UUID> overwriteConfirmedStamps,
                                                 BooleanSupplier cancelled) {
        var ownership = take(session, plan);
        var files = new ArrayList<FileOutcome>();
        for (var target : plan.targets()) files.add(file(target, FileState.NOT_PUBLISHED, ownership.problem()));
        if (ownership.status() != Status.OK) {
            return completedFuture(new ExportBatch(files, ownership.problem(), false, List.of()));
        }
        var reply = new CompletableFuture<ExportBatch>();
        BooleanSupplier stop = () -> reply.isDone() || cancelled.getAsBoolean();
        CompletionStage<Result<Unit>> stage = completedFuture(ownership)
                .thenApply(ignored -> checkOverwrite(plan, overwriteConfirmedStamps, stop));

        // No final file is touched until the entire batch has passed temporary-file readback.
        for (int i = 0; i < plan.targets().size(); i++) {
            int index = i;
            var target = plan.targets().get(i);
            stage = stage.thenCompose(previous -> {
                if (previous.status() != Status.OK) return completedFuture(previous);
                if (stop.getAsBoolean()) return completedFuture(cancelled());
                return render(plan, target).thenApply(result -> {
                    if (result.status() != Status.OK) files.set(index, file(target, FileState.FAILED, result.problem()));
                    return result;
                });
            });
        }
        for (int i = 0; i < plan.targets().size(); i++) {
            int index = i;
            var target = plan.targets().get(i);
            stage = stage.thenCompose(previous -> {
                if (previous.status() != Status.OK) return completedFuture(previous);
                if (stop.getAsBoolean()) return completedFuture(cancelled());
                return ExportCleanup.call(() -> platform.publish(session, target.seen().temporary(),
                                target.seen(), target.seen().exists()), PageResults.unknown("PNG 发布结果未明"))
                        .thenApply(result -> {
                            FileState state = switch (result.status()) {
                                case OK -> FileState.PUBLISHED;
                                case FAILED -> FileState.FAILED;
                                case UNKNOWN, CHECK -> FileState.UNKNOWN;
                            };
                            files.set(index, file(target, state, result.problem()));
                            return result;
                        });
            });
        }
        stage.exceptionally(error -> PageResults.failed(Code.PERSISTENCE_ERROR, "导出流程异常"))
                .thenCompose(result -> finish(plan, files, result.problem()))
                .thenAccept(batch -> {
                    if (!reply.complete(batch)) {
                        ExportCleanup.reportUndelivered(batch.failure());
                        batch.cleanupFailures().forEach(error -> ExportCleanup.reportUndelivered(error.problem()));
                    }
                });
        return reply;
    }

    private static Result<Unit> checkOverwrite(ExportPlan plan, Set<UUID> overwrite, BooleanSupplier stop) {
        if (stop.getAsBoolean()) return cancelled();
        Set<UUID> confirmed = overwrite == null ? Set.of() : Set.copyOf(overwrite);
        for (var target : plan.targets()) {
            if (target.seen().exists() && !confirmed.contains(target.seen().stamp())) {
                return PageResults.failed(Code.FORBIDDEN, "目标已存在且未确认覆盖，整批未写入");
            }
        }
        return PageResults.ok(Unit.DONE);
    }

    private CompletionStage<Result<Unit>> render(ExportPlan plan, ExportPlan.Target target) {
        return ExportCleanup.call(() -> renderer.render(plan.session(), plan.confirmation().snapshot(),
                        target.page(), plan.profile()), PageResults.failed(Code.PERSISTENCE_ERROR, "页面渲染失败"))
                .thenApply(result -> {
                    if (result.status() != Status.OK) return PageResults.copyFailure(result);
                    try {
                        writeCandidate(target.seen(), result.value());
                        return PageResults.ok(Unit.DONE);
                    } catch (IOException | RuntimeException failure) {
                        return PageResults.failed(Code.PERSISTENCE_ERROR,
                                "第" + target.page().number() + "页临时 PNG 写入或回读失败");
                    }
                });
    }

    private void writeCandidate(OutputTarget seen, PngPageRenderer.RenderedPng page) throws IOException {
        byte[] bytes = page.bytes();
        Path temporary = seen.temporary();
        // The platform creates an empty file. Never truncate a replacement or follow a link.
        if (!Files.isRegularFile(temporary, LinkOption.NOFOLLOW_LINKS)
                || Files.exists(seen.path(), LinkOption.NOFOLLOW_LINKS) && Files.isSameFile(temporary, seen.path())
                || temporary.getFileSystem().supportedFileAttributeViews().contains("unix")
                && (int) Files.getAttribute(temporary, "unix:nlink", LinkOption.NOFOLLOW_LINKS) != 1) {
            throw new IOException("temporary entry changed");
        }
        try (var channel = Files.newByteChannel(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            if (channel.size() != 0) throw new IOException("temporary file is not empty");
            ByteBuffer data = ByteBuffer.wrap(bytes);
            while (data.hasRemaining()) channel.write(data);
        }
        byte[] checked = readBack.read(seen.temporary(), bytes.length);
        if (!java.util.Arrays.equals(bytes, checked)) throw new IOException("temporary bytes changed");
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(checked));
        if (decoded == null || decoded.getWidth() != page.width() || decoded.getHeight() != page.height()) {
            throw new IOException("readback png dimensions differ");
        }
    }

    private CompletionStage<ExportBatch> finish(ExportPlan plan, List<FileOutcome> files, Problem primary) {
        var unused = new ArrayList<OutputTarget>();
        boolean partial = files.stream().anyMatch(file -> file.state() != FileState.NOT_PUBLISHED);
        for (int i = 0; i < files.size(); i++) {
            var target = plan.targets().get(i);
            var state = files.get(i).state();
            if (state == FileState.NOT_PUBLISHED) {
                files.set(i, file(target, state, partial ? cancelled().problem() : primary));
            }
            if (state == FileState.NOT_PUBLISHED || state == FileState.FAILED) unused.add(target.seen());
        }
        return cleanup(plan.confirmation(), unused).thenApply(cleaned ->
                new ExportBatch(files, cleaned.combine(primary), cleaned.leaseReleased(), cleaned.failures()));
    }

    private static FileOutcome file(ExportPlan.Target target, FileState state, Problem problem) {
        return new FileOutcome(target.page().number(), target.path(), state, problem);
    }

    private static Result<Unit> cancelled() {
        return PageResults.failed(Code.CANCELLED, "导出已中止，此文件未发布");
    }

    public CompletionStage<Result<Unit>> cancel(Session session, ExportPlan plan) {
        var ownership = take(session, plan);
        if (ownership.status() != Status.OK) return completedFuture(ownership);
        var unused = plan.targets().stream().map(ExportPlan.Target::seen).toList();
        return ExportCleanup.delivery(cleanup(plan.confirmation(), unused));
    }

    private static Result<Unit> take(Session session, ExportPlan plan) {
        if (!Objects.requireNonNull(session, "session").equals(plan.session())) {
            return PageResults.failed(Code.SESSION_INVALID, "导出计划不属于当前会话");
        }
        if (!plan.take()) return PageResults.failed(Code.STATE_CONFLICT, "导出计划已使用");
        return PageResults.ok(Unit.DONE);
    }

    private CompletionStage<ExportCleanup> cleanup(ExportConfirmation confirmation, List<OutputTarget> unused) {
        var snapshot = confirmation.snapshot();
        return ExportCleanup.finish(snapshot.session(), resources, snapshot.lease(), platform, unused);
    }
}

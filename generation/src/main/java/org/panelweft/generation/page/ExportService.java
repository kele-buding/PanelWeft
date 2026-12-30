package org.panelweft.generation.page;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

import javax.imageio.ImageIO;

import org.panelweft.api.Code;
import org.panelweft.api.ExportPage;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.OutputTarget;
import org.panelweft.api.PlatformService;
import org.panelweft.api.Problem;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;

/**
 * B-side PNG export orchestration: inspect authorizes one temporary per page, every page renders
 * and verifies before publish, publish reports per file, and the export lease is always released.
 */
public final class ExportService {
    private final PlatformService platform;
    private final ResourceService resources;
    private final PngPageRenderer renderer;

    public ExportService(PlatformService platform, ResourceService resources) {
        this.platform = Objects.requireNonNull(platform, "platform");
        this.resources = Objects.requireNonNull(resources, "resources");
        this.renderer = new PngPageRenderer(resources);
    }

    public CompletionStage<Result<ExportPlan>> inspectDefault(Session session,
                                                                ExportConfirmation confirmation,
                                                                PageRenderProfile profile) {
        Objects.requireNonNull(session, "session");
        if (!session.equals(confirmation.snapshot().session())) {
            return completed(PageResults.failed(Code.SESSION_INVALID, "导出确认不属于当前会话"));
        }
        return platform.exportDirectory(session).exceptionally(failure ->
                        PageResults.failed(Code.PERSISTENCE_ERROR, "导出目录读取失败"))
                .thenCompose(directory -> {
                    if (directory.status() != Status.OK) {
                        return completed(PageResults.<ExportPlan>copyFailure(directory));
                    }
                    Path root = directory.value();
                    if (root == null) {
                        return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                                "导出目录结果为空"));
                    }
                    boolean sample = confirmation.fingerprint().sampleRequired();
                    List<Path> targets = new ArrayList<>();
                    for (ExportPage page : confirmation.snapshot().pages()) {
                        targets.add(root.resolve("PanelWeft-" + (sample ? "样稿" : "成品")
                                + "-" + String.format("%04d", page.number()) + ".png")
                                .toAbsolutePath().normalize());
                    }
                    return inspect(session, confirmation, profile, targets);
                });
    }

    public CompletionStage<Result<ExportPlan>> inspect(Session session,
                                                        ExportConfirmation confirmation,
                                                        PageRenderProfile profile,
                                                        List<Path> requestedTargets) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(confirmation, "confirmation");
        Objects.requireNonNull(profile, "profile");
        ExportSnapshot snapshot = confirmation.snapshot();
        if (!session.equals(snapshot.session())) {
            return completed(PageResults.failed(Code.SESSION_INVALID, "导出确认不属于当前会话"));
        }
        if (requestedTargets == null || requestedTargets.size() != snapshot.pages().size()
                || requestedTargets.isEmpty()) {
            return completed(PageResults.failed(Code.INVALID_ARGUMENT,
                    "导出路径数量必须与冻结页数一致"));
        }
        List<Path> targets = new ArrayList<>();
        Set<Path> distinct = new HashSet<>();
        for (Path requested : requestedTargets) {
            if (requested == null) {
                return completed(PageResults.failed(Code.INVALID_ARGUMENT, "导出路径不能为空"));
            }
            Path normalized;
            try {
                normalized = requested.toAbsolutePath().normalize();
            } catch (InvalidPathException invalid) {
                return completed(PageResults.failed(Code.INVALID_ARGUMENT, "导出路径无效"));
            }
            if (!distinct.add(normalized)) {
                return completed(PageResults.failed(Code.INVALID_ARGUMENT, "导出路径不能重复"));
            }
            targets.add(normalized);
        }
        return inspectAt(session, confirmation, profile, targets, 0, new ArrayList<>());
    }

    private CompletionStage<Result<ExportPlan>> inspectAt(Session session,
                                                           ExportConfirmation confirmation,
                                                           PageRenderProfile profile,
                                                           List<Path> paths, int index,
                                                           List<OutputTarget> seen) {
        if (index == paths.size()) {
            List<ExportPlan.Target> targets = new ArrayList<>();
            List<ExportPage> pages = confirmation.snapshot().pages();
            for (int i = 0; i < pages.size(); i++) {
                targets.add(new ExportPlan.Target(pages.get(i), seen.get(i)));
            }
            return completed(PageResults.ok(new ExportPlan(session, confirmation, profile,
                    targets)));
        }
        CompletionStage<Result<OutputTarget>> inspected;
        try {
            inspected = platform.inspectOutput(session, paths.get(index));
            if (inspected == null) {
                inspected = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "导出目标检查没有返回结果"));
            }
        } catch (RuntimeException failure) {
            inspected = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "导出目标检查失败"));
        }
        return inspected.exceptionally(failure -> PageResults.failed(
                        Code.PERSISTENCE_ERROR, "导出目标检查失败"))
                .thenCompose(result -> {
                    if (result.status() != Status.OK) {
                        return cleanupInspection(session, confirmation, seen,
                                PageResults.<ExportPlan>copyFailure(result));
                    }
                    OutputTarget target = result.value();
                    if (target == null || !paths.get(index).equals(target.path())) {
                        return cleanupInspection(session, confirmation, seen,
                                PageResults.failed(Code.STATE_CONFLICT, "导出目标检查结果无效"));
                    }
                    seen.add(target);
                    return inspectAt(session, confirmation, profile, paths, index + 1, seen);
                });
    }

    private CompletionStage<Result<ExportPlan>> cleanupInspection(
            Session session, ExportConfirmation confirmation, List<OutputTarget> seen,
            Result<ExportPlan> outcome) {
        return abandonAll(session, seen).thenCompose(ignored ->
                releaseLease(session, confirmation.snapshot().lease())).thenApply(released -> {
                    if (released.status() != Status.OK) {
                        return PageResults.<ExportPlan>copyFailure(released);
                    }
                    return outcome;
                });
    }

    /**
     * Publish a previously inspected plan. Each existing target's stamp must be in the explicit
     * overwrite confirmations; otherwise nothing is written and all temporary grants are abandoned.
     */
    public CompletionStage<ExportBatch> publish(Session session, ExportPlan plan,
                                                 Set<UUID> overwriteConfirmedStamps) {
        return publish(session, plan, overwriteConfirmedStamps, () -> false);
    }

    /**
     * Cooperative cancellation is checked only between whole publish calls, never during a
     * publish already in flight. Published files stay; not-attempted files are abandoned.
     */
    public CompletionStage<ExportBatch> publish(Session session, ExportPlan plan,
                                                 Set<UUID> overwriteConfirmedStamps,
                                                 BooleanSupplier cancelled) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(plan, "plan");
        if (!session.equals(plan.session())) {
            return completed(batch(plan, -1, problem(Code.SESSION_INVALID,
                    "导出计划不属于当前会话"), false));
        }
        Objects.requireNonNull(cancelled, "cancelled");
        Set<UUID> confirmed = overwriteConfirmedStamps == null
                ? Set.of() : Set.copyOf(overwriteConfirmedStamps);
        if (cancelled.getAsBoolean()) {
            return abortBeforePublish(session, plan, -1,
                    problem(Code.CANCELLED, "导出已取消，未开始发布"));
        }
        for (ExportPlan.Target target : plan.targets()) {
            if (target.seen().exists() && !confirmed.contains(target.seen().stamp())) {
                return abortBeforePublish(session, plan, -1, problem(Code.FORBIDDEN,
                        "目标已存在且未确认覆盖，整批未写入"));
            }
        }
        return renderNext(session, plan, 0, cancelled);
    }

    private CompletionStage<ExportBatch> renderNext(Session session, ExportPlan plan, int index,
                                                     BooleanSupplier cancelled) {
        List<ExportPlan.Target> targets = plan.targets();
        if (cancelled.getAsBoolean()) {
            return abortBeforePublish(session, plan, -1,
                    problem(Code.CANCELLED, "导出已取消，未开始发布"));
        }
        if (index == targets.size()) {
            return publishNext(session, plan, 0, new ArrayList<>(), cancelled);
        }
        ExportPlan.Target target = targets.get(index);
        CompletionStage<Result<PngPageRenderer.RenderedPng>> rendered;
        try {
            rendered = renderer.render(session, plan.confirmation().snapshot(), target.page(),
                    plan.profile());
        } catch (RuntimeException failure) {
            rendered = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "页面渲染失败"));
        }
        return rendered.exceptionally(failure -> PageResults.failed(
                        Code.PERSISTENCE_ERROR, "页面渲染失败"))
                .thenCompose(result -> {
                    if (result.status() != Status.OK) {
                        return abortBeforePublish(session, plan, index, result.problem());
                    }
                    PngPageRenderer.RenderedPng page = result.value();
                    try {
                        writeCandidate(target.seen(), page);
                    } catch (IOException | RuntimeException failure) {
                        return abortBeforePublish(session, plan, index, problem(
                                Code.PERSISTENCE_ERROR, "第" + target.page().number()
                                        + "页临时 PNG 写入或回读失败"));
                    }
                    return renderNext(session, plan, index + 1, cancelled);
                });
    }

    private static void writeCandidate(OutputTarget seen, PngPageRenderer.RenderedPng page)
            throws IOException {
        Files.write(seen.temporary(), page.bytes(), StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING);
        byte[] readBack = Files.readAllBytes(seen.temporary());
        if (!java.util.Arrays.equals(page.bytes(), readBack)) {
            throw new IOException("readback differs from rendered bytes");
        }
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(readBack));
        if (decoded == null || decoded.getWidth() != page.width()
                || decoded.getHeight() != page.height()) {
            throw new IOException("readback png dimensions differ");
        }
    }

    private CompletionStage<ExportBatch> publishNext(Session session, ExportPlan plan, int index,
                                                      List<ExportBatch.FileOutcome> published,
                                                      BooleanSupplier cancelled) {
        List<ExportPlan.Target> targets = plan.targets();
        if (index == targets.size()) {
            return releaseLease(session, plan.confirmation().snapshot().lease())
                    .thenApply(released -> new ExportBatch(published,
                            released.status() == Status.OK ? null : released.problem(),
                            released.status() == Status.OK));
        }
        if (cancelled.getAsBoolean()) {
            return cancelRemaining(session, plan, index, published);
        }
        ExportPlan.Target target = targets.get(index);
        CompletionStage<Result<Unit>> publishing;
        try {
            publishing = platform.publish(session, target.seen().temporary(), target.seen(),
                    target.seen().exists());
            if (publishing == null) {
                publishing = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "PNG 发布没有返回结果"));
            }
        } catch (RuntimeException failure) {
            publishing = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "PNG 发布失败"));
        }
        return publishing.exceptionally(failure -> PageResults.failed(
                        Code.PERSISTENCE_ERROR, "PNG 发布失败"))
                .thenCompose(result -> {
                    if (result.status() == Status.OK) {
                        List<ExportBatch.FileOutcome> next = new ArrayList<>(published);
                        next.add(new ExportBatch.FileOutcome(target.page().number(),
                                target.path(), ExportBatch.FileState.PUBLISHED, null));
                        return publishNext(session, plan, index + 1, next, cancelled);
                    }
                    List<ExportBatch.FileOutcome> outcomes = new ArrayList<>(published);
                    ExportBatch.FileState failedState = result.status() == Status.FAILED
                            ? ExportBatch.FileState.FAILED : ExportBatch.FileState.UNKNOWN;
                    outcomes.add(new ExportBatch.FileOutcome(target.page().number(), target.path(),
                            failedState, result.problem()));
                    for (int later = index + 1; later < targets.size(); later++) {
                        outcomes.add(new ExportBatch.FileOutcome(targets.get(later).page().number(),
                                targets.get(later).path(), ExportBatch.FileState.NOT_PUBLISHED,
                                problem(Code.CANCELLED, "前序页面发布失败，未发布")));
                    }
                    List<OutputTarget> toAbandon = new ArrayList<>();
                    if (result.status() == Status.FAILED) toAbandon.add(target.seen());
                    for (int later = index + 1; later < targets.size(); later++) {
                        toAbandon.add(targets.get(later).seen());
                    }
                    return abandonAll(session, toAbandon)
                            .thenCompose(ignored -> releaseLease(session,
                                    plan.confirmation().snapshot().lease()))
                            .thenApply(released -> new ExportBatch(outcomes, result.problem(),
                                    released.status() == Status.OK));
                });
    }

    private CompletionStage<ExportBatch> cancelRemaining(Session session, ExportPlan plan,
                                                          int index,
                                                          List<ExportBatch.FileOutcome> published) {
        List<ExportBatch.FileOutcome> outcomes = new ArrayList<>(published);
        List<OutputTarget> toAbandon = new ArrayList<>();
        Problem cancelled = problem(Code.CANCELLED, "导出已取消，未发布");
        for (int later = index; later < plan.targets().size(); later++) {
            ExportPlan.Target target = plan.targets().get(later);
            outcomes.add(new ExportBatch.FileOutcome(target.page().number(), target.path(),
                    ExportBatch.FileState.NOT_PUBLISHED, cancelled));
            toAbandon.add(target.seen());
        }
        return abandonAll(session, toAbandon)
                .thenCompose(ignored -> releaseLease(session,
                        plan.confirmation().snapshot().lease()))
                .thenApply(released -> new ExportBatch(outcomes, cancelled,
                        released.status() == Status.OK));
    }

    private CompletionStage<ExportBatch> abortBeforePublish(Session session, ExportPlan plan,
                                                             int failedIndex, Problem failure) {
        List<OutputTarget> seen = plan.targets().stream()
                .map(ExportPlan.Target::seen).toList();
        return abandonAll(session, seen)
                .thenCompose(ignored -> releaseLease(session,
                        plan.confirmation().snapshot().lease()))
                .thenApply(released -> batch(plan, failedIndex, failure,
                        released.status() == Status.OK));
    }

    private static ExportBatch batch(ExportPlan plan, int failedIndex, Problem failure,
                                     boolean leaseReleased) {
        List<ExportBatch.FileOutcome> files = new ArrayList<>();
        for (int index = 0; index < plan.targets().size(); index++) {
            ExportPlan.Target target = plan.targets().get(index);
            if (index == failedIndex) {
                files.add(new ExportBatch.FileOutcome(target.page().number(), target.path(),
                        ExportBatch.FileState.FAILED, failure));
            } else {
                files.add(new ExportBatch.FileOutcome(target.page().number(), target.path(),
                        ExportBatch.FileState.NOT_PUBLISHED,
                        failedIndex < 0 ? failure
                                : problem(Code.CANCELLED, "前序页面未通过，未发布")));
            }
        }
        return new ExportBatch(files, failure, leaseReleased);
    }

    public CompletionStage<Result<Unit>> cancel(Session session, ExportPlan plan) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(plan, "plan");
        if (!session.equals(plan.session())) {
            return completed(PageResults.failed(Code.SESSION_INVALID, "导出计划不属于当前会话"));
        }
        List<OutputTarget> seen = plan.targets().stream()
                .map(ExportPlan.Target::seen).toList();
        return abandonAll(session, seen).thenCompose(ignored ->
                releaseLease(session, plan.confirmation().snapshot().lease()));
    }

    private CompletionStage<Void> abandonAll(Session session, List<OutputTarget> targets) {
        return abandonAt(session, targets, 0);
    }

    private CompletionStage<Void> abandonAt(Session session, List<OutputTarget> targets,
                                            int index) {
        if (index >= targets.size()) return CompletableFuture.completedFuture(null);
        CompletionStage<Result<Unit>> abandoned;
        try {
            abandoned = platform.abandon(session, targets.get(index));
            if (abandoned == null) {
                abandoned = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "临时导出占用释放没有返回结果"));
            }
        } catch (RuntimeException failure) {
            abandoned = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "临时导出占用释放失败"));
        }
        return abandoned.exceptionally(failure -> PageResults.failed(
                        Code.PERSISTENCE_ERROR, "临时导出占用释放失败"))
                .thenCompose(ignored -> abandonAt(session, targets, index + 1));
    }

    private CompletionStage<Result<Unit>> releaseLease(Session session, UUID lease) {
        CompletionStage<Result<Unit>> released;
        try {
            released = resources.releaseExport(session, lease);
            if (released == null) {
                return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                        "导出 snapshot 占用释放没有返回结果"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                    "导出 snapshot 占用释放失败"));
        }
        return released.exceptionally(failure -> PageResults.failed(
                Code.PERSISTENCE_ERROR, "导出 snapshot 占用释放失败"));
    }

    private static Problem problem(Code code, String message) {
        return new Problem(code, message, null, UUID.randomUUID(), List.of(), List.of(), List.of(),
                List.of(), null);
    }

    private static <T> CompletionStage<T> completed(T value) {
        return CompletableFuture.completedFuture(value);
    }
}

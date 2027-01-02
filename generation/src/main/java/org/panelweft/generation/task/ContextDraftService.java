package org.panelweft.generation.task;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.Access;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Parameters;
import org.panelweft.api.PlatformService;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.ServiceSetting;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Support;
import org.panelweft.api.TextContent;
import org.panelweft.api.Unit;
import org.panelweft.api.Use;
import org.panelweft.generation.provider.ConnectionService;
import org.panelweft.generation.provider.ProbeView;
import org.panelweft.generation.provider.ProviderCapabilities;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

/**
 * Reads an explicit saved shot and selected text versions, verifies that they are usable for
 * generation, freezes a preview and validates it again before confirmation. Preview creation
 * never writes an asset, task or draft, never sends creative content and never loads images.
 */
public final class ContextDraftService {
    private final AssetQueryService assets;
    private final PlatformService platform;
    private final ConnectionService connections;
    private final PromptComposer prompts;
    private final PreviewRegistry previews;

    public ContextDraftService(AssetQueryService assets, PlatformService platform,
                               ConnectionService connections, PromptComposer prompts,
                               PreviewRegistry previews) {
        this.assets = Objects.requireNonNull(assets, "assets");
        this.platform = Objects.requireNonNull(platform, "platform");
        this.connections = Objects.requireNonNull(connections, "connections");
        this.prompts = Objects.requireNonNull(prompts, "prompts");
        this.previews = Objects.requireNonNull(previews, "previews");
    }

    public CompletionStage<Result<GenerationPreview>> preview(Location entry, GenerationDraft draft) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(draft, "draft");
        if (entry.view() != View.GENERATE || entry.session() == null || entry.exact() == null) {
            return CompletableFuture.completedFuture(TaskResults.failed(Code.INVALID_ARGUMENT,
                    "生成入口必须提供已保存分镜的精确版本"));
        }
        var plan = draft.plan();
        if (plan == null ? entry.plan() != null : !entry.equals(plan.entry()) || !plan.canGenerate()
                || !plan.shot().equals(entry.exact()) || !plan.originalFrame().equals(draft.originalFrame())
                || !plan.selectedLinks().equals(draft.selectedLinks())) {
            return CompletableFuture.completedFuture(TaskResults.failed(Code.INVALID_ARGUMENT,
                    "计划生成必须核实当前步骤并使用计划指定的原稿与输入"));
        }
        var source = draft.source() == null
                ? new Link(entry.exact(), Use.SOURCE, "shot", null, null, null) : draft.source();
        if (source.use() != Use.SOURCE || !source.input().equals(entry.exact()) || source.position().isBlank()
                || source.sourceNovel() != null || plan != null && !source.equals(plan.source())) {
            return completed(TaskResults.failed(Code.INVALID_ARGUMENT, "生成来源与分镜或计划不匹配"));
        }
        Result<List<Link>> ordered = orderLinks(draft.selectedLinks(), source.position());
        if (ordered.status() != Status.OK) {
            return CompletableFuture.completedFuture(TaskResults.copyFailure(ordered));
        }
        PreviewRegistry.PreviewRequest request = previews.begin(entry.session(), entry.exact(), entry.step());
        return resolve(entry.session(), draft.endpointId(), source, ordered.value(),
                draft.originalFrame(), draft.userPrompt(), draft.parameters())
                .thenApply(result -> {
                    if (result.status() != Status.OK) {
                        return TaskResults.copyFailure(result);
                    }
                    ResolvedContext resolved = result.value();
                    GenerationPreview preview = new GenerationPreview(
                            draft.taskId(), UUID.randomUUID(), entry.session(), entry.exact(),
                            resolved.selectedLinks(), draft.originalFrame(),
                            resolved.prompt().prompt(), resolved.prompt().segments(),
                            resolved.prompt().userPrompt(), resolved.setting().endpoint(),
                            draft.parameters(), resolved.setting().revision(),
                            resolved.setting().revision(),
                            costNotice(resolved.capability().capabilities()),
                            resolved.capability(), plan, source);
                    if (!previews.register(request, preview)) {
                        return TaskResults.failed(Code.STALE_QUERY,
                                "预览请求已被更新的操作取代");
                    }
                    return TaskResults.ok(preview);
                });
    }

    /** Re-resolve all immutable inputs and compare them with the issued preview. */
    CompletionStage<Result<ResolvedContext>> revalidate(GenerationPreview preview) {
        Objects.requireNonNull(preview, "preview");
        return resolve(preview.session(), preview.endpoint().id(), preview.source(),
                preview.selectedLinks(), preview.originalFrame(), preview.userPrompt(),
                preview.parameters()).thenApply(result -> {
                    if (result.status() != Status.OK) {
                        return TaskResults.copyFailure(result);
                    }
                    ResolvedContext resolved = result.value();
                    boolean settingChanged = !resolved.setting().endpoint().equals(preview.endpoint())
                            || resolved.setting().revision() != preview.settingRevision();
                    boolean capabilityChanged = !resolved.capability().setting().equals(
                            preview.capability().setting())
                            || resolved.capability().catalogVerified() != preview.capability().catalogVerified()
                            || !resolved.capability().capabilities().equals(
                            preview.capability().capabilities());
                    if (settingChanged || capabilityChanged
                            || !resolved.prompt().prompt().equals(preview.prompt())) {
                        return TaskResults.failed(Code.STALE_QUERY,
                                "上下文、参数或服务能力已经变化，请重新预览后确认");
                    }
                    return result;
                });
    }

    private CompletionStage<Result<ResolvedContext>> resolve(
            Session session, UUID endpointId, Link source, List<Link> links, Ref originalFrame,
            String userPrompt, Parameters parameters) {
        Query query = new Query(session, UUID.randomUUID());
        return platform.settings().thenCompose(settingsResult -> {
            if (settingsResult.status() != Status.OK) {
                return completed(TaskResults.<ResolvedContext>copyFailure(settingsResult));
            }
            ServiceSetting setting = settingsResult.value().stream()
                    .filter(candidate -> candidate.endpoint().id().equals(endpointId))
                    .findFirst().orElse(null);
            if (setting == null) {
                return completed(TaskResults.<ResolvedContext>failed(Code.PROVIDER_UNAVAILABLE,
                        "选定的服务端点不存在"));
            }
            if (!setting.enabled()) {
                return completed(TaskResults.<ResolvedContext>failed(Code.PROVIDER_UNAVAILABLE,
                        "选定的服务端点未启用"));
            }
            return connections.readyForDispatch(setting).thenCompose(ready -> {
                if (ready.status() != Status.OK) {
                    return completed(TaskResults.<ResolvedContext>copyFailure(ready));
                }
                String parameterError = parameterError(parameters, ready.value().capabilities());
                if (parameterError != null) {
                    return completed(TaskResults.<ResolvedContext>failed(Code.INVALID_ARGUMENT,
                            parameterError));
                }
                return loadShot(query, source.input()).thenCompose(shot -> {
                    if (shot.status() != Status.OK) {
                        return completed(TaskResults.<ResolvedContext>copyFailure(shot));
                    }
                    return loadSelected(query, links, 0, new ArrayList<>()).thenCompose(selected -> {
                        if (selected.status() != Status.OK) {
                            return completed(TaskResults.<ResolvedContext>copyFailure(selected));
                        }
                        return validateOriginal(query, originalFrame).thenCompose(original -> {
                            if (original.status() != Status.OK) {
                                return completed(TaskResults.<ResolvedContext>copyFailure(original));
                            }
                            Result<PromptDraft> prompt = prompts.compose(shot.value(), source, links,
                                    selected.value(), userPrompt);
                            if (prompt.status() != Status.OK) {
                                return completed(TaskResults.<ResolvedContext>copyFailure(prompt));
                            }
                            return completed(TaskResults.ok(new ResolvedContext(shot.value(), links,
                                    selected.value(), prompt.value(), setting, ready.value())));
                        });
                    });
                });
            });
        }).exceptionally(failure -> TaskResults.storageFailure(failure));
    }

    private CompletionStage<Result<Detail>> loadShot(Query query, Ref shot) {
        return assets.detail(query, shot).thenApply(result -> {
            if (result.status() != Status.OK) {
                return TaskResults.copyFailure(result);
            }
            return generationDetail(result.value(), shot, Kind.SHOT, "分镜");
        });
    }

    private CompletionStage<Result<List<Detail>>> loadSelected(Query query, List<Link> links,
                                                               int index, List<Detail> accumulated) {
        if (index == links.size()) {
            return completed(TaskResults.ok(List.copyOf(accumulated)));
        }
        Link link = links.get(index);
        Kind expected = Kind.valueOf(link.use().name());
        return assets.detail(query, link.input()).thenCompose(result -> {
            if (result.status() != Status.OK) {
                return completed(TaskResults.<List<Detail>>copyFailure(result));
            }
            Result<Detail> checked = generationDetail(result.value(), link.input(), expected, "所选设定");
            if (checked.status() != Status.OK) {
                return completed(TaskResults.<List<Detail>>copyFailure(checked));
            }
            var next = new ArrayList<>(accumulated);
            next.add(checked.value());
            return loadSelected(query, links, index + 1, next);
        });
    }

    private CompletionStage<Result<Unit>> validateOriginal(Query query, Ref originalFrame) {
        if (originalFrame == null) {
            return completed(TaskResults.ok(Unit.DONE));
        }
        return assets.detail(query, originalFrame).thenApply(result -> {
            if (result.status() != Status.OK) {
                return TaskResults.copyFailure(result);
            }
            Detail detail = result.value();
            if (detail.kind() != Kind.FRAME || !originalFrame.equals(detail.info().ref())) {
                return TaskResults.failed(Code.INVALID_ARGUMENT, "原画格版本类型不匹配");
            }
            if (detail.info().content() != Access.AVAILABLE
                    || !detail.info().ability().readable()) {
                return TaskResults.failed(Code.RESOURCE_UNREADABLE, "原画格当前不可读");
            }
            return TaskResults.ok(Unit.DONE);
        });
    }

    private static Result<Detail> generationDetail(Detail detail, Ref ref, Kind expected, String label) {
        if (!ref.equals(detail.info().ref())) {
            return TaskResults.failed(Code.STALE_QUERY, label + "版本不匹配");
        }
        if (detail.kind() != expected) {
            return TaskResults.failed(Code.INVALID_ARGUMENT, label + "类型不匹配");
        }
        if (!(detail.content() instanceof TextContent)) {
            return TaskResults.failed(Code.INVALID_ARGUMENT, label + "不是文本资产");
        }
        if (detail.info().content() != Access.AVAILABLE
                || !detail.info().ability().readable() || !detail.info().ability().selectable()) {
            return TaskResults.failed(Code.STATE_CONFLICT, label + "当前不可用于生成");
        }
        return TaskResults.ok(detail);
    }

    private static Result<List<Link>> orderLinks(List<Link> selectedLinks, String sourcePosition) {
        List<Link> ordered = new ArrayList<>();
        Set<String> positions = new HashSet<>();
        for (Link link : selectedLinks) {
            if (link == null) {
                return TaskResults.failed(Code.INVALID_ARGUMENT, "生成上下文含空项");
            }
            if (link.use() != Use.CHARACTER && link.use() != Use.SCENE && link.use() != Use.PROP) {
                return TaskResults.failed(Code.INVALID_ARGUMENT, "只能选择角色、场景或道具文本");
            }
            if (link.position().isBlank() || link.sourceNovel() != null || link.chapterIndex() != null) {
                return TaskResults.failed(Code.INVALID_ARGUMENT, "文字输入需要明确位置，不支持章节出处");
            }
            if (link.position().equals(sourcePosition) || !positions.add(link.position())) {
                return TaskResults.failed(Code.INVALID_ARGUMENT, "生成记录要求分镜、角色、场景和道具的位置互不重复，请核对重名位置");
            }
            ordered.add(link);
        }
        ordered.sort(Comparator.comparingInt(link ->
                link.use() == Use.CHARACTER ? 0 : link.use() == Use.SCENE ? 1 : 2));
        return TaskResults.ok(List.copyOf(ordered));
    }

    private static String parameterError(Parameters parameters, ProviderCapabilities capabilities) {
        if (parameters.count() != null) {
            if (parameters.count() != 1) {
                return "首期一次只允许请求一张图片";
            }
            if (capabilities.requestCount() != Support.YES) {
                return "当前服务尚未核实数量参数";
            }
        }
        if (parameters.width() != null && capabilities.widthHeight() != Support.YES) {
            return "当前服务尚未核实宽高参数";
        }
        if (parameters.aspect() != null && !parameters.aspect().isBlank()
                && capabilities.aspectRatio() != Support.YES) {
            return "当前服务尚未核实画幅参数";
        }
        return null;
    }

    private static String costNotice(ProviderCapabilities capabilities) {
        return switch (capabilities.costReporting()) {
            case YES -> "服务声明可报告费用，实际金额以最终响应为准";
            case NO -> "服务未报告费用，实际扣费以服务账单为准";
            case UNKNOWN -> "费用未知，实际扣费以服务账单为准";
        };
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }
}

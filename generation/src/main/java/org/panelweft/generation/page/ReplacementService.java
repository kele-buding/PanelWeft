package org.panelweft.generation.page;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.Access;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Batch;
import org.panelweft.api.Choice;
import org.panelweft.api.Code;
import org.panelweft.api.Decision;
import org.panelweft.api.DependencyService;
import org.panelweft.api.Detail;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftMark;
import org.panelweft.api.Impact;
import org.panelweft.api.Issue;
import org.panelweft.api.Kind;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Slot;
import org.panelweft.api.SlotChange;
import org.panelweft.api.Status;
import org.panelweft.api.Swap;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Window;
import org.panelweft.api.Write;

/**
 * B-S2-03 replacement workflow over frozen Core ports. Reading hints never writes. A confirmed
 * Swap is frozen at a stable draft sequence; replaceSlots is called only with that same marker.
 * The Core remains the authority for link revisions, issue decisions and the page/history write.
 */
public final class ReplacementService {
    private final AssetQueryService queries;
    private final DependencyService dependencies;
    private final AssetCommandService commands;

    public ReplacementService(AssetQueryService queries, DependencyService dependencies,
                              AssetCommandService commands) {
        this.queries = Objects.requireNonNull(queries, "queries");
        this.dependencies = Objects.requireNonNull(dependencies, "dependencies");
        this.commands = Objects.requireNonNull(commands, "commands");
    }

    public CompletionStage<Result<ReplacementHints>> loadHints(Session session, Ref page) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(page, "page");
        CompletionStage<Result<Detail>> detailStage;
        try {
            detailStage = queries.detail(new Query(session, UUID.randomUUID()), page);
            if (detailStage == null) {
                return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                        "页面详情没有返回结果"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.failed(Code.PERSISTENCE_ERROR, "页面详情读取失败"));
        }
        return detailStage.exceptionally(failure ->
                        PageResults.<Detail>failed(Code.PERSISTENCE_ERROR, "页面详情读取失败"))
                .thenCompose(detailResult -> {
                    if (detailResult.status() != Status.OK) {
                        return completed(PageResults.copyFailure(detailResult));
                    }
                    Detail detail = detailResult.value();
                    if (detail == null || detail.kind() != Kind.PAGE
                            || !(detail.content() instanceof PageLayout layout)
                            || detail.info().content() != Access.AVAILABLE
                            || !detail.info().ability().readable()) {
                        return completed(PageResults.failed(Code.RESOURCE_UNREADABLE,
                                "当前页不可读或不是页面布局"));
                    }
                    try {
                        PageLayoutModel.requireDraft(layout);
                    } catch (IllegalArgumentException invalid) {
                        return completed(PageResults.failed(Code.INVALID_ARGUMENT,
                                "当前页布局无效"));
                    }
                    CompletionStage<Result<Batch<Impact>>> impactStage;
                    try {
                        impactStage = dependencies.impacts(new Window(new Query(
                                session, UUID.randomUUID()), 0, 100, null), page);
                        if (impactStage == null) {
                            return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                                    "页面影响读取没有返回结果"));
                        }
                    } catch (RuntimeException failure) {
                        return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                                "页面影响读取失败"));
                    }
                    return impactStage.exceptionally(failure -> PageResults.failed(
                                    Code.PERSISTENCE_ERROR, "页面影响读取失败"))
                            .thenCompose(impactResult -> {
                                if (impactResult.status() != Status.OK) {
                                    return completed(PageResults.copyFailure(impactResult));
                                }
                                Batch<Impact> batch = impactResult.value();
                                if (batch == null) {
                                    return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                                            "页面影响结果为空"));
                                }
                                List<Impact> impacts = batch.items();
                                LinkedHashSet<AssetId> assets = new LinkedHashSet<>();
                                for (Slot slot : layout.slots()) {
                                    if (slot.frame() != null) {
                                        assets.add(slot.frame().asset());
                                    }
                                }
                                return loadVersions(session, new ArrayList<>(assets), 0,
                                        new LinkedHashMap<>())
                                        .thenApply(versionsResult -> {
                                            if (versionsResult.status() != Status.OK) {
                                                return PageResults
                                                        .<ReplacementHints>copyFailure(versionsResult);
                                            }
                                            try {
                                                return PageResults.ok(IssueHintAssembler.assemble(
                                                        detail, impacts,
                                                        versionsResult.value()));
                                            } catch (RuntimeException invalid) {
                                                return PageResults.<ReplacementHints>failed(
                                                        Code.INVALID_ARGUMENT,
                                                        "页面换图提示数据无效");
                                            }
                                        });
                            });
                });
    }

    private CompletionStage<Result<Map<AssetId, List<VersionInfo>>>> loadVersions(
            Session session, List<AssetId> assets, int index,
            Map<AssetId, List<VersionInfo>> found) {
        if (index >= assets.size()) {
            return completed(PageResults.ok(found));
        }
        AssetId asset = assets.get(index);
        CompletionStage<Result<Batch<VersionInfo>>> versionStage;
        try {
            versionStage = queries.versions(new Window(new Query(session, UUID.randomUUID()),
                    0, 100, null), asset, Purpose.LAYOUT);
            if (versionStage == null) {
                return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                        "画格版本读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.failed(Code.PERSISTENCE_ERROR, "画格版本读取失败"));
        }
        return versionStage.exceptionally(failure -> PageResults.failed(
                        Code.PERSISTENCE_ERROR, "画格版本读取失败"))
                .thenCompose(result -> {
                    if (result.status() != Status.OK) {
                        return completed(PageResults.copyFailure(result));
                    }
                    Batch<VersionInfo> batch = result.value();
                    if (batch == null) {
                        return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                                "画格版本结果为空"));
                    }
                    found.put(asset, List.copyOf(batch.items()));
                    return loadVersions(session, assets, index + 1, found);
                });
    }

    /**
     * Validate one confirmed selection against the loaded actual page and versions. The returned
     * Swap uses the loaded linkRevision; Core still checks it again at replaceSlots time.
     */
    public Result<Swap> buildSwap(ReplacementHints hints, List<SlotChange> selected,
                                  List<Decision> otherDecisions, String sourceNote,
                                  String changeNote) {
        if (hints == null) {
            return invalid("缺少当前页的换图提示");
        }
        if (selected == null || selected.isEmpty()) {
            return invalid("至少选择一个要替换的格位");
        }
        EnumSet<Position> seen = EnumSet.noneOf(Position.class);
        for (SlotChange change : selected) {
            if (change == null || change.position() == null) {
                return invalid("换图格位不能为空");
            }
            if (!seen.add(change.position())) {
                return invalid("同一个格位只能提交一次换图");
            }
            ReplacementHints.PositionHint hint = hints.at(change.position()).orElse(null);
            if (hint == null || hint.actual() == null) {
                return invalid("该格位没有当前实际画格");
            }
            if (!hint.actual().equals(change.original())) {
                return invalid("换图原版必须是该位置当前实际版");
            }
            if (change.replacement().equals(change.original())) {
                return invalid("替换版本必须是与当前实际版不同的已保存版本");
            }
            boolean usable = hint.versions().stream().anyMatch(version ->
                    version.ref().equals(change.replacement())
                            && version.content() == Access.AVAILABLE
                            && version.ability().readable()
                            && version.ability().selectable());
            if (!usable) {
                return invalid("替换版本不是可用的已保存画格版本");
            }
        }
        List<Decision> decisions = otherDecisions == null ? List.of() : otherDecisions;
        Map<UUID, Issue> issueById = IssueHintAssembler.byId(hints.issues());
        Set<UUID> seenIssues = new HashSet<>();
        for (Decision decision : decisions) {
            if (decision == null) {
                return invalid("其他决定不能为空");
            }
            if (!seenIssues.add(decision.issue())) {
                return invalid("同一个原因只能提交一次决定");
            }
            Issue source = issueById.get(decision.issue());
            if (source == null
                    || source.revision() != decision.revision()
                    || !source.output().equals(decision.output())
                    || !source.actual().equals(decision.actual())
                    || !Objects.equals(source.target(), decision.target())) {
                return invalid("其他决定必须完整来自原 Issue 的原依据");
            }
        }
        try {
            return PageResults.ok(new Swap(hints.page(), hints.linkRevision(), selected,
                    decisions, sourceNote, changeNote));
        } catch (RuntimeException invalid) {
            return invalid("换图提交参数无效");
        }
    }

    /** Build a Decision only from the exact Issue revision and its original output/actual/target. */
    public Result<Decision> issueDecision(ReplacementHints hints, UUID issueId, long revision,
                                          Choice choice, String reason) {
        if (hints == null || issueId == null || choice == null || reason == null
                || reason.isBlank()) {
            return invalid("其他决定需要原 Issue、选择与理由");
        }
        Issue source = IssueHintAssembler.byId(hints.issues()).get(issueId);
        if (source == null) {
            return invalid("该原因不属于当前页的 Core 影响");
        }
        if (source.revision() != revision) {
            return PageResults.failed(Code.STATE_CONFLICT, "原 Issue 已更新，请重新读取影响");
        }
        if (source.target() == null) {
            return invalid("该原因没有可提交的原始目标版本");
        }
        try {
            return PageResults.ok(new Decision(source.id(), source.revision(), source.output(),
                    source.actual(), source.target(), choice, reason));
        } catch (RuntimeException invalid) {
            return invalid("其他决定内容无效");
        }
    }

    /** Freeze a validated selection at a fresh stable draft sequence without writing a draft. */
    public Result<ReplacementDraft> freeze(PageDraftCoordinator drafts, ReplacementHints hints,
                                           List<SlotChange> selected, List<Decision> otherDecisions,
                                           String sourceNote, String changeNote) {
        if (drafts == null) {
            return invalid("缺少页面换图草稿会话");
        }
        Result<Swap> built = buildSwap(hints, selected, otherDecisions, sourceNote, changeNote);
        if (built.status() != Status.OK) {
            return PageResults.copyFailure(built);
        }
        DraftMark mark;
        try {
            mark = drafts.beginEdit();
        } catch (IllegalStateException closed) {
            return PageResults.failed(Code.STATE_CONFLICT, "草稿已放弃，不能开始换图");
        }
        return PageResults.ok(new ReplacementDraft(hints, built.value(), mark));
    }

    /** Write a Swap draft at the frozen sequence; no formal page write is made. */
    public CompletionStage<Result<ReplacementDraft>> preview(
            Session session, PageDraftCoordinator drafts, ReplacementHints hints,
            List<SlotChange> selected, List<Decision> otherDecisions, String sourceNote,
            String changeNote) {
        Objects.requireNonNull(session, "session");
        Result<ReplacementDraft> frozen = freeze(drafts, hints, selected, otherDecisions,
                sourceNote, changeNote);
        if (frozen.status() != Status.OK) {
            return completed(PageResults.copyFailure(frozen));
        }
        ReplacementDraft draft = frozen.value();
        CompletionStage<Result<DraftHead>> stored;
        try {
            stored = drafts.store(session, draft.submitted(), draft.swap());
            if (stored == null) {
                return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                        "换图草稿暂存没有返回结果"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.failed(Code.PERSISTENCE_ERROR, "换图草稿暂存失败"));
        }
        return stored.exceptionally(failure -> PageResults.<DraftHead>failed(
                        Code.PERSISTENCE_ERROR, "换图草稿暂存失败"))
                .thenApply(result -> result.status() == Status.OK
                        ? PageResults.ok(draft) : PageResults.copyFailure(result));
    }

    public CompletionStage<Result<Receipt>> commit(Session session, PageDraftCoordinator drafts,
                                                    ReplacementDraft preview,
                                                    OperationId operationId) {
        return commit(session, drafts, preview, operationId, null);
    }

    public CompletionStage<Result<Receipt>> commit(Session session, PageDraftCoordinator drafts,
                                                    ReplacementDraft preview,
                                                    OperationId operationId, UUID step) {
        if (session == null || drafts == null || preview == null || operationId == null) {
            return completed(PageResults.failed(Code.INVALID_ARGUMENT, "换图提交参数不完整"));
        }
        if (drafts.discarded()) {
            return completed(PageResults.failed(Code.STATE_CONFLICT, "换图草稿已放弃"));
        }
        if (!drafts.draftId().equals(preview.submitted().draft())) {
            return completed(PageResults.failed(Code.STATE_CONFLICT,
                    "换图草稿标记不属于当前草稿"));
        }
        if (drafts.localSequence() != preview.submitted().sequence()) {
            return completed(PageResults.failed(Code.STATE_CONFLICT,
                    "换图稿已被更新的输入替代，请重新预览并确认"));
        }
        OpKey expected = new OpKey(session.project(), Action.REPLACE_SLOTS, operationId);
        Write write = new Write(session, operationId, null, preview.submitted(), step);
        CompletionStage<Result<Receipt>> called;
        try {
            called = commands.replaceSlots(write, preview.swap());
            if (called == null) {
                return completed(PageResults.unknown("页面换图没有返回结果，保留原操作号"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.unknown("页面换图结果不明，保留原操作号"));
        }
        return called.handle((result, failure) -> {
                    if (failure != null || result == null) {
                        return PageResults.<Receipt>unknown("页面换图结果未确认，保留原操作号");
                    }
                    return result;
                })
                .thenApply(result -> {
                    if (result.status() != Status.OK) {
                        return result;
                    }
                    Receipt receipt = result.value();
                    if (receipt == null || receipt.key() == null
                            || !expected.equals(receipt.key())) {
                        return PageResults.<Receipt>unknown(
                                "页面换图回执与本次操作不匹配，保留原操作号");
                    }
                    drafts.formalSaveSucceeded(preview.submitted());
                    return result;
                });
    }

    /**
     * Reconcile an UNKNOWN replaceSlots result by the original operation key. It never calls
     * replaceSlots again and only advances the formal draft lower bound on a matching OK receipt.
     */
    public CompletionStage<Result<Receipt>> reconcile(Session session, PageDraftCoordinator drafts,
                                                       ReplacementDraft preview,
                                                       OperationId operationId) {
        if (session == null || drafts == null || preview == null || operationId == null) {
            return completed(PageResults.failed(Code.INVALID_ARGUMENT, "换图核对参数不完整"));
        }
        if (drafts.discarded() || !drafts.draftId().equals(preview.submitted().draft())) {
            return completed(PageResults.failed(Code.STATE_CONFLICT,
                    "换图草稿标记不属于当前草稿"));
        }
        OpKey expected = new OpKey(session.project(), Action.REPLACE_SLOTS, operationId);
        CompletionStage<Result<Lookup>> lookup;
        try {
            lookup = commands.receipt(new Query(session, UUID.randomUUID()), expected);
            if (lookup == null) {
                return completed(PageResults.unknown("换图回执查询没有返回结果，保留原操作号"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.unknown("换图回执查询失败，保留原操作号"));
        }
        return lookup.handle((result, failure) -> {
                    if (failure != null || result == null) {
                        return PageResults.<Result<Lookup>>unknown(
                                "换图回执查询失败，保留原操作号");
                    }
                    return PageResults.ok(result);
                })
                .thenApply(call -> {
                    Result<Lookup> lookupResult = call.value();
                    if (lookupResult.status() != Status.OK || lookupResult.value() == null) {
                        return PageResults.<Receipt>unknown(
                                "换图回执查询失败或查空，保留原操作号");
                    }
                    Lookup found = lookupResult.value();
                    if (!expected.equals(found.key())) {
                        return PageResults.<Receipt>unknown(
                                "换图回执返回了其他操作，保留原操作号");
                    }
                    Result<Receipt> outcome = found.outcome();
                    if (outcome == null) {
                        return PageResults.<Receipt>unknown(
                                "换图回执未决，保留原操作号");
                    }
                    if (outcome.status() != Status.OK) {
                        return PageResults.copyFailure(outcome);
                    }
                    Receipt receipt = outcome.value();
                    if (receipt == null || receipt.key() == null
                            || !expected.equals(receipt.key())) {
                        return PageResults.<Receipt>unknown(
                                "换图回执与本次操作不匹配，保留原操作号");
                    }
                    drafts.formalSaveSucceeded(preview.submitted());
                    return PageResults.ok(receipt);
                });
    }

    private static <T> Result<T> invalid(String message) {
        return PageResults.failed(Code.INVALID_ARGUMENT, message);
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }
}

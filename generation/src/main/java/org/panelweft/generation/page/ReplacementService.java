package org.panelweft.generation.page;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;

import org.panelweft.api.Access;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Choice;
import org.panelweft.api.Code;
import org.panelweft.api.Decision;
import org.panelweft.api.DependencyService;
import org.panelweft.api.Detail;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Impact;
import org.panelweft.api.Issue;
import org.panelweft.api.IssueKind;
import org.panelweft.api.IssueState;
import org.panelweft.api.Kind;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.SlotChange;
import org.panelweft.api.Status;
import org.panelweft.api.Swap;
import org.panelweft.api.VersionInfo;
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
    private record Submission(Write write, Swap swap) {}
    private final ConcurrentHashMap<DraftId, Submission> pending = new ConcurrentHashMap<>();

    public ReplacementService(AssetQueryService queries, DependencyService dependencies,
                              AssetCommandService commands) {
        this.queries = Objects.requireNonNull(queries, "queries");
        this.dependencies = Objects.requireNonNull(dependencies, "dependencies");
        this.commands = Objects.requireNonNull(commands, "commands");
    }

    public CompletionStage<Result<ReplacementHints>> loadHints(Session session, Ref page) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(page, "page");
        Query query = new Query(session, UUID.randomUUID());
        return PageBatches.safe(() -> queries.detail(query, page), "页面详情读取失败").thenCompose(read -> {
            if (read.status() != Status.OK) return completed(PageResults.copyFailure(read));
            Detail detail = read.value();
            if (!page.equals(detail.info().ref()) || !page.equals(detail.info().current())) {
                return completed(PageResults.failed(Code.STATE_CONFLICT, "页面版本已变化，请先核对当前页面"));
            }
            if (detail.kind() != Kind.PAGE || !(detail.content() instanceof PageLayout layout)
                    || detail.info().content() != Access.AVAILABLE || !detail.info().ability().readable()) {
                return completed(PageResults.failed(Code.RESOURCE_UNREADABLE, "当前页不可读或不是页面布局"));
            }
            try {
                PageLayoutModel.requireFormal(layout);
            } catch (IllegalArgumentException invalid) {
                return completed(invalid("当前页布局无效"));
            }
            return PageBatches.<Impact>collect(session, w -> dependencies.impacts(w, page),
                    "页面影响读取失败").thenCompose(impacts -> {
                if (impacts.status() != Status.OK) return completed(PageResults.copyFailure(impacts));
                for (Impact impact : impacts.value()) {
                    if (!page.equals(impact.output()) || impact.causes().stream()
                            .anyMatch(issue -> !page.equals(issue.output()))) {
                        return completed(PageResults.failed(Code.STATE_CONFLICT, "影响清单不属于当前页版"));
                    }
                }
                List<AssetId> assets = layout.slots().stream().map(slot -> slot.frame().asset()).distinct().toList();
                return loadVersions(session, assets, 0, new LinkedHashMap<>()).thenApply(versions ->
                        versions.status() == Status.OK ? PageResults.ok(IssueHintAssembler.assemble(
                                detail, impacts.value(), versions.value()).inSession(session)) : PageResults.copyFailure(versions));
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
        return FrameQueries.versions(queries, session, asset).thenCompose(result -> {
            if (result.status() != Status.OK) return completed(PageResults.copyFailure(result));
            found.put(asset, result.value());
            return loadVersions(session, assets, index + 1, found);
        });
    }

    /** Also allow an explicitly chosen different frame asset. Do not change the original slot. */
    CompletionStage<Result<ReplacementHints>> offerFrame(Session session, ReplacementHints hints,
                                                          Position slot, AssetId asset) {
        if (!session.equals(hints.session())) {
            return completed(PageResults.failed(Code.SESSION_INVALID, "换图依据不属于当前项目会话"));
        }
        var hint = hints.at(slot).orElse(null);
        if (hint == null) return completed(invalid("当前页没有该格位"));
        if (hint.versions().stream().anyMatch(v -> asset.equals(v.ref().asset()))) {
            return completed(PageResults.ok(hints));
        }
        for (var other : hints.positions().values()) {
            var shared = other.versions().stream().filter(v -> asset.equals(v.ref().asset())).toList();
            if (!shared.isEmpty()) {
                var options = new ArrayList<>(hint.versions());
                options.addAll(shared);
                return completed(PageResults.ok(withVersions(hints, hint, options)));
            }
        }
        Query query = new Query(session, UUID.randomUUID());
        return PageBatches.safe(() -> queries.summary(query, asset), "画格摘要读取失败").thenCompose(read -> {
            if (read.status() != Status.OK) return completed(PageResults.copyFailure(read));
            if (read.value().kind() != Kind.FRAME || !asset.equals(read.value().id())) {
                return completed(invalid("所选资产不是正式画格"));
            }
            return FrameQueries.versions(queries, session, asset).thenApply(versions -> {
                if (versions.status() != Status.OK) return PageResults.copyFailure(versions);
                var options = new ArrayList<>(hint.versions());
                options.addAll(versions.value());
                return PageResults.ok(withVersions(hints, hint, options));
            });
        });
    }

    private static ReplacementHints withVersions(ReplacementHints hints, ReplacementHints.PositionHint hint,
                                                  List<VersionInfo> options) {
        var positions = new LinkedHashMap<>(hints.positions());
        positions.put(hint.position(), new ReplacementHints.PositionHint(hint.position(), hint.actual(),
                options, hint.causes()));
        return new ReplacementHints(hints.page(), hints.linkRevision(), hints.layout(),
                hints.issues(), positions, hints.session());
    }

    public CompletionStage<Result<Optional<DraftHead>>> latestSwapDraft(Session session,
            DraftService drafts, Ref page) {
        return PageDraftLookup.latest(drafts, new Query(session, UUID.randomUUID()), page.asset(),
                Swap.class, page).thenApply(result -> result.status() == Status.OK
                ? PageResults.ok(result.value().map(Draft::head)) : PageResults.copyFailure(result));
    }

    /** Recovery never adopts a different page, original frame, replacement version or issue decision. */
    public CompletionStage<Result<ReplacementRecovery>> restore(Session session, DraftService drafts,
                                                                 Ref page, DraftId id) {
        return PageDraftLookup.read(drafts, new Query(session, UUID.randomUUID()), id, page.asset(),
                Swap.class).thenCompose(result -> {
            if (result.status() != Status.OK) return completed(PageResults.copyFailure(result));
            Draft draft = result.value();
            Swap swap = (Swap) draft.edit();
            if (!page.equals(swap.page())) {
                return completed(PageResults.failed(Code.STATE_CONFLICT, "换图草稿基于其他页版，仍保留原稿"));
            }
            CompletionStage<Result<ReplacementHints>> loaded = loadHints(session, page);
            for (SlotChange change : swap.selected()) {
                loaded = loaded.thenCompose(found -> found.status() == Status.OK
                        ? offerFrame(session, found.value(), change.position(), change.replacement().asset())
                        : completed(found));
            }
            return loaded.thenApply(found -> {
                if (found.status() != Status.OK) return PageResults.copyFailure(found);
                ReplacementHints hints = found.value();
                if (swap.linkRevision() != hints.linkRevision()
                        || buildSwap(hints, swap.selected(), swap.otherDecisions(),
                                swap.sourceNote(), swap.changeNote()).status() != Status.OK) {
                    return PageResults.failed(Code.STATE_CONFLICT, "页面依据、画格或影响已变化，请重新预览换图");
                }
                var coordinator = new PageDraftCoordinator(drafts, draft.head(), session, Swap.class);
                return PageResults.ok(new ReplacementRecovery(coordinator,
                        new ReplacementDraft(hints, swap, coordinator.submitMark())));
            });
        });
    }

    private static boolean canDecide(Issue issue) {
        return issue != null && issue.kind() == IssueKind.CHANGED
                && issue.state() != IssueState.KEPT && issue.state() != IssueState.RESOLVED;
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
            if (!canDecide(source) || !source.output().equals(hints.page())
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
        if (!canDecide(source) || !source.output().equals(hints.page())) {
            return invalid("该原因不属于当前页待处理的变更");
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
        if (hints != null && hints.session() != null && !session.equals(hints.session())) {
            return completed(PageResults.failed(Code.SESSION_INVALID, "换图依据不属于当前项目会话"));
        }
        Result<ReplacementDraft> frozen = freeze(drafts, hints == null ? null : hints.inSession(session),
                selected, otherDecisions, sourceNote, changeNote);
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
        if (!session.equals(preview.hints().session())) {
            return completed(PageResults.failed(Code.SESSION_INVALID, "换图预览不属于当前项目会话"));
        }
        if (drafts.discarded() || drafts.formalSequence() > 0
                && drafts.formalSequence() >= preview.submitted().sequence()) {
            return completed(PageResults.failed(Code.STATE_CONFLICT, "换图草稿已放弃或已正式提交"));
        }
        if (!drafts.draftId().equals(preview.submitted().draft())) {
            return completed(PageResults.failed(Code.STATE_CONFLICT,
                    "换图草稿标记不属于当前草稿"));
        }
        if (drafts.localSequence() != preview.submitted().sequence()) {
            return completed(PageResults.failed(Code.STATE_CONFLICT,
                    "换图稿已被更新的输入替代，请重新预览并确认"));
        }
        Write write = new Write(session, operationId, null, preview.submitted(), step);
        Submission submission = new Submission(write, preview.swap());
        if (pending.putIfAbsent(drafts.draftId(), submission) != null) {
            return completed(PageResults.unknown("上次换图结果尚待原操作核对，未再次提交"));
        }
        CompletionStage<Result<Receipt>> called;
        try {
            called = Objects.requireNonNull(commands.replaceSlots(write, preview.swap()));
        } catch (RuntimeException failure) {
            return completed(PageResults.unknown("页面换图结果不明，保留原操作号"));
        }
        return called.handle((result, failure) -> failure != null || result == null
                ? PageResults.unknown("页面换图结果未确认，保留原操作号")
                : finish(drafts, submission, result));
    }

    /** Only a matching original key and draft binding may advance the formal sequence. */
    public CompletionStage<Result<Receipt>> reconcile(Session session, PageDraftCoordinator drafts,
                                                       ReplacementDraft preview, OperationId operationId) {
        if (session == null || drafts == null || preview == null || operationId == null) {
            return completed(PageResults.failed(Code.INVALID_ARGUMENT, "换图核对参数不完整"));
        }
        if (!session.equals(preview.hints().session())) {
            return completed(PageResults.failed(Code.SESSION_INVALID, "换图预览不属于当前项目会话"));
        }
        if (drafts.discarded() || !drafts.draftId().equals(preview.submitted().draft())) {
            return completed(PageResults.failed(Code.STATE_CONFLICT, "换图草稿标记不属于当前草稿"));
        }
        Submission submitted = pending.get(drafts.draftId());
        if (submitted != null && (!submitted.write().id().equals(operationId)
                || !submitted.write().session().equals(session)
                || !submitted.write().submitted().equals(preview.submitted())
                || !submitted.swap().equals(preview.swap()))) {
            return completed(PageResults.unknown("请使用原换图预览和原操作号核对"));
        }
        if (submitted == null && drafts.formalSequence() != preview.submitted().sequence()) {
            return completed(PageResults.unknown("找不到对应换图提交，请核对原操作"));
        }
        OpKey key = new OpKey(session.project(), Action.REPLACE_SLOTS, operationId);
        Submission original = submitted != null ? submitted : new Submission(
                new Write(session, operationId, null, preview.submitted(), null), preview.swap());
        return PageBatches.safe(() -> commands.receipt(new Query(session, UUID.randomUUID()), key),
                "换图回执查询失败").thenApply(result -> {
            if (result.status() != Status.OK || !key.equals(result.value().key())) {
                return PageResults.unknown("换图回执查询失败或返回其他操作，保留原操作号");
            }
            return finish(drafts, original, result.value().outcome());
        });
    }

    private Result<Receipt> finish(PageDraftCoordinator drafts, Submission original, Result<Receipt> result) {
        if (result.status() == Status.UNKNOWN) return result;
        if (result.status() == Status.OK) {
            Receipt receipt = result.value();
            OpKey key = new OpKey(original.write().session().project(), Action.REPLACE_SLOTS, original.write().id());
            if (!key.equals(receipt.key()) || receipt.versions().isEmpty()
                    || !drafts.draftId().equals(receipt.versions().getFirst().local())
                    || !original.swap().page().asset().equals(receipt.versions().getFirst().saved().asset())) {
                return PageResults.unknown("换图回执与本次操作不匹配，保留原操作号");
            }
            drafts.formalSaveSucceeded(original.write().submitted());
        }
        pending.remove(drafts.draftId(), original);
        return result;
    }

    private static <T> Result<T> invalid(String message) {
        return PageResults.failed(Code.INVALID_ARGUMENT, message);
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }
}

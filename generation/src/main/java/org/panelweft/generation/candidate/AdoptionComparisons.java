package org.panelweft.generation.candidate;

import java.util.*;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.*;
import org.panelweft.generation.candidate.CandidateAdoption.Comparison;

import static java.util.concurrent.CompletableFuture.completedFuture;

/** The preflight is advisory. A CHECK always displays the precise revisions observed by Core. */
final class AdoptionComparisons {
    private final AssetQueryService assets;
    private final Session session;

    AdoptionComparisons(AssetQueryService assets, Session session) {
        this.assets = assets;
        this.session = session;
    }

    private Query query() { return new Query(session, UUID.randomUUID()); }

    CompletionStage<List<Comparison>> inspect(GenerationSource source) {
        var refs = new LinkedHashSet<Ref>();
        source.inputs().forEach(link -> refs.add(link.input()));
        if (source.originalFrame() != null) refs.add(source.originalFrame());
        var rows = new ArrayList<Comparison>();
        CompletionStage<Void> reading = completedFuture(null);
        for (var ref : refs) {
            boolean target = ref.equals(source.originalFrame());
            reading = reading.thenCompose(ignored -> assets.detail(query(), ref)
                    .thenCompose(old -> assets.summary(query(), ref.asset()).thenAccept(now -> {
                        var detail = old.value();
                        var summary = now.value();
                        var current = summary == null ? null : summary.current();
                        var name = label(detail, target, ref);
                        var before = number(detail);
                        var after = summary == null ? "—" : "V" + summary.currentVersionNumber();
                        String issue = null;
                        if (summary == null || detail == null) issue = "引用失效或不可用";
                        else if (!summary.active()) issue = "已停用";
                        else if (!detail.info().ability().readable()) issue = "原版本不可读";
                        else if (!summary.ability().readable()) issue = "当前版本不可读";
                        String state = issue == null ? "一致" : issue;
                        if (current != null && !ref.equals(current)) {
                            state = changed(target) + (issue == null ? "" : " · " + issue);
                        }
                        rows.add(new Comparison(ref, current, target, name, before, after, state, issue != null));
                    })));
        }
        return reading.thenApply(ignored -> List.copyOf(rows));
    }

    CompletionStage<List<Comparison>> check(GenerationSource source, Problem problem) {
        var rows = new ArrayList<Comparison>();
        CompletionStage<Void> reading = completedFuture(null);
        for (var change : problem.differences()) {
            var seen = change.seen();
            var current = change.current();
            boolean target = source.originalFrame() != null && source.originalFrame().asset().equals(seen.asset());
            reading = reading.thenCompose(ignored -> detail(seen).thenCompose(old -> detail(current).thenAccept(now ->
                    rows.add(new Comparison(seen, current, target, label(old, target, seen), number(old),
                            number(now), now == null ? "引用不可用" : changed(target), old == null || now == null)))));
        }
        for (var match : problem.matches()) {
            reading = reading.thenCompose(ignored -> detail(match).thenAccept(item -> rows.add(new Comparison(
                    match, match, false, label(item, false, match) + " · " + shortId(match), "—", number(item),
                    "同名画格", item == null))));
        }
        return reading.thenApply(ignored -> List.copyOf(rows));
    }

    private CompletionStage<Detail> detail(Ref ref) {
        return ref == null ? completedFuture(null) : assets.detail(query(), ref).thenApply(Result::value);
    }

    private static String label(Detail item, boolean target, Ref ref) {
        if (item == null) return (target ? "目标画格" : "生成输入") + " · " + shortId(ref);
        String role = target ? "目标画格" : switch (item.kind()) {
            case SHOT -> "分镜";
            case CHARACTER -> "角色";
            case SCENE -> "场景";
            case PROP -> "道具";
            case SCRIPT -> "脚本";
            case IMAGE -> "参考图";
            case FRAME -> "画格";
            default -> "输入";
        };
        return role + " · " + item.name();
    }

    private static String shortId(Ref ref) { return ref.asset().value().toString().substring(0, 8); }
    private static String number(Detail item) { return item == null ? "—" : "V" + item.info().versionNumber(); }
    private static String changed(boolean target) { return target ? "原稿变化" : "输入版本变化"; }
}

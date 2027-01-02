package org.panelweft.core;

import java.util.*;
import org.panelweft.api.*;

import static org.panelweft.core.PlanBuilder.invalid;
import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Captured in one read transaction. issue ids and input positions have no implicit defaults. */
record PlanBasis(GraphSnapshot graph, Map<UUID, Cause> causes, Set<UUID> occupied) {
    record Cause(String output, long revision, IssueState state) {}

    static PlanBasis read() {
        var causes = new HashMap<UUID, Cause>();
        sql().query("SELECT id,output_id,revision,state FROM issue", row ->
                causes.put(UUID.fromString(row.getString(1)), new Cause(row.getString(2), row.getLong(3),
                        IssueState.valueOf(row.getString(4)))));
        var occupied = new HashSet<>(sql().query("SELECT id FROM plan_step", r -> UUID.fromString(r.getString(1))));
        return new PlanBasis(LinkRepository.snapshot(), causes, occupied);
    }

    Result<PlanDraft> preview(List<StepSpec> selection) {
        var result = PlanBuilder.order(selection, graph.dataRevision);
        if (result.status() != Status.OK) return result;
        var bases = new HashMap<UUID, Ref>();
        var targets = new HashSet<AssetId>();
        for (var step : result.value().selected()) {
            UUID id = step.id();
            Ref base = step.base();
            if (occupied.contains(id)) return fail(Code.STATE_CONFLICT);
            if (!targets.add(base.asset())) return invalid(id, "同一目标只能安排一个步骤，请合并待处理原因");
            if (!graph.versions.containsKey(base)) return fail(Code.VERSION_MISSING);
            var asset = graph.assets.get(base.asset());
            if (!base.equals(asset.current())) return stale(base, asset.current());
            if (!asset.active() || !usable(base)) return invalid(id, "目标已停用或不可读，请修复后重新预览");
            boolean allowed = switch (step.work()) {
                case GENERATE -> asset.kind() == Kind.FRAME;
                case REPLACE -> asset.kind() == Kind.PAGE;
                case MANUAL -> asset.kind() != Kind.PAGE && asset.kind() != Kind.CHAPTER && asset.kind() != Kind.IMAGE;
            };
            if (!allowed) return invalid(id, "处理方式与目标类型不符");
            var seen = new HashSet<UUID>();
            for (var issue : step.issues()) {
                var cause = causes.get(issue);
                if (cause == null || !cause.output().equals(LinkRepository.id(base)) || !seen.add(issue)
                        || cause.state() == IssueState.RESOLVED || cause.state() == IssueState.KEPT) {
                    return invalid(id + "/" + issue, "请重新核对本步骤尚待处理的问题");
                }
            }
            var edges = graph.edges(base, Direction.INPUTS);
            if (edges.size() != step.inputs().size()) {
                return invalid(id, "请为每个引用位置选择已有版本或前置步骤");
            }
            int shots = 0;
            boolean replacement = false;
            for (int i = 0; i < edges.size(); i++) {
                var link = edges.get(i).link();
                var input = step.inputs().get(i);
                Ref ref = input.existing() == null ? bases.get(input.predecessor()) : input.existing();
                String position = id + "/" + link.position();
                replacement |= !link.input().equals(input.existing());
                if (!link.input().asset().equals(ref.asset()) || !graph.versions.containsKey(ref)) {
                    return invalid(position, "输入须归属该位置原有资产，请核对版本和前置步骤");
                }
                if (!usable(ref) || !graph.assets.get(ref.asset()).active()
                        && (step.work() == Work.GENERATE || !link.input().equals(ref))) {
                    return invalid(position, "输入不可用，请核对版本、停用状态及原件");
                }
                if (step.work() == Work.GENERATE) {
                    if (link.use() == Use.SOURCE && graph.assets.get(ref.asset()).kind() == Kind.SHOT) shots++;
                    else if (link.use() != Use.CHARACTER && link.use() != Use.SCENE && link.use() != Use.PROP) {
                        return invalid(position, "当前生成只支持正式分镜及角色、场景文本，请改为手改");
                    }
                }
            }
            if (step.work() == Work.GENERATE && shots != 1) return invalid(id, "生成步骤必须明确一个正式分镜");
            if (step.work() == Work.REPLACE && !replacement) {
                return invalid(id + "/slots", "请至少选择一格改用其他版本或等待新稿");
            }
            bases.put(id, base);
        }
        return result;
    }

    private boolean usable(Ref ref) {
        return graph.versions.get(ref).access() == Access.AVAILABLE;
    }

    static <T> Result<T> stale(Ref seen, Ref current) {
        var result = VersionWriter.conflict(seen, current);
        return new Result<>(result.status(), null, result.problem());
    }
}

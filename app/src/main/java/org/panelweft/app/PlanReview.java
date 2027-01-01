package org.panelweft.app;

import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.stream.Collectors;
import org.panelweft.api.*;
import org.panelweft.generation.store.PlanCandidate;
import org.panelweft.generation.workspace.GenerationWorkspace;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.ok;

/** A display snapshot only. Rejection does not alter the Core step or its dependents. */
record PlanReview(Plan plan, Map<TaskId, PlanCandidate> candidates) {
    CandidateId rejected(Step step) {
        var candidate = step.task() == null ? null : candidates.get(step.task());
        return candidate != null && candidate.rejected() ? candidate.id() : null;
    }

    boolean unsynced(Step step) {
        return step.task() != null && step.state() == StepState.RUNNING
                && candidates.containsKey(step.task()) && rejected(step) == null;
    }

    String label(Step step) {
        if (rejected(step) != null) return "候选已拒绝";
        if (unsynced(step)) return "待同步候选";
        if (step.state() == StepState.AWAITING_ACCEPTANCE && step.spec().work() == Work.GENERATE) {
            return step.task() != null && candidates.containsKey(step.task()) ? "等待候选采用" : "待核对原任务";
        }
        return PlanTab.state(step.state());
    }

    String badge() {
        if (plan.ordered().stream().anyMatch(step -> rejected(step) != null)) return "已拒绝 · 需重新规划";
        if (plan.ordered().stream().anyMatch(this::unsynced)) return "候选待同步";
        return plan.ordered().stream().filter(step -> step.state() != StepState.DONE)
                .map(this::label).findFirst().orElse("已完成");
    }

    String summary() {
        if (PlansPanel.completed(plan)) return "全部完成";
        var groups = plan.ordered().stream().filter(s -> s.state() != StepState.DONE)
                .collect(Collectors.groupingBy(this::label, LinkedHashMap::new, Collectors.counting()));
        var labels = new ArrayList<String>();
        var rejected = groups.remove("候选已拒绝");
        if (rejected != null) labels.add("候选已拒绝，需重新规划" + (rejected > 1 ? "（" + rejected + " 项）" : ""));
        groups.forEach((label, count) -> labels.add(label + " " + count));
        return String.join("  ·  ", labels);
    }

    record Reader(ProjectRuntime runtime, GenerationWorkspace studio) {
        private CompletionStage<List<PlanReview>> reviews(Session session, List<Plan> plans) {
            CompletionStage<Map<TaskId, PlanCandidate>> rows = studio == null ? completedFuture(Map.of())
                    : studio.planCandidates(session, plans);
            return rows.thenApply(map -> plans.stream().map(plan -> new PlanReview(plan, map)).toList());
        }

        CompletionStage<Result<PlanReview>> get(Query query, UUID id) {
            return runtime.plans().get(query, id).thenCompose(result -> {
                if (result.status() != Status.OK) return completedFuture(new Result<>(result.status(), null, result.problem()));
                return reviews(query.session(), List.of(result.value())).thenApply(rows -> ok(rows.getFirst()));
            });
        }

        /** OverviewQuery limits the resume list to two. Read only those plans, then one candidate batch. */
        CompletionStage<Result<List<PlanReview>>> overview(Query query, List<UUID> pending) {
            if (pending.isEmpty()) return list(new Window(query, 0, 1, null)).thenApply(reply ->
                    reply.status() == Status.OK ? ok(reply.value().items())
                            : new Result<>(reply.status(), null, reply.problem()));
            CompletionStage<List<Plan>> selected = completedFuture(new ArrayList<>());
            for (var id : pending) {
                selected = selected.thenCombine(runtime.plans().get(query, id), (plans, result) -> {
                    if (result.status() == Status.OK) plans.add(result.value());
                    return plans;
                });
            }
            return selected.thenCompose(plans -> reviews(query.session(), plans)).thenApply(org.panelweft.core.Results::ok);
        }

        CompletionStage<Result<Batch<PlanReview>>> list(Window window) {
            return runtime.plans().list(window).thenCompose(result -> {
                if (result.status() != Status.OK) return completedFuture(new Result<>(result.status(), null, result.problem()));
                var batch = result.value();
                return reviews(window.query().session(), batch.items()).thenApply(rows ->
                        ok(new Batch<>(batch.query(), rows, batch.nextOffset(), batch.revision())));
            });
        }
    }
}

package org.panelweft.generation.store;

import java.util.*;
import org.panelweft.api.*;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Read-only hint for plan displays. Never infer rejection from a task's available count. */
public record PlanCandidate(CandidateId id, boolean rejected) {
    /** One query for one page of Core plans. Only the current, matching, single candidate qualifies. */
    public static Map<TaskId, PlanCandidate> read(Session session, List<Plan> plans) {
        var steps = new HashMap<TaskId, Step>();
        var owners = new HashMap<TaskId, UUID>();
        for (var plan : plans) for (var step : plan.ordered()) {
            if (step.task() == null || step.state() == StepState.DONE || step.spec().work() != Work.GENERATE) continue;
            steps.put(step.task(), step);
            owners.put(step.task(), plan.id());
        }
        if (steps.isEmpty()) return Map.of();

        var params = new ArrayList<String>();
        params.add(session.project().value().toString());
        plans.forEach(plan -> params.add(plan.id().toString()));
        var candidates = new HashMap<TaskId, PlanCandidate>();
        sql().query("""
                SELECT t.task_id,t.plan_id,t.plan_step_id,t.current_attempt_no,
                       t.original_frame_asset_id,t.original_frame_version_id,c.candidate_id,c.state
                  FROM gen_task t
                  JOIN gen_attempt a ON a.task_id=t.task_id AND a.attempt_no=t.current_attempt_no
                       AND a.plan_id=t.plan_id AND a.plan_step_id=t.plan_step_id
                  JOIN gen_candidate c ON c.task_id=a.task_id AND c.attempt_no=a.attempt_no
                 WHERE t.project_id=? AND t.plan_id IN (%s) AND t.state='SUCCEEDED' AND a.phase='CLOSED'
                   AND c.state IN ('AVAILABLE','REJECTED') AND c.ordinal=1
                   AND NOT EXISTS (SELECT 1 FROM gen_candidate x
                       WHERE x.task_id=c.task_id AND x.attempt_no=c.attempt_no AND x.ordinal<>1)
                """.formatted(String.join(",", Collections.nCopies(plans.size(), "?"))), row -> {
            var task = new TaskId(UUID.fromString(row.getString(1)));
            var step = steps.get(task);
            if (step != null && owners.get(task).toString().equals(row.getString(2))
                    && step.spec().id().toString().equals(row.getString(3)) && step.attempt() == row.getInt(4)
                    && step.spec().base().asset().value().toString().equals(row.getString(5))
                    && step.spec().base().version().value().toString().equals(row.getString(6))) {
                candidates.put(task, new PlanCandidate(new CandidateId(UUID.fromString(row.getString(7))),
                        "REJECTED".equals(row.getString(8))));
            }
            return task;
        }, params.toArray());
        return Map.copyOf(candidates);
    }
}

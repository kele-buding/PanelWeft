package org.panelweft.core;

import java.time.Instant;
import java.util.*;
import org.panelweft.api.*;
import org.panelweft.core.WriteCoordinator.Operation;

import static org.panelweft.core.LinkRepository.*;
import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** All statements run in the caller's scoped transaction. No connection escapes. */
final class PlanRepository {
    private PlanRepository() {}

    record Revision(long data, long plans) {
        long list() { return Math.addExact(data, plans); }
    }
    static Revision revision() {
        return sql().query("SELECT data_rev,plan_rev FROM project", r -> new Revision(r.getLong(1), r.getLong(2)))
                .getFirst();
    }

    static void insert(Operation op, UUID plan, PlanDraft draft, PlanBasis basis) {
        sql().update("UPDATE project SET plan_rev=plan_rev+1");
        sql().update("""
                INSERT INTO update_plan(id,created_seq,commit_no,confirmed_rev)
                SELECT ?,?,plan_rev,? FROM project
                """, plan.toString(), op.seq(), draft.revision());
        sql().update("UPDATE operation SET subject_id=? WHERE seq=?", plan.toString(), op.seq());
        int ordinal = 0;
        for (var spec : draft.selected()) {
            var state = spec.inputs().stream().anyMatch(input -> input.predecessor() != null)
                    ? StepState.WAITING : StepState.READY;
            var step = new Step(spec, state, null, null, null, null);
            sql().update("""
                    INSERT INTO plan_step(id,plan_id,ordinal,base_id,base_link_rev,work,state)
                    VALUES(?,?,?,?,?,?,?)
                    """, spec.id().toString(), plan.toString(), ordinal++, id(spec.base()),
                    basis.graph().versions.get(spec.base()).linkRevision(), spec.work().name(), state.name());
            int place = 0;
            for (var input : spec.inputs()) {
                Ref existing = input.existing();
                sql().update("""
                        INSERT INTO step_input(plan_id,step_id,ordinal,existing_id,predecessor_id,
                            existing_link_rev,observed_current) VALUES(?,?,?,?,?,?,?)
                        """, plan.toString(), spec.id().toString(), place++,
                        existing == null ? null : id(existing), string(input.predecessor()),
                        existing == null ? null : basis.graph().versions.get(existing).linkRevision(),
                        existing == null ? null : id(basis.graph().assets.get(existing.asset()).current()));
            }
            place = 0;
            for (var issue : spec.issues()) {
                sql().update("INSERT INTO step_issue(step_id,ordinal,issue_id,issue_rev) VALUES(?,?,?,?)",
                        spec.id().toString(), place++, issue.toString(), basis.causes().get(issue).revision());
            }
            record(0, new Transition(step, null, null), op.seq());
            op.steps().add(step);
        }
    }

    static Result<Instant> created(UUID plan) {
        var rows = sql().query("""
                SELECT r.recorded FROM update_plan p JOIN receipt r ON r.op=p.created_seq WHERE p.id=?
                """, row -> Instant.parse(row.getString(1)), plan.toString());
        return rows.isEmpty() ? fail(Code.STATE_CONFLICT) : ok(rows.getFirst());
    }

    static Result<Batch<Plan>> list(Window window) {
        long rev = revision().list();
        if (window.revision() != null && window.revision() != rev) return fail(Code.STALE_QUERY);
        var ids = sql().query("SELECT id FROM update_plan ORDER BY commit_no DESC,id LIMIT ? OFFSET ?",
                row -> UUID.fromString(row.getString(1)), 1L + window.limit(), window.offset());
        var plans = new ArrayList<Plan>();
        for (var id : ids) {
            if (plans.size() == window.limit()) break;
            plans.add(load(id, null).view());
        }
        Integer next = ids.size() > plans.size() ? Math.addExact(window.offset(), plans.size()) : null;
        return ok(new Batch<>(window.query(), plans, next, rev));
    }

    static UUID owner(UUID step) {
        var rows = sql().query("SELECT plan_id FROM plan_step WHERE id=?",
                r -> UUID.fromString(r.getString(1)), step.toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    static Result<Long> replacementProgress(UUID plan, UUID step, long observed, Ref page,
                                             DraftMark submitted, OpKey key, long origin) {
        var rows = sql().query("""
                SELECT latest.plan_rev FROM operation o
                  JOIN plan_step s ON s.id=o.step_id AND s.work='REPLACE'
                  JOIN update_plan p ON p.id=s.plan_id
                  JOIN asset_version v ON v.id=s.base_id AND v.asset_id=o.asset_id
                  JOIN step_record initial ON initial.step_id=s.id AND initial.plan_rev=(
                    SELECT max(plan_rev) FROM step_record WHERE step_id=s.id AND plan_rev<=?)
                  JOIN step_record latest ON latest.step_id=s.id AND latest.plan_rev=(
                    SELECT max(plan_rev) FROM step_record WHERE step_id=s.id)
                 WHERE o.project_id=? AND o.action='REPLACE_SLOTS' AND o.operation_id=? AND o.status='FAILED'
                   AND o.draft_id=? AND o.edit_seq=? AND s.id=? AND p.id=? AND p.revision=?
                   AND v.asset_id=? AND v.id=?
                   AND initial.state='AWAITING_ACCEPTANCE' AND initial.fact='READY_TO_ACCEPT'
                   AND latest.plan_rev<=p.revision AND latest.state=s.state AND latest.block_kind IS s.block_kind
                """, r -> r.getLong(1), origin, key.project().value().toString(), key.id().value().toString(),
                submitted.draft().value().toString(), submitted.sequence(), step.toString(), plan.toString(),
                observed, page.asset().value().toString(), id(page));
        return rows.size() == 1 ? ok(rows.getFirst()) : fail(Code.STATE_CONFLICT);
    }

    /** A plan revision is shared by every branch. Only the target's own durable records
     * count here, including a PROGRESS message that left the visible state RUNNING. */
    static Result<Unit> unchangedSince(Snapshot plan, Step step, long origin) {
        var id = step.spec().id();
        var rows = sql().query("""
                SELECT plan_rev,fact,state,block_kind,task_id,attempt FROM step_record
                 WHERE step_id=? ORDER BY plan_rev DESC LIMIT 1
                """, r -> {
            if (r.getLong("plan_rev") > origin) {
                return Results.<Unit>fail("PROGRESS".equals(r.getString("fact"))
                        ? Code.STALE_QUERY : Code.STATE_CONFLICT);
            }
            if (!step.state().name().equals(r.getString("state"))
                    || !Objects.equals(string(plan.blocks().get(id)), r.getString("block_kind"))
                    || !Objects.equals(task(step), r.getString("task_id"))
                    || !Objects.equals(step.attempt(), r.getObject("attempt"))) {
                return Results.<Unit>fail(Code.STATE_CONFLICT);
            }
            return ok(Unit.DONE);
        }, id.toString());
        return rows.size() == 1 ? rows.getFirst() : fail(Code.STATE_CONFLICT);
    }

    static boolean bound(UUID step) {
        return !sql().query("SELECT 1 FROM plan_step WHERE id=? AND task_id IS NOT NULL",
                r -> true, step.toString()).isEmpty();
    }

    static boolean noResult(TaskId task) {
        return sql().query("""
                SELECT 1 FROM operation WHERE subject_id=? AND action IN ('ADOPT','RETAIN')
                    AND status IN ('UNKNOWN','OK') LIMIT 1
                """, r -> true, task.value().toString()).isEmpty();
    }

    /** B supplies the fact. Core independently checks its own receipt and exact resource ownership. */
    static boolean available(Feedback feedback) {
        return !candidates(feedback, true).isEmpty();
    }

    private static List<ResourceId> candidates(Feedback feedback, boolean requireReadable) {
        return sql().query("""
                SELECT o.resource_id FROM operation o JOIN resource_hold h ON h.resource_id=o.resource_id
                  AND h.purpose='CANDIDATE' AND h.holder=o.candidate_id
                  JOIN resource r ON r.id=o.resource_id
                 WHERE o.action='RETAIN' AND o.subject_id=? AND o.candidate_attempt=? AND o.status='OK'
                   AND (?=0 OR r.access='AVAILABLE') AND r.retired=0 LIMIT 1
                """, r -> new ResourceId(UUID.fromString(r.getString(1))), feedback.task().value().toString(),
                feedback.attempt(), requireReadable ? 1 : 0);
    }

    /** Collect exact resource identities in the reader. Original bytes are checked after releasing it. */
    static Set<ResourceId> resources(Feedback feedback) {
        var ids = new HashSet<>(sql().query("""
                WITH inputs(id) AS (
                    SELECT base_id FROM plan_step WHERE id=? AND plan_id=?
                    UNION SELECT coalesce(i.existing_id,p.result_id) FROM step_input i
                        LEFT JOIN plan_step p ON i.predecessor_id=p.id WHERE i.step_id=? AND i.plan_id=?
                )
                SELECT v.resource_id FROM inputs i JOIN asset_version v ON v.id=i.id WHERE v.resource_id IS NOT NULL
                """, r -> new ResourceId(UUID.fromString(r.getString(1))),
                feedback.step().toString(), feedback.plan().toString(), feedback.step().toString(), feedback.plan().toString()));
        if (feedback.task() != null && feedback.fact() == Fact.READY_TO_ACCEPT) ids.addAll(candidates(feedback, false));
        return ids;
    }

    enum Block { UPSTREAM, SELF, UNCERTAIN }
    record Transition(Step step, Block block, Fact fact) {}
    record Snapshot(UUID id, long revision, Map<UUID, Step> steps, Map<UUID, Block> blocks,
                    Map<UUID, String> invalid, Map<UUID, Long> resultOps, Map<UUID, Long> links,
                    Map<UUID, Ref> stale) {
        // Navigation and formal writes must use the same exact version at each frozen position.
        Ref resolve(Requirement input) {
            if (input.existing() != null) return input.existing();
            var previous = steps.get(input.predecessor());
            return previous != null && previous.state() == StepState.DONE && resultOps.containsKey(input.predecessor())
                    ? previous.result() : null;
        }

        Plan view() {
            return new Plan(id, revision, StepTransitions.project(this, null).values().stream()
                    .map(Transition::step).toList());
        }
    }

    /** Load the ordered aggregate in set queries, including the exact versions behind pending inputs. */
    static Snapshot load(UUID plan, Long executing) {
        if (plan == null) return null;
        String key = plan.toString();
        var revision = sql().query("SELECT revision FROM update_plan WHERE id=?", r -> r.getLong(1), key);
        if (revision.isEmpty()) return null;
        var issues = new HashMap<UUID, List<UUID>>();
        var inputs = new HashMap<UUID, List<Requirement>>();
        var invalid = new HashMap<UUID, String>();
        var stale = new HashMap<UUID, Ref>();
        var links = new HashMap<UUID, Long>();
        var blocks = new HashMap<UUID, Block>();
        var outputs = new HashMap<UUID, Long>();
        var steps = new LinkedHashMap<UUID, Step>();
        sql().query("""
                SELECT s.step_id,s.issue_id,
                    (s.issue_rev=i.revision OR (s.issue_rev+1=i.revision AND i.kind='CHANGED'
                     AND i.state='RESOLVED' AND EXISTS(
                        SELECT 1 FROM step_input w JOIN plan_step b ON b.id=w.predecessor_id
                          JOIN issue_record t ON t.issue_id=i.id AND t.revision=i.revision
                         WHERE w.step_id=s.step_id AND b.base_id=i.target_id AND b.result_op=t.op)))
                  FROM step_issue s
                  JOIN plan_step p ON p.id=s.step_id JOIN issue i ON i.id=s.issue_id
                 WHERE p.plan_id=? ORDER BY s.step_id,s.ordinal
                """, r -> {
            var step = UUID.fromString(r.getString(1));
            if (!r.getBoolean(3)) invalid.put(step, "问题修订已变化，请重新预览");
            return issues.computeIfAbsent(step, ignored -> new ArrayList<>()).add(UUID.fromString(r.getString(2)));
        }, key);
        sql().query("""
                SELECT i.step_id,i.existing_id,i.predecessor_id,v.asset_id,
                    (v.content_access='AVAILABLE' AND (v.resource_id IS NULL OR r.access='AVAILABLE')
                      AND (v.link_rev=coalesce(i.existing_link_rev,0))
                      AND (a.active=1 OR (l.input_id=i.existing_id AND p.work<>'GENERATE'))
                      AND (a.current_id=coalesce(i.observed_current,b.result_id) OR EXISTS(
                          SELECT 1 FROM plan_step x WHERE x.plan_id=p.plan_id AND x.result_id=a.current_id))) AS valid,
                    l.position
                  FROM step_input i JOIN plan_step p ON i.step_id=p.id
                  LEFT JOIN version_link l ON l.output_id=p.base_id AND l.revision=p.base_link_rev AND l.ordinal=i.ordinal
                  LEFT JOIN plan_step b ON i.predecessor_id=b.id
                  LEFT JOIN asset_version v ON v.id=coalesce(i.existing_id,b.result_id)
                  LEFT JOIN asset a ON a.id=v.asset_id LEFT JOIN resource r ON r.id=v.resource_id
                 WHERE i.plan_id=? ORDER BY i.step_id,i.ordinal
                """, r -> {
            var step = UUID.fromString(r.getString(1));
            boolean waiting = r.getString(4) == null;
            if (!waiting && !r.getBoolean(5)) invalid.put(step, "输入已变化或暂不可读，请核对位置 " + r.getString(6));
            var input = r.getString(2) == null ? new Requirement(null, UUID.fromString(r.getString(3)))
                    : new Requirement(ref(r.getString(4), r.getString(2)), null);
            return inputs.computeIfAbsent(step, ignored -> new ArrayList<>()).add(input);
        }, key);
        sql().query("""
                SELECT p.*,v.asset_id,a.current_id,a.active,v.link_rev,
                       (v.content_access='AVAILABLE' AND (v.resource_id IS NULL OR r.access='AVAILABLE')) AS readable,
                       EXISTS(SELECT 1 FROM operation o WHERE o.step_id=p.id AND o.status='UNKNOWN'
                              AND o.seq IS NOT ?) AS pending
                  FROM plan_step p JOIN asset_version v ON v.id=p.base_id JOIN asset a ON v.asset_id=a.id
                  LEFT JOIN resource r ON r.id=v.resource_id WHERE p.plan_id=? ORDER BY p.ordinal
                """, r -> {
            var step = UUID.fromString(r.getString("id"));
            var base = ref(r.getString("asset_id"), r.getString("base_id"));
            var spec = new StepSpec(step, base, Work.valueOf(r.getString("work")),
                    issues.getOrDefault(step, List.of()), inputs.getOrDefault(step, List.of()));
            var result = r.getString("result_id") == null ? null : ref(r.getString("asset_id"), r.getString("result_id"));
            var task = r.getString("task_id") == null ? null : new TaskId(UUID.fromString(r.getString("task_id")));
            if (r.getString("block_kind") != null) blocks.put(step, Block.valueOf(r.getString("block_kind")));
            if (result != null) outputs.put(step, r.getLong("result_op"));
            links.put(step, r.getLong("base_link_rev"));
            if (!r.getBoolean("active") || !r.getBoolean("readable")) invalid.put(step, "目标已停用或不可读");
            if (!r.getString("current_id").equals(id(base)) || r.getLong("base_link_rev") != r.getLong("link_rev")) {
                stale.put(step, ref(r.getString("asset_id"), r.getString("current_id")));
                invalid.put(step, "目标或引用已变化，请重新预览");
            }
            if (r.getBoolean("pending")) invalid.put(step, "结果未定，请按原操作号核对");
            return steps.put(step, new Step(spec, StepState.valueOf(r.getString("state")), result,
                    task, task == null ? null : r.getInt("attempt"), r.getString("message")));
        }, executing, key);
        return new Snapshot(plan, revision.getFirst(), steps, blocks, invalid, outputs, links, stale);
    }

    static void apply(Snapshot before, List<Transition> changes, Long op) {
        if (changes.isEmpty()) return;
        if (sql().update("UPDATE update_plan SET revision=revision+1 WHERE id=? AND revision=?",
                before.id().toString(), before.revision()) != 1) throw new IllegalStateException("Plan changed");
        sql().update("UPDATE project SET plan_rev=plan_rev+1");
        for (var change : changes) {
            var item = change.step();
            if (sql().update("""
                    UPDATE plan_step SET state=?,result_id=?,result_op=?,block_kind=?,task_id=?,attempt=?,message=?
                     WHERE id=? AND plan_id=? AND state<>'DONE'
                    """, item.state().name(), item.result() == null ? null : id(item.result()),
                    item.result() == null ? null : op, string(change.block()), task(item), item.attempt(), item.message(),
                    item.spec().id().toString(), before.id().toString()) != 1) {
                throw new IllegalStateException("Step changed");
            }
            record(before.revision() + 1, change, op);
        }
    }

    private static String task(Step step) { return step.task() == null ? null : step.task().value().toString(); }
    private static String string(Object value) { return Objects.toString(value, null); }

    private static void record(long revision, Transition change, Long op) {
        var item = change.step();
        sql().update("""
                INSERT INTO step_record(step_id,plan_rev,state,block_kind,fact,op,task_id,attempt,message,at)
                VALUES(?,?,?,?,?,?,?,?,?,?)
                """, item.spec().id().toString(), revision, item.state().name(), string(change.block()),
                string(change.fact()), op, task(item), item.attempt(), item.message(), Instant.now().toString());
    }
}

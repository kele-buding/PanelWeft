package org.panelweft.core;

import java.util.List;
import java.util.UUID;
import org.panelweft.api.*;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

final class PlanSchema {
    private PlanSchema() {}

    static List<String> statements() {
        return List.of("""
                CREATE TABLE update_plan(
                    id TEXT PRIMARY KEY, created_seq INTEGER NOT NULL UNIQUE REFERENCES operation(seq),
                    commit_no INTEGER NOT NULL UNIQUE, confirmed_rev INTEGER NOT NULL CHECK(confirmed_rev>=0),
                    revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0)
                ) STRICT""", """
                CREATE TABLE plan_step(
                    id TEXT PRIMARY KEY, plan_id TEXT NOT NULL REFERENCES update_plan(id),
                    ordinal INTEGER NOT NULL CHECK(ordinal>=0), base_id TEXT NOT NULL REFERENCES asset_version(id),
                    base_link_rev INTEGER NOT NULL CHECK(base_link_rev>=0),
                    work TEXT NOT NULL CHECK(work IN ('MANUAL','GENERATE','REPLACE')),
                    state TEXT NOT NULL CHECK(state IN ('WAITING','READY','RUNNING','AWAITING_ACCEPTANCE','BLOCKED','DONE')),
                    result_id TEXT REFERENCES asset_version(id),
                    result_op INTEGER UNIQUE REFERENCES receipt(op) DEFERRABLE INITIALLY DEFERRED,
                    block_kind TEXT CHECK(block_kind IN ('SELF','UPSTREAM','UNCERTAIN')),
                    task_id TEXT UNIQUE, attempt INTEGER CHECK(attempt>0), message TEXT,
                    UNIQUE(plan_id,id), UNIQUE(plan_id,ordinal), UNIQUE(plan_id,base_id),
                    CHECK((task_id IS NULL)=(attempt IS NULL)),
                    CHECK((state='BLOCKED')=(block_kind IS NOT NULL)),
                    CHECK((state='DONE')=(result_id IS NOT NULL) AND (result_id IS NULL)=(result_op IS NULL))
                ) STRICT""",
                "CREATE INDEX step_state ON plan_step(plan_id,state)",
                "CREATE INDEX operation_step ON operation(step_id,status)", """
                CREATE TABLE step_issue(
                    step_id TEXT NOT NULL REFERENCES plan_step(id), ordinal INTEGER NOT NULL CHECK(ordinal>=0),
                    issue_id TEXT NOT NULL, issue_rev INTEGER NOT NULL,
                    PRIMARY KEY(step_id,ordinal), UNIQUE(step_id,issue_id),
                    FOREIGN KEY(issue_id,issue_rev) REFERENCES issue_record(issue_id,revision)
                ) STRICT""", """
                CREATE TABLE step_input(
                    plan_id TEXT NOT NULL, step_id TEXT NOT NULL, ordinal INTEGER NOT NULL CHECK(ordinal>=0),
                    existing_id TEXT REFERENCES asset_version(id), predecessor_id TEXT,
                    existing_link_rev INTEGER, observed_current TEXT REFERENCES asset_version(id),
                    PRIMARY KEY(step_id,ordinal), CHECK(step_id<>predecessor_id),
                    CHECK((existing_id IS NULL)<>(predecessor_id IS NULL)),
                    CHECK((existing_id IS NULL)=(existing_link_rev IS NULL)),
                    CHECK((existing_id IS NULL)=(observed_current IS NULL)),
                    FOREIGN KEY(plan_id,step_id) REFERENCES plan_step(plan_id,id),
                    FOREIGN KEY(plan_id,predecessor_id) REFERENCES plan_step(plan_id,id)
                ) STRICT""",
                "CREATE INDEX step_successors ON step_input(plan_id,predecessor_id,step_id)", """
                CREATE TABLE step_record(
                    seq INTEGER PRIMARY KEY, step_id TEXT NOT NULL REFERENCES plan_step(id),
                    plan_rev INTEGER NOT NULL CHECK(plan_rev>=0), state TEXT NOT NULL, block_kind TEXT,
                    fact TEXT, op INTEGER REFERENCES operation(seq), task_id TEXT, attempt INTEGER CHECK(attempt>0),
                    message TEXT, at TEXT NOT NULL, UNIQUE(step_id,plan_rev),
                    CHECK((task_id IS NULL)=(attempt IS NULL)), CHECK((state='BLOCKED')=(block_kind IS NOT NULL))
                ) STRICT""",
                "CREATE INDEX step_operation ON step_record(op)");
    }

    /** Check both directions. A committed planned save must be the step's only formal result. */
    static void verify() {
        var invalid = sql().query("""
                SELECT 1 FROM update_plan p JOIN operation o ON o.seq=p.created_seq
                    LEFT JOIN op_object x ON x.op=o.seq AND x.ordinal=0
                 WHERE o.action<>'CREATE_PLAN' OR o.status<>'OK' OR x.object_id IS NOT p.id
                    OR NOT EXISTS(SELECT 1 FROM plan_step s WHERE s.plan_id=p.id)
                UNION ALL
                SELECT 1 FROM step_input i JOIN plan_step a ON a.id=i.step_id
                    JOIN plan_step b ON b.id=i.predecessor_id
                 WHERE b.ordinal>=a.ordinal OR (a.state IN ('RUNNING','DONE','READY','AWAITING_ACCEPTANCE')
                    AND b.state<>'DONE')
                UNION ALL
                SELECT 1 FROM plan_step GROUP BY plan_id HAVING count(*)<>max(ordinal)+1
                UNION ALL
                SELECT 1 FROM step_issue i JOIN plan_step s ON s.id=i.step_id JOIN issue c ON c.id=i.issue_id
                 WHERE c.output_id<>s.base_id
                UNION ALL
                SELECT 1 FROM plan_step s JOIN asset_version b ON b.id=s.base_id
                 WHERE b.link_rev<s.base_link_rev OR (SELECT count(*) FROM step_input i WHERE i.step_id=s.id)
                   <> (SELECT count(*) FROM version_link l WHERE l.output_id=b.id AND l.revision=s.base_link_rev)
                UNION ALL
                SELECT 1 FROM step_input i JOIN plan_step s ON s.id=i.step_id
                    LEFT JOIN plan_step p ON p.id=i.predecessor_id
                    JOIN asset_version v ON v.id=coalesce(i.existing_id,p.base_id)
                    LEFT JOIN version_link source ON source.output_id=s.base_id
                        AND source.revision=s.base_link_rev AND source.ordinal=i.ordinal
                 WHERE source.input_asset_id IS NOT v.asset_id
                    OR (s.state='DONE' AND NOT EXISTS(
                        SELECT 1 FROM version_link saved WHERE saved.output_id=s.result_id AND saved.revision=0
                            AND saved.position=source.position AND saved.use_kind=source.use_kind
                            AND saved.input_id=coalesce(i.existing_id,p.result_id)))
                UNION ALL
                SELECT 1 FROM plan_step s JOIN update_plan p ON p.id=s.plan_id
                    LEFT JOIN step_record t ON t.step_id=s.id AND t.plan_rev=(
                        SELECT max(r.plan_rev) FROM step_record r WHERE r.step_id=s.id)
                 WHERE t.plan_rev>p.revision OR t.state IS NOT s.state OR t.task_id IS NOT s.task_id
                    OR t.attempt IS NOT s.attempt OR t.block_kind IS NOT s.block_kind OR t.message IS NOT s.message
                UNION ALL
                SELECT 1 FROM plan_step s JOIN asset_version v ON v.id=s.base_id
                    JOIN asset_version r ON s.result_id=r.id
                    LEFT JOIN operation o ON o.seq=s.result_op LEFT JOIN receipt a ON a.op=o.seq
                    LEFT JOIN op_binding b ON b.op=o.seq AND b.ordinal=0
                 WHERE o.status IS NOT 'OK' OR o.step_id IS NOT s.id OR a.changed IS NOT 1
                    OR b.version_id IS NOT s.result_id OR v.asset_id<>r.asset_id OR v.id=r.id
                    OR CASE s.work WHEN 'MANUAL' THEN o.action NOT IN ('SAVE_ASSET','SAVE_NOVEL','SAVE_SHOTS')
                        WHEN 'GENERATE' THEN o.action<>'ADOPT' OR s.task_id IS NULL OR s.task_id IS NOT o.subject_id
                            OR s.attempt IS NOT o.candidate_attempt
                        ELSE o.action NOT IN ('SAVE_PAGE','REPLACE_SLOTS') END
                UNION ALL
                SELECT 1 FROM operation o JOIN receipt r ON r.op=o.seq
                    LEFT JOIN plan_step s ON s.id=o.step_id
                 WHERE o.step_id IS NOT NULL AND o.action<>'FEEDBACK' AND r.changed=1 AND s.result_op IS NOT o.seq
                LIMIT 1
                """, row -> true);
        if (!invalid.isEmpty()) throw new IllegalStateException("Inconsistent plan history");
    }

    /** Called only under the exclusive recovery lock after operation, asset and plan verification. */
    static void recover() {
        record Interrupted(long operation, UUID step) {}
        var writes = sql().query("""
                SELECT o.seq,s.id FROM operation o JOIN plan_step s ON o.step_id=s.id
                 WHERE o.phase='ACCEPTED' AND s.state IN ('RUNNING','AWAITING_ACCEPTANCE')
                   AND ((o.basis LIKE 'text-v1:%' AND
                       ((s.work='MANUAL' AND o.action IN ('SAVE_ASSET','SAVE_NOVEL','SAVE_SHOTS'))
                       OR (s.work='REPLACE' AND o.action IN ('SAVE_PAGE','REPLACE_SLOTS'))))
                     OR (o.basis LIKE 'candidate-v1:%' AND o.action='ADOPT' AND s.work='GENERATE'
                       AND o.subject_id=s.task_id AND o.candidate_attempt=s.attempt))
                """, r -> new Interrupted(r.getLong(1), UUID.fromString(r.getString(2))));
        for (var interrupted : writes) {
            UUID id = interrupted.step();
            var snapshot = PlanRepository.load(PlanRepository.owner(id), interrupted.operation());
            var block = StepTransitions.blocked(snapshot.steps().get(id), PlanRepository.Block.SELF,
                    "正式保存已中断，请先核对原回执和稿件，勿重复生成");
            PlanRepository.apply(snapshot, StepTransitions.changes(snapshot, block), interrupted.operation());
        }
        var local = sql().query("""
                SELECT seq FROM operation WHERE phase='ACCEPTED' AND basis LIKE 'text-v1:%'
                  AND (action IN ('CREATE_PLAN','FEEDBACK') OR (step_id IS NOT NULL AND
                    action IN ('SAVE_ASSET','SAVE_NOVEL','SAVE_SHOTS','SAVE_PAGE','REPLACE_SLOTS')))
                """, row -> row.getLong(1));
        for (long op : local) {
            OperationRepository.finish(op, Status.FAILED, Results.fail(Code.PERSISTENCE_ERROR).problem());
        }
    }
}

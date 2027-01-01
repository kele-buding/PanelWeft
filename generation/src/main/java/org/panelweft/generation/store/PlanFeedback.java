package org.panelweft.generation.store;

import java.util.Objects;
import org.panelweft.api.*;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

/**
 * Immutable B-side command bindings only. No copy of Core status, inbox or receipt.
 * STARTED for generation is already fully reconstructible from gen_attempt.
 * An ADOPT/REPLACE_SLOTS failure is routing evidence, never Feedback.saved.
 */
public record PlanFeedback(OperationId id, Feedback body, OpKey basis) {
    static final String SCHEMA = """
            CREATE TABLE gen_plan_feedback(
                project_id TEXT NOT NULL,
                operation_id TEXT NOT NULL,
                plan_id TEXT NOT NULL,
                step_id TEXT NOT NULL,
                expected_revision INTEGER NOT NULL CHECK(expected_revision>=0),
                fact TEXT NOT NULL,
                task_id TEXT,
                attempt_no INTEGER,
                basis_action TEXT,
                basis_id TEXT,
                PRIMARY KEY(project_id,operation_id),
                CHECK((task_id IS NULL)=(attempt_no IS NULL)),
                CHECK((basis_action IS NULL)=(basis_id IS NULL)),
                FOREIGN KEY(task_id,attempt_no) REFERENCES gen_attempt(task_id,attempt_no)
            ) STRICT""";

    public PlanFeedback {
        Objects.requireNonNull(id);
        if (body.message() != null || !Objects.equals(body.saved(), body.fact() == Fact.SAVED ? basis : null)) {
            throw new IllegalArgumentException("Unsupported feedback fields");
        }
    }

    public PlanFeedback latest(Session session) {
        if (basis != null && !basis.project().equals(session.project())) throw new IllegalArgumentException();
        var rows = sql().query("""
                SELECT operation_id,expected_revision FROM gen_plan_feedback
                 WHERE project_id=? AND plan_id=? AND step_id=? AND fact=?
                   AND task_id IS ? AND attempt_no IS ? AND basis_action IS ? AND basis_id IS ?
                 ORDER BY expected_revision DESC LIMIT 1
                """, row -> new PlanFeedback(new OperationId(java.util.UUID.fromString(row.getString(1))),
                new Feedback(body.plan(), body.step(), row.getLong(2), body.fact(), body.task(),
                        body.attempt(), body.saved(), null), basis),
                session.project().value().toString(), body.plan().toString(), body.step().toString(),
                body.fact().name(), body.task() == null ? null : body.task().value().toString(), body.attempt(),
                basis == null ? null : basis.action().name(), basis == null ? null : basis.id().value().toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** Compare the previously checked binding in the same transaction as the READY pointer. */
    public boolean bind(Session session, PlanFeedback previous, AttemptRecord ready) {
        if (!Objects.equals(previous, latest(session))) return false;
        if (ready != null && !PlanAttempts.recordReady(session, ready, id)) return false;
        return sql().update("""
                INSERT INTO gen_plan_feedback(project_id, operation_id, plan_id, step_id, expected_revision,
                    fact, task_id, attempt_no, basis_action, basis_id) VALUES(?,?,?,?,?,?,?,?,?,?)
                """, session.project().value().toString(), id.value().toString(), body.plan().toString(),
                body.step().toString(), body.expectedRevision(), body.fact().name(),
                body.task() == null ? null : body.task().value().toString(), body.attempt(),
                basis == null ? null : basis.action().name(), basis == null ? null : basis.id().value().toString()) == 1;
    }
}

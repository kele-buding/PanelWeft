package org.panelweft.generation.store;

import java.util.UUID;
import org.panelweft.api.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Project transaction only. Feedback keys belong to B. Step state belongs exclusively to Core. */
public final class PlanAttempts {
    private PlanAttempts() {}

    public static TaskId queued(Session session, UUID plan, UUID step) {
        var tasks = sql().query("""
                SELECT task_id FROM gen_task
                 WHERE project_id=? AND plan_id=? AND plan_step_id=? AND state='QUEUED'
                """, row -> new TaskId(UUID.fromString(row.getString(1))),
                session.project().value().toString(), plan.toString(), step.toString());
        if (tasks.size() > 1) throw new IllegalStateException("Duplicate outstanding plan task");
        return tasks.isEmpty() ? null : tasks.getFirst();
    }

    /** Waiting for Core must not occupy the inference slot. Called in the admission transaction. */
    public static void queue(Session session, TaskRecord task) {
        if (sql().update("""
                UPDATE gen_attempt SET phase='PLAN_STARTING'
                 WHERE task_id=? AND attempt_no=1 AND phase='PREPARED' AND plan_step_id=?
                   AND start_feedback_operation_id IS NOT NULL
                   AND task_id IN (SELECT task_id FROM gen_task WHERE project_id=?)
                """, task.taskId().value().toString(), task.planStepId().toString(),
                session.project().value().toString()) != 1) throw new IllegalStateException("Missing plan attempt");
    }

    public static boolean claimStart(Session session, AttemptRecord attempt) {
        return sql().update("""
                UPDATE gen_attempt SET feedback_state='START_REQUESTED'
                 WHERE task_id=? AND attempt_no=? AND phase='PLAN_STARTING' AND feedback_state='NONE'
                   AND start_feedback_operation_id=?
                   AND task_id IN (SELECT task_id FROM gen_task WHERE project_id=?)
                """, attempt.taskId().value().toString(), attempt.attemptNo(),
                attempt.startFeedbackOperationId().value().toString(), session.project().value().toString()) == 1;
    }

    /** Called from Core's writer through the host. A retained image can outlive rejection,
     * so its hold alone is not evidence that this exact attempt still has a usable candidate. */
    public static boolean confirmReady(Write write, Feedback feedback) {
        return !sql().query("""
                SELECT 1 FROM gen_task t
                  JOIN gen_attempt a ON a.task_id=t.task_id AND a.attempt_no=t.current_attempt_no
                  JOIN gen_candidate c ON c.task_id=a.task_id AND c.attempt_no=a.attempt_no
                 WHERE t.project_id=? AND t.task_id=? AND t.current_attempt_no=?
                   AND t.plan_id=? AND t.plan_step_id=? AND t.state='SUCCEEDED'
                   AND a.plan_id=t.plan_id AND a.plan_step_id=t.plan_step_id AND a.phase='CLOSED'
                   AND a.remote_outcome='SUCCEEDED' AND a.delivery_state='READY'
                   AND a.ready_feedback_operation_id=?
                   AND c.ordinal=1 AND c.state='AVAILABLE' AND c.access='AVAILABLE'
                """, row -> true, write.session().project().value().toString(), feedback.task().value().toString(),
                feedback.attempt(), feedback.plan().toString(), feedback.step().toString(),
                write.id().value().toString()).isEmpty();
    }

    public static boolean recordReady(Session session, AttemptRecord attempt, OperationId op) {
        return sql().update("""
                UPDATE gen_attempt SET ready_feedback_operation_id=?, feedback_state='READY_REQUESTED'
                 WHERE task_id=? AND attempt_no=? AND phase='CLOSED' AND plan_step_id=?
                   AND ready_feedback_operation_id IS ?
                   AND task_id IN (SELECT task_id FROM gen_task WHERE project_id=?)
                """, op.value().toString(), attempt.taskId().value().toString(), attempt.attemptNo(),
                attempt.planStepId().toString(), attempt.readyFeedbackOperationId() == null ? null
                        : attempt.readyFeedbackOperationId().value().toString(), session.project().value().toString()) == 1;
    }

    public static boolean prepare(Session session, AttemptRecord attempt) {
        return sql().update("""
                UPDATE gen_attempt SET phase='PREPARED', feedback_state='STARTED'
                 WHERE task_id=? AND attempt_no=? AND phase='PLAN_STARTING' AND feedback_state IN ('START_REQUESTED','STARTED')
                   AND start_feedback_operation_id=?
                   AND task_id IN (SELECT task_id FROM gen_task WHERE project_id=? AND state='QUEUED')
                """, attempt.taskId().value().toString(), attempt.attemptNo(),
                attempt.startFeedbackOperationId().value().toString(), session.project().value().toString()) == 1;
    }
}

package org.panelweft.generation.store;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.CandidateId;
import org.panelweft.api.Endpoint;
import org.panelweft.api.Media;
import org.panelweft.api.Mode;
import org.panelweft.api.OperationId;
import org.panelweft.api.Parameters;
import org.panelweft.api.PreparationId;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;
import org.panelweft.api.Session;
import org.panelweft.api.Support;
import org.panelweft.api.TaskId;
import org.panelweft.api.Use;
import org.panelweft.api.VersionId;
import org.panelweft.generation.api.TaskState;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

/**
 * B-owned persistence. Methods must run inside a {@link org.panelweft.persistence.ProjectTransactions}
 * callback; all SQL is fixed and every caller value is bound. This class never reads or writes
 * Core tables and never opens a connection.
 */
public final class GenerationRepository {

    /** Positions identify business links. One version may serve multiple roles in the frame. */
    public static boolean validInputs(TaskRecord task, List<TaskInputRecord> inputs) {
        if (inputs.isEmpty() || !inputs.getFirst().input().equals(task.shot())) return false;
        var positions = new HashSet<String>();
        for (int i = 0; i < inputs.size(); i++) {
            var input = inputs.get(i);
            if (!task.taskId().equals(input.taskId()) || input.ordinal() != i + 1
                    || (i == 0) != (input.useKind() == Use.SOURCE)
                    || input.position().isBlank() || !positions.add(input.position())) return false;
        }
        return true;
    }

    /**
     * Insert the immutable confirmation aggregate. A duplicate project/operation key (or any
     * conflicting primary key) is rejected without touching existing rows.
     */
    public boolean insertConfirmation(Session session, TaskRecord task, List<TaskInputRecord> inputs,
                                      AttemptRecord attempt) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(inputs, "inputs");
        Objects.requireNonNull(attempt, "attempt");
        if (!task.projectId().equals(session.project())) {
            throw new IllegalArgumentException("task does not belong to the current project");
        }
        if (task.state() != TaskState.QUEUED || task.currentAttemptNo() != 1) {
            throw new IllegalArgumentException("a confirmation starts queued at attempt 1");
        }
        if (attempt.attemptNo() != 1 || !attempt.taskId().equals(task.taskId())
                || attempt.phase() != AttemptRecord.Phase.PREPARED
                || attempt.remoteOutcome() != AttemptRecord.RemoteOutcome.NOT_SENT
                || attempt.deliveryState() != AttemptRecord.DeliveryState.NOT_STARTED
                || !attempt.operationId().equals(task.submitOperationId())
                || !Objects.equals(attempt.planId(), task.planId())
                || !Objects.equals(attempt.planStepId(), task.planStepId())
                || !attempt.confirmedAt().equals(task.confirmedAt())) {
            throw new IllegalArgumentException("invalid first attempt for confirmation");
        }
        if (!validInputs(task, inputs)) {
            throw new IllegalArgumentException("inputs must be ordered, with one source and distinct positions");
        }

        int insertedTask = sql().update("""
                INSERT INTO gen_task(
                    task_id,project_id,submit_operation_id,state,plan_id,plan_step_id,
                    shot_asset_id,shot_version_id,original_frame_asset_id,original_frame_version_id,
                    endpoint_id,endpoint_mode,endpoint_address,endpoint_model,config_revision,prompt,
                    params_count,params_width,params_height,params_aspect,requested_count,
                    available_count,percent,can_query,can_cancel,current_attempt_no,
                    created_at,confirmed_at,updated_at,message
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT DO NOTHING
                """,
                task.taskId().value().toString(), task.projectId().value().toString(),
                task.submitOperationId().value().toString(), task.state().name(),
                uuid(task.planId()), uuid(task.planStepId()),
                task.shot().asset().value().toString(), task.shot().version().value().toString(),
                refAsset(task.originalFrame()), refVersion(task.originalFrame()),
                task.endpoint().id().toString(), task.endpoint().mode().name(),
                task.endpoint().address(), task.endpoint().model(), task.configRevision(),
                task.prompt(), task.parameters().count(), task.parameters().width(),
                task.parameters().height(), task.parameters().aspect(), task.requestedCount(),
                task.availableCount(), task.percent(), task.canQuery().name(),
                task.canCancel().name(), task.currentAttemptNo(),
                task.createdAt().toString(), task.confirmedAt().toString(),
                task.updatedAt().toString(), task.message());
        if (insertedTask == 0) {
            return false;
        }

        for (TaskInputRecord input : inputs) {
            int inserted = sql().update("""
                    INSERT INTO gen_task_input(task_id,ordinal,asset_id,version_id,use_kind,position,note)
                    VALUES(?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                    """,
                    input.taskId().value().toString(), input.ordinal(),
                    input.input().asset().value().toString(),
                    input.input().version().value().toString(),
                    input.useKind().name(), input.position(), input.note());
            if (inserted != 1) {
                throw new IllegalStateException("confirmation input was not inserted");
            }
        }
        if (!insertAttempt(session, attempt)) {
            throw new IllegalStateException("confirmation attempt was not inserted");
        }
        return true;
    }

    /** Insert an additional attempt; attempt 1 normally comes through the confirmation aggregate. */
    public boolean insertAttempt(Session session, AttemptRecord attempt) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(attempt, "attempt");
        requireTask(session, attempt.taskId());
        return sql().update("""
                INSERT INTO gen_attempt(
                    task_id,attempt_no,phase,remote_outcome,delivery_state,operation_id,
                    confirmed_at,started_at,finished_at,external_job_id,retry_of,error_code,
                    message,fetch_failures,plan_id,plan_step_id,plan_revision_seen,
                    start_feedback_operation_id,ready_feedback_operation_id,feedback_state
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                """,
                attempt.taskId().value().toString(), attempt.attemptNo(), attempt.phase().name(),
                attempt.remoteOutcome().name(), attempt.deliveryState().name(),
                attempt.operationId().value().toString(), attempt.confirmedAt().toString(),
                instant(attempt.startedAt()), instant(attempt.finishedAt()), attempt.externalJobId(),
                attempt.retryOf(), attempt.errorCode(), attempt.message(), attempt.fetchFailures(),
                uuid(attempt.planId()), uuid(attempt.planStepId()), attempt.planRevisionSeen(),
                operation(attempt.startFeedbackOperationId()),
                operation(attempt.readyFeedbackOperationId()), attempt.feedbackState()) == 1;
    }

    public TaskRecord findTask(Session session, TaskId taskId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        List<TaskRecord> rows = sql().query("SELECT * FROM gen_task WHERE project_id=? AND task_id=?",
                GenerationRepository::readTask, session.project().value().toString(),
                taskId.value().toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public TaskRecord findTaskByOperation(Session session, OperationId operationId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(operationId, "operationId");
        List<TaskRecord> rows = sql().query(
                "SELECT * FROM gen_task WHERE project_id=? AND submit_operation_id=?",
                GenerationRepository::readTask, session.project().value().toString(),
                operationId.value().toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public List<TaskRecord> listTasks(Session session) {
        Objects.requireNonNull(session, "session");
        return sql().query("SELECT * FROM gen_task WHERE project_id=? ORDER BY updated_at DESC,task_id",
                GenerationRepository::readTask, session.project().value().toString());
    }

    /**
     * Caller holds the same write transaction as insertConfirmation. Compare business inputs,
     * not operation/task IDs or the (mutable) configuration revision. A previously successful
     * paid inference awaiting local delivery must only be recovered, never submitted again.
     * A definitively failed offline registration can be followed by a separate local simulation.
     */
    public TaskId conflictingTask(Session session, TaskRecord proposed, List<TaskInputRecord> inputs) {
        var unresolved = sql().query("""
                SELECT t.* FROM gen_task t
                  LEFT JOIN gen_attempt a ON a.task_id=t.task_id AND a.attempt_no=t.current_attempt_no
                 WHERE t.project_id=? AND (t.state IN ('UNCERTAIN','CANCELLING','RUNNING')
                     OR (t.state='QUEUED' AND t.plan_id IS NOT NULL)
                     OR (t.state='FAILED' AND t.endpoint_mode='REAL' AND a.remote_outcome='SUCCEEDED'))
                """, GenerationRepository::readTask, session.project().value().toString());
        for (var prior : unresolved) {
            if (prior.planId() != null && prior.planId().equals(proposed.planId())
                    && prior.planStepId().equals(proposed.planStepId())) return prior.taskId();
            if (!prior.shot().equals(proposed.shot())
                    || !Objects.equals(prior.originalFrame(), proposed.originalFrame())
                    || !prior.prompt().equals(proposed.prompt())
                    || prior.endpoint().mode() != proposed.endpoint().mode()
                    || !prior.endpoint().model().equals(proposed.endpoint().model())
                    || !sameOutput(prior.parameters(), proposed.parameters())) continue;
            var existing = findInputs(session, prior.taskId());
            if (existing.isEmpty() || !existing.getFirst().input().equals(prior.shot())) {
                throw new IllegalStateException("Missing original generation inputs");
            }
            var versions = existing.stream().map(TaskInputRecord::input).collect(Collectors.toSet());
            if (versions.equals(inputs.stream().map(TaskInputRecord::input)
                    .collect(Collectors.toSet()))) return prior.taskId();
        }
        return null;
    }

    private static boolean sameOutput(Parameters old, Parameters next) {
        // For the single-image wire format an omitted count is one and a blank aspect is omitted.
        return Objects.equals(old.width(), next.width()) && Objects.equals(old.height(), next.height())
                && Objects.equals(Objects.requireNonNullElse(old.count(), 1), Objects.requireNonNullElse(next.count(), 1))
                && Objects.toString(old.aspect(), "").strip().equals(Objects.toString(next.aspect(), "").strip());
    }

    /**
     * A failed GET atomically clears its claim and leaves the candidate EXPECTED with
     * FAILED_RETRYABLE. Taking a new claim atomically restores RETRIEVING. Use only the V1
     * tables on the admission path so projects predating remote delivery can still submit.
     */
    public boolean hasOpenAttempt(Session session) {
        return hasOtherOpenAttempt(session, null);
    }

    public boolean hasOtherOpenAttempt(Session session, TaskId except) {
        Objects.requireNonNull(session, "session");
        return !sql().query("""
                SELECT 1 FROM gen_attempt a JOIN gen_task t ON t.task_id=a.task_id
                 WHERE t.project_id=? AND t.task_id<>? AND a.phase<>'CLOSED'
                   AND NOT (a.phase='PLAN_STARTING' AND t.plan_id IS NOT NULL)
                   AND NOT (a.phase='DELIVERING' AND a.delivery_state='FAILED_RETRYABLE'
                     AND EXISTS (SELECT 1 FROM gen_candidate c
                         WHERE c.task_id=a.task_id AND c.attempt_no=a.attempt_no
                           AND c.state='EXPECTED'))
                 LIMIT 1
                """, row -> 1, session.project().value().toString(),
                except == null ? "" : except.value().toString()).isEmpty();
    }

    public List<TaskInputRecord> findInputs(Session session, TaskId taskId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        return sql().query("""
                SELECT i.task_id,i.ordinal,i.asset_id,i.version_id,i.use_kind,i.position,i.note
                  FROM gen_task_input i JOIN gen_task t ON t.task_id=i.task_id
                 WHERE t.project_id=? AND i.task_id=? ORDER BY i.ordinal
                """, GenerationRepository::readInput, session.project().value().toString(),
                taskId.value().toString());
    }

    public AttemptRecord findAttempt(Session session, TaskId taskId, int attemptNo) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        List<AttemptRecord> rows = sql().query("""
                SELECT a.* FROM gen_attempt a JOIN gen_task t ON t.task_id=a.task_id
                 WHERE t.project_id=? AND a.task_id=? AND a.attempt_no=?
                """, GenerationRepository::readAttempt, session.project().value().toString(),
                taskId.value().toString(), attemptNo);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public List<AttemptRecord> listAttempts(Session session, TaskId taskId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        return sql().query("""
                SELECT a.* FROM gen_attempt a JOIN gen_task t ON t.task_id=a.task_id
                 WHERE t.project_id=? AND a.task_id=? ORDER BY a.attempt_no
                """, GenerationRepository::readAttempt, session.project().value().toString(),
                taskId.value().toString());
    }

    /** Check all ordinals, including an inconsistent call not indexed by the expected intent. */
    public boolean hasDeliveryEvidence(Session session, TaskId task, int number) {
        return !sql().query("""
                SELECT 1 FROM gen_task t WHERE t.project_id=? AND t.task_id=?
                  AND (EXISTS (SELECT 1 FROM gen_call c WHERE c.task_id=t.task_id AND c.attempt_no=?)
                    OR EXISTS (SELECT 1 FROM gen_candidate c WHERE c.task_id=t.task_id AND c.attempt_no=?))
                """, row -> true, session.project().value().toString(), task.value().toString(),
                number, number).isEmpty();
    }

    /** Caller owns the session dispatch lock and has re-read the evidence inside this write. */
    public boolean releasePlanReservation(Session session, AttemptRecord attempt) {
        return sql().update("""
                UPDATE gen_attempt SET phase='PLAN_STARTING'
                 WHERE task_id=? AND attempt_no=? AND operation_id=? AND start_feedback_operation_id=?
                   AND phase='PREPARED' AND feedback_state='STARTED'
                   AND remote_outcome='NOT_SENT' AND delivery_state='NOT_STARTED'
                   AND started_at IS NULL AND finished_at IS NULL AND external_job_id IS NULL
                   AND EXISTS (SELECT 1 FROM gen_task t WHERE t.project_id=? AND t.task_id=gen_attempt.task_id
                        AND t.state='QUEUED' AND t.current_attempt_no=gen_attempt.attempt_no
                        AND t.plan_id=gen_attempt.plan_id AND t.plan_step_id=gen_attempt.plan_step_id)
                   AND NOT EXISTS (SELECT 1 FROM gen_send_intent i WHERE i.task_id=gen_attempt.task_id
                        AND i.attempt_no=gen_attempt.attempt_no)
                """, attempt.taskId().value().toString(), attempt.attemptNo(), attempt.operationId().value().toString(),
                attempt.startFeedbackOperationId().value().toString(), session.project().value().toString()) == 1;
    }

    public boolean insertIntent(Session session, SendIntentRecord intent) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(intent, "intent");
        requireTask(session, intent.taskId());
        return sql().update("""
                INSERT INTO gen_send_intent(
                    intent_id,client_lookup,task_id,attempt_no,call_no,mode,endpoint_id,model,
                    config_revision,payload_digest,state,send_evidence,created_at,
                    dispatch_started_at,confirmed_at,error_code,message
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                """,
                intent.intentId().toString(), intent.clientLookup() ? 1 : 0,
                intent.taskId().value().toString(), intent.attemptNo(), intent.callNo(),
                intent.mode().name(), intent.endpointId().toString(), intent.model(),
                intent.configRevision(), intent.payloadDigest(), intent.state().name(),
                intent.sendEvidence().name(), intent.createdAt().toString(),
                instant(intent.dispatchStartedAt()), instant(intent.confirmedAt()),
                intent.errorCode(), intent.message()) == 1;
    }

    public SendIntentRecord findIntent(Session session, UUID intentId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(intentId, "intentId");
        List<SendIntentRecord> rows = sql().query("""
                SELECT i.* FROM gen_send_intent i JOIN gen_task t ON t.task_id=i.task_id
                 WHERE t.project_id=? AND i.intent_id=?
                """, GenerationRepository::readIntent, session.project().value().toString(),
                intentId.toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public List<SendIntentRecord> listIntents(Session session, TaskId taskId, int attemptNo) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        return sql().query("""
                SELECT i.* FROM gen_send_intent i JOIN gen_task t ON t.task_id=i.task_id
                 WHERE t.project_id=? AND i.task_id=? AND i.attempt_no=? ORDER BY i.call_no
                """, GenerationRepository::readIntent, session.project().value().toString(),
                taskId.value().toString(), attemptNo);
    }

    /** Atomically leave the pre-send state: PREPARED->SENDING, attempt->SENDING, task->RUNNING. */
    public boolean claimSending(Session session, UUID intentId, TaskId taskId, int attemptNo,
                                Instant now) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(intentId, "intentId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(now, "now");
        TaskRecord task = findTask(session, taskId);
        AttemptRecord attempt = findAttempt(session, taskId, attemptNo);
        if (task == null || attempt == null || task.currentAttemptNo() != attemptNo
                || task.state() != TaskState.QUEUED
                || attempt.phase() != AttemptRecord.Phase.PREPARED) {
            return false;
        }
        int claimed = sql().update("""
                UPDATE gen_send_intent SET state='SENDING', dispatch_started_at=?,
                       send_evidence='NOT_STARTED'
                 WHERE intent_id=? AND task_id=? AND attempt_no=? AND state='PREPARED'
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_send_intent.task_id AND t.project_id=?)
                """, instant(now), intentId.toString(), taskId.value().toString(), attemptNo,
                session.project().value().toString());
        if (claimed != 1) {
            return false;
        }
        int attemptUpdated = sql().update("""
                UPDATE gen_attempt SET phase='SENDING', started_at=COALESCE(started_at,?)
                 WHERE task_id=? AND attempt_no=? AND phase='PREPARED'
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_attempt.task_id AND t.project_id=?)
                """, instant(now), taskId.value().toString(), attemptNo,
                session.project().value().toString());
        if (attemptUpdated != 1) {
            throw new IllegalStateException("attempt was not claimable");
        }
        int taskUpdated = sql().update("""
                UPDATE gen_task SET state='RUNNING',updated_at=?,message=?
                 WHERE task_id=? AND project_id=? AND state='QUEUED'
                """, instant(now), "正在执行生成请求", taskId.value().toString(),
                session.project().value().toString());
        if (taskUpdated != 1) {
            throw new IllegalStateException("task was not running");
        }
        return true;
    }

    public boolean updateIntentAfterSend(Session session, UUID intentId,
                                         SendIntentRecord.State expected,
                                         SendIntentRecord.State next,
                                         SendIntentRecord.SendEvidence sendEvidence,
                                         Instant confirmedAt, String errorCode, String message) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(intentId, "intentId");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(next, "next");
        Objects.requireNonNull(sendEvidence, "sendEvidence");
        return sql().update("""
                UPDATE gen_send_intent SET state=?,send_evidence=?,confirmed_at=COALESCE(?,confirmed_at),
                       error_code=?,message=?
                 WHERE intent_id=? AND state=?
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_send_intent.task_id AND t.project_id=?)
                """, next.name(), sendEvidence.name(), instant(confirmedAt), errorCode, message,
                intentId.toString(), expected.name(), session.project().value().toString()) == 1;
    }

    public boolean updateAttemptAfterSend(Session session, TaskId taskId, int attemptNo,
                                          AttemptRecord.Phase expectedPhase,
                                          AttemptRecord.Phase phase,
                                          AttemptRecord.RemoteOutcome remoteOutcome,
                                          AttemptRecord.DeliveryState deliveryState,
                                          Instant finishedAt, String externalJobId,
                                          String errorCode, String message, int fetchFailures) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(expectedPhase, "expectedPhase");
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(remoteOutcome, "remoteOutcome");
        Objects.requireNonNull(deliveryState, "deliveryState");
        return sql().update("""
                UPDATE gen_attempt SET phase=?,remote_outcome=?,delivery_state=?,finished_at=?,
                       external_job_id=?,error_code=?,message=?,fetch_failures=?
                 WHERE task_id=? AND attempt_no=? AND phase=?
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_attempt.task_id AND t.project_id=?)
                """, phase.name(), remoteOutcome.name(), deliveryState.name(), instant(finishedAt),
                externalJobId, errorCode, message, fetchFailures, taskId.value().toString(),
                attemptNo, expectedPhase.name(), session.project().value().toString()) == 1;
    }

    public boolean updateTaskStatus(Session session, TaskId taskId, TaskState expected,
                                    TaskState next, Instant updatedAt, String message) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(next, "next");
        Objects.requireNonNull(updatedAt, "updatedAt");
        return sql().update("""
                UPDATE gen_task SET state=?,updated_at=?,message=?
                 WHERE task_id=? AND project_id=? AND state=?
                """, next.name(), instant(updatedAt), message, taskId.value().toString(),
                session.project().value().toString(), expected.name()) == 1;
    }

    /** Move a task to SUCCEEDED only after its retained candidate is actually available. */
    public boolean markTaskSucceeded(Session session, TaskId taskId, TaskState expected,
                                     Instant updatedAt, int availableCount, Integer percent,
                                     String message) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (availableCount < 0 || percent != null && (percent < 0 || percent > 100)) {
            throw new IllegalArgumentException("invalid task success counters");
        }
        return sql().update("""
                UPDATE gen_task SET state='SUCCEEDED',available_count=?,percent=?,updated_at=?,
                       message=?
                 WHERE task_id=? AND project_id=? AND state=?
                """, availableCount, percent, instant(updatedAt), message,
                taskId.value().toString(), session.project().value().toString(),
                expected.name()) == 1;
    }

    /** Update local delivery state without rewriting the remote-outcome/call evidence. */
    public boolean updateDelivery(Session session, TaskId taskId, int attemptNo,
                                  AttemptRecord.Phase expectedPhase, AttemptRecord.Phase phase,
                                  AttemptRecord.DeliveryState deliveryState, Instant finishedAt,
                                  String errorCode, String message) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(expectedPhase, "expectedPhase");
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(deliveryState, "deliveryState");
        return sql().update("""
                UPDATE gen_attempt SET phase=?,delivery_state=?,finished_at=?,error_code=?,message=?
                 WHERE task_id=? AND attempt_no=? AND phase=?
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_attempt.task_id AND t.project_id=?)
                """, phase.name(), deliveryState.name(), instant(finishedAt), errorCode, message,
                taskId.value().toString(), attemptNo, expectedPhase.name(),
                session.project().value().toString()) == 1;
    }

    public boolean beginCandidateDownload(Session session, CandidateId candidateId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        return sql().update("""
                UPDATE gen_candidate SET state='DOWNLOADING',fetch_attempt_count=fetch_attempt_count+1,
                       last_fetch_error=NULL,revision=revision+1
                 WHERE candidate_id=? AND state='EXPECTED'
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, candidateId.value().toString(), session.project().value().toString()) == 1;
    }

    public boolean recordCandidateBytes(Session session, CandidateId candidateId, String tempRef,
                                        String sha256, long byteSize) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(tempRef, "tempRef");
        Objects.requireNonNull(sha256, "sha256");
        if (byteSize < 0) {
            throw new IllegalArgumentException("negative byte size");
        }
        return sql().update("""
                UPDATE gen_candidate SET temp_ref=?,downloaded_sha256=?,byte_size=?,revision=revision+1
                 WHERE candidate_id=? AND state='DOWNLOADING'
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, tempRef, sha256, byteSize, candidateId.value().toString(),
                session.project().value().toString()) == 1;
    }

    public boolean markCandidateTempReady(Session session, CandidateId candidateId,
                                          String tempRef, String sha256, long byteSize,
                                          String message) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        return sql().update("""
                UPDATE gen_candidate SET state='TEMP_READY',temp_ref=?,downloaded_sha256=?,
                       byte_size=?,message=?,last_fetch_error=NULL,revision=revision+1
                 WHERE candidate_id=? AND state='DOWNLOADING'
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, tempRef, sha256, byteSize, message, candidateId.value().toString(),
                session.project().value().toString()) == 1;
    }

    public boolean markCandidatePreparing(Session session, CandidateRecord expected) {
        return sql().update("""
                UPDATE gen_candidate SET state='PREPARING',preparation_session=?,revision=revision+1
                 WHERE candidate_id=? AND revision=? AND state='TEMP_READY'
                   AND task_id=? AND attempt_no=? AND ordinal=1
                   AND preparation_id IS NULL AND resource_id IS NULL AND retain_operation_id IS NULL
                   AND temp_ref=? AND downloaded_sha256=? AND byte_size=?
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, session.id().value().toString(), expected.candidateId().value().toString(),
                expected.revision(), expected.taskId().value().toString(), expected.attemptNo(),
                expected.tempRef(), expected.downloadedSha256(), expected.byteSize(),
                session.project().value().toString()) == 1;
    }

    /** Only the exclusive recovery coordinator may retire an interrupted claim from an earlier open. */
    public boolean retirePreparationClaim(Session session, CandidateRecord expected) {
        return sql().update("""
                UPDATE gen_candidate SET state='TEMP_READY',preparation_session=NULL,revision=revision+1
                 WHERE candidate_id=? AND revision=? AND state='PREPARING'
                   AND (preparation_session IS NULL OR preparation_session<>?)
                   AND preparation_id IS NULL AND resource_id IS NULL AND retain_operation_id IS NULL
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, expected.candidateId().value().toString(), expected.revision(),
                session.id().value().toString(), session.project().value().toString()) == 1;
    }

    private static final String CLAIM = """
                 WHERE candidate_id=? AND task_id=? AND attempt_no=? AND revision=? AND state='PREPARING'
                   AND preparation_session=? AND preparation_id IS NULL AND retain_operation_id IS NULL
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """;

    public boolean markCandidatePrepared(Session session, CandidateRecord claim,
                                         PreparationId preparationId, ResourceId resourceId,
                                         Media media, int width, int height, Access access,
                                         String message) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("invalid image dimensions");
        return sql().update("""
                UPDATE gen_candidate SET state='RETAIN_PENDING',preparation_id=?,resource_id=?,
                       media=?,width=?,height=?,access=?,message=?,revision=revision+1
                """ + CLAIM, preparationId.value().toString(), resourceId.value().toString(), media.name(),
                width, height, access.name(), message, claim.candidateId().value().toString(),
                claim.taskId().value().toString(), claim.attemptNo(), claim.revision(),
                session.id().value().toString(), session.project().value().toString()) == 1;
    }

    public boolean markCandidatePrepareFailed(Session session, CandidateRecord claim,
                                              boolean unreadable, String errorCode, String message) {
        String next = unreadable ? "UNREADABLE" : "TEMP_READY";
        return sql().update("""
                UPDATE gen_candidate SET state=?,last_fetch_error=?,message=?,revision=revision+1,
                       preparation_session=NULL
                """ + CLAIM, next, errorCode, message, claim.candidateId().value().toString(),
                claim.taskId().value().toString(), claim.attemptNo(), claim.revision(),
                session.id().value().toString(), session.project().value().toString()) == 1;
    }

    public boolean markCandidateUnreadable(Session session, CandidateRecord expected,
                                           String errorCode, String message) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(expected, "expected");
        return sql().update("""
                UPDATE gen_candidate SET state='UNREADABLE',last_fetch_error=?,message=?,
                       revision=revision+1
                 WHERE candidate_id=? AND task_id=? AND attempt_no=? AND state=? AND revision=?
                   AND state IN ('EXPECTED','DOWNLOADING','TEMP_READY')
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, errorCode, message, expected.candidateId().value().toString(),
                expected.taskId().value().toString(), expected.attemptNo(), expected.state().name(),
                expected.revision(), session.project().value().toString()) == 1;
    }

    public boolean insertCall(Session session, CallRecord call) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(call, "call");
        requireTask(session, call.taskId());
        return sql().update("""
                INSERT INTO gen_call(
                    call_id,intent_id,task_id,attempt_no,call_no,mode,endpoint_id,model,
                    sent_evidence,remote_outcome,provider_request_id,http_status,error_code,
                    started_at,remote_ack_at,ended_at,input_tokens,output_tokens,total_tokens,
                    reported_image_count,cost_amount,currency,usage_source
                )
                SELECT ?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?
                  FROM gen_send_intent i
                  JOIN gen_task t ON t.task_id=i.task_id
                 WHERE i.intent_id=? AND i.task_id=? AND i.attempt_no=? AND i.call_no=?
                   AND i.mode=? AND i.endpoint_id=? AND i.model=? AND t.project_id=?
                ON CONFLICT DO NOTHING
                """,
                call.callId().toString(), call.intentId().toString(),
                call.taskId().value().toString(), call.attemptNo(), call.callNo(),
                call.mode().name(), call.endpointId().toString(), call.model(),
                call.sentEvidence().name(), call.remoteOutcome().name(),
                call.providerRequestId(), call.httpStatus(), call.errorCode(),
                call.startedAt().toString(), instant(call.remoteAckAt()), instant(call.endedAt()),
                call.inputTokens(), call.outputTokens(), call.totalTokens(),
                call.reportedImageCount(), decimal(call.costAmount()), call.currency(),
                call.usageSource(),
                call.intentId().toString(), call.taskId().value().toString(),
                call.attemptNo(), call.callNo(), call.mode().name(),
                call.endpointId().toString(), call.model(),
                session.project().value().toString()) == 1;
    }

    public CallRecord findCallByIntent(Session session, UUID intentId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(intentId, "intentId");
        List<CallRecord> rows = sql().query("""
                SELECT c.* FROM gen_call c JOIN gen_task t ON t.task_id=c.task_id
                 WHERE t.project_id=? AND c.intent_id=?
                """, GenerationRepository::readCall, session.project().value().toString(),
                intentId.toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** The current attempt has confirmed-sent evidence and a successful call. */
    public boolean hasSuccessfulResponseEvidence(Session session, TaskId taskId, int attemptNo) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        List<Integer> rows = sql().query("""
                SELECT 1
                  FROM gen_task t
                  JOIN gen_attempt a ON a.task_id=t.task_id AND a.attempt_no=?
                  JOIN gen_send_intent i ON i.task_id=a.task_id AND i.attempt_no=a.attempt_no
                  JOIN gen_call c ON c.intent_id=i.intent_id AND c.task_id=i.task_id
                                AND c.attempt_no=i.attempt_no AND c.call_no=i.call_no
                 WHERE t.task_id=? AND t.current_attempt_no=? AND t.project_id=?
                   AND t.state='RUNNING' AND a.phase IN ('RESPONSE_RECEIVED','DELIVERING')
                   AND a.remote_outcome='SUCCEEDED'
                   AND i.mode=t.endpoint_mode AND i.endpoint_id=t.endpoint_id
                   AND i.model=t.endpoint_model AND i.config_revision=t.config_revision
                   AND c.mode=i.mode AND c.endpoint_id=i.endpoint_id AND c.model=i.model
                   AND i.state='CONFIRMED_SENT'
                   AND i.send_evidence IN ('PROVIDER_RESPONSE','PROVIDER_RECORD')
                   AND c.remote_outcome='SUCCEEDED'
                   AND c.sent_evidence IN ('PROVIDER_RESPONSE','PROVIDER_RECORD')
                 LIMIT 1
                """, row -> 1, attemptNo, taskId.value().toString(), attemptNo,
                session.project().value().toString());
        return !rows.isEmpty();
    }

    public boolean insertCandidate(Session session, CandidateRecord candidate) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidate, "candidate");
        requireTask(session, candidate.taskId());
        return sql().update("""
                INSERT INTO gen_candidate(
                    candidate_id,task_id,attempt_no,ordinal,state,external_item_id,temp_ref,
                    downloaded_sha256,byte_size,fetch_attempt_count,last_fetch_error,media,width,
                    height,access,resource_id,preparation_id,revision,retain_operation_id,
                    adopt_operation_id,adopted_asset_id,adopted_version_id,cleanup_operation_id,
                    created_at,retained_at,adopted_at,cleaned_at,message,preparation_session
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT DO NOTHING
                """,
                candidate.candidateId().value().toString(), candidate.taskId().value().toString(),
                candidate.attemptNo(), candidate.ordinal(), candidate.state().name(),
                candidate.externalItemId(), candidate.tempRef(), candidate.downloadedSha256(),
                candidate.byteSize(), candidate.fetchAttemptCount(), candidate.lastFetchError(),
                candidate.media() == null ? null : candidate.media().name(), candidate.width(),
                candidate.height(), candidate.access() == null ? null : candidate.access().name(),
                uuid(candidate.resourceId() == null ? null : candidate.resourceId().value()),
                uuid(candidate.preparationId() == null ? null : candidate.preparationId().value()),
                candidate.revision(), operation(candidate.retainOperationId()),
                operation(candidate.adoptOperationId()),
                uuid(candidate.adoptedAssetId() == null ? null : candidate.adoptedAssetId().value()),
                uuid(candidate.adoptedVersionId() == null ? null : candidate.adoptedVersionId().value()),
                operation(candidate.cleanupOperationId()), candidate.createdAt().toString(),
                instant(candidate.retainedAt()), instant(candidate.adoptedAt()),
                instant(candidate.cleanedAt()), candidate.message(),
                candidate.preparationId() == null ? null : session.id().value().toString()) == 1;
    }

    public CandidateRecord findCandidate(Session session, CandidateId candidateId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        List<CandidateRecord> rows = sql().query("""
                SELECT c.* FROM gen_candidate c JOIN gen_task t ON t.task_id=c.task_id
                 WHERE t.project_id=? AND c.candidate_id=?
                """, GenerationRepository::readCandidate, session.project().value().toString(),
                candidateId.value().toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public CandidateRecord findCandidate(Session session, TaskId taskId, int attemptNo, int ordinal) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(taskId, "taskId");
        List<CandidateRecord> rows = sql().query("""
                SELECT c.* FROM gen_candidate c JOIN gen_task t ON t.task_id=c.task_id
                 WHERE t.project_id=? AND c.task_id=? AND c.attempt_no=? AND c.ordinal=?
                """, GenerationRepository::readCandidate, session.project().value().toString(),
                taskId.value().toString(), attemptNo, ordinal);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public boolean insertRemoteImage(Session session, RemoteImageRecord reference) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(reference, "reference");
        return sql().update("""
                INSERT INTO gen_remote_image(candidate_id,source_url,media,fetch_attempt_count,
                       last_fetch_error,created_at,fetched_at,fetch_claim)
                SELECT ?,?,?,?,?,?,?,?
                 WHERE EXISTS(SELECT 1 FROM gen_candidate c JOIN gen_task t
                                ON t.task_id=c.task_id
                               WHERE c.candidate_id=? AND t.project_id=?)
                ON CONFLICT DO NOTHING
                """, reference.candidateId().value().toString(), reference.sourceUrl(),
                reference.media().name(), reference.fetchAttemptCount(), reference.lastFetchError(),
                reference.createdAt().toString(), instant(reference.fetchedAt()),
                reference.fetchClaim(),
                reference.candidateId().value().toString(),
                session.project().value().toString()) == 1;
    }

    public RemoteImageRecord findRemoteImage(Session session, CandidateId candidateId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        List<RemoteImageRecord> rows = sql().query("""
                SELECT r.* FROM gen_remote_image r
                  JOIN gen_candidate c ON c.candidate_id=r.candidate_id
                  JOIN gen_task t ON t.task_id=c.task_id
                 WHERE r.candidate_id=? AND t.project_id=?
                """, GenerationRepository::readRemoteImage, candidateId.value().toString(),
                session.project().value().toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public boolean beginRemoteFetch(Session session, CandidateId candidateId, UUID claim) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(claim, "claim");
        return sql().update("""
                UPDATE gen_remote_image SET fetch_attempt_count=fetch_attempt_count+1,
                       last_fetch_error=NULL, fetch_claim=?
                 WHERE candidate_id=?
                   AND fetch_claim IS NULL
                   AND EXISTS(SELECT 1 FROM gen_candidate c JOIN gen_task t
                                ON t.task_id=c.task_id
                               WHERE c.candidate_id=gen_remote_image.candidate_id
                                 AND t.project_id=? AND c.state='EXPECTED'
                                 AND t.current_attempt_no=c.attempt_no)
                """, claim.toString(), candidateId.value().toString(),
                session.project().value().toString()) == 1;
    }

    /**
     * Replace a persisted claim only if it is still exactly the claim that was observed, the
     * candidate is still waiting and the candidate belongs to the current task attempt.
     */
    public boolean takeOverRemoteFetch(Session session, CandidateId candidateId,
                                       UUID previousClaim, UUID claim) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(previousClaim, "previousClaim");
        Objects.requireNonNull(claim, "claim");
        if (previousClaim.equals(claim)) {
            throw new IllegalArgumentException("claim must change on takeover");
        }
        return sql().update("""
                UPDATE gen_remote_image SET fetch_attempt_count=fetch_attempt_count+1,
                       last_fetch_error=NULL, fetch_claim=?
                 WHERE candidate_id=? AND fetch_claim=?
                   AND EXISTS(SELECT 1 FROM gen_candidate c JOIN gen_task t
                                ON t.task_id=c.task_id
                               WHERE c.candidate_id=gen_remote_image.candidate_id
                                 AND t.project_id=? AND c.state='EXPECTED'
                                 AND t.current_attempt_no=c.attempt_no)
                """, claim.toString(), candidateId.value().toString(), previousClaim.toString(),
                session.project().value().toString()) == 1;
    }

    /** The first candidate write of a claimed download must still hold this exact claim. */
    public boolean isCurrentRemoteFetchClaim(Session session, CandidateId candidateId,
                                              UUID claim) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(claim, "claim");
        List<Integer> rows = sql().query("""
                SELECT 1 FROM gen_remote_image r
                  JOIN gen_candidate c ON c.candidate_id=r.candidate_id
                  JOIN gen_task t ON t.task_id=c.task_id
                 WHERE r.candidate_id=? AND r.fetch_claim=?
                   AND t.project_id=? AND c.state='EXPECTED'
                   AND t.current_attempt_no=c.attempt_no
                """, row -> row.getInt(1), candidateId.value().toString(), claim.toString(),
                session.project().value().toString());
        return !rows.isEmpty();
    }

    public boolean markRemoteFetchFailed(Session session, CandidateId candidateId, UUID claim,
                                         String error) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(error, "error");
        return sql().update("""
                UPDATE gen_remote_image SET last_fetch_error=?, fetch_claim=NULL
                 WHERE candidate_id=? AND fetch_claim=?
                   AND EXISTS(SELECT 1 FROM gen_candidate c JOIN gen_task t
                                ON t.task_id=c.task_id
                               WHERE c.candidate_id=gen_remote_image.candidate_id
                                 AND t.project_id=? AND c.state='EXPECTED')
                """, error, candidateId.value().toString(), claim.toString(),
                session.project().value().toString()) == 1;
    }

    public boolean markRemoteFetched(Session session, CandidateId candidateId, UUID claim,
                                     Instant fetchedAt) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(fetchedAt, "fetchedAt");
        return sql().update("""
                UPDATE gen_remote_image SET fetched_at=?,last_fetch_error=NULL,fetch_claim=NULL
                 WHERE candidate_id=? AND fetch_claim=?
                   AND EXISTS(SELECT 1 FROM gen_candidate c JOIN gen_task t
                                ON t.task_id=c.task_id
                               WHERE c.candidate_id=gen_remote_image.candidate_id
                                 AND t.project_id=?)
                """, fetchedAt.toString(), candidateId.value().toString(), claim.toString(),
                session.project().value().toString()) == 1;
    }

    public boolean markRemoteFetched(Session session, CandidateId candidateId, UUID claim,
                                     Instant fetchedAt, CandidateRecord.State expectedState) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(fetchedAt, "fetchedAt");
        Objects.requireNonNull(expectedState, "expectedState");
        return sql().update("""
                UPDATE gen_remote_image SET fetched_at=?,last_fetch_error=NULL,fetch_claim=NULL
                 WHERE candidate_id=? AND fetch_claim=?
                   AND EXISTS(SELECT 1 FROM gen_candidate c JOIN gen_task t
                                ON t.task_id=c.task_id
                               WHERE c.candidate_id=gen_remote_image.candidate_id
                                 AND t.project_id=? AND c.state=?)
                """, fetchedAt.toString(), candidateId.value().toString(), claim.toString(),
                session.project().value().toString(), expectedState.name()) == 1;
    }

    public boolean releaseRemoteFetchClaim(Session session, CandidateId candidateId,
                                           UUID claim) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(claim, "claim");
        return sql().update("""
                UPDATE gen_remote_image SET fetch_claim=NULL
                 WHERE candidate_id=? AND fetch_claim=?
                   AND EXISTS(SELECT 1 FROM gen_candidate c JOIN gen_task t
                                ON t.task_id=c.task_id
                               WHERE c.candidate_id=gen_remote_image.candidate_id
                                 AND t.project_id=?)
                """, candidateId.value().toString(), claim.toString(),
                session.project().value().toString()) == 1;
    }

    public boolean releaseRemoteFetchClaim(Session session, CandidateId candidateId,
                                           UUID claim, CandidateRecord.State expectedState) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(expectedState, "expectedState");
        return sql().update("""
                UPDATE gen_remote_image SET fetch_claim=NULL
                 WHERE candidate_id=? AND fetch_claim=?
                   AND EXISTS(SELECT 1 FROM gen_candidate c JOIN gen_task t
                                ON t.task_id=c.task_id
                               WHERE c.candidate_id=gen_remote_image.candidate_id
                                 AND t.project_id=? AND c.state=?)
                """, candidateId.value().toString(), claim.toString(),
                session.project().value().toString(), expectedState.name()) == 1;
    }

    public boolean clearRemoteFetchClaim(Session session, CandidateId candidateId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        return sql().update("""
                UPDATE gen_remote_image SET fetch_claim=NULL
                 WHERE candidate_id=?
                   AND EXISTS(SELECT 1 FROM gen_candidate c JOIN gen_task t
                                ON t.task_id=c.task_id
                               WHERE c.candidate_id=gen_remote_image.candidate_id
                                 AND t.project_id=?)
                """, candidateId.value().toString(),
                session.project().value().toString()) == 1;
    }

    public boolean markRemoteFetched(Session session, CandidateId candidateId, Instant fetchedAt) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(fetchedAt, "fetchedAt");
        return sql().update("""
                UPDATE gen_remote_image SET fetched_at=?,last_fetch_error=NULL,fetch_claim=NULL
                 WHERE candidate_id=?
                   AND EXISTS(SELECT 1 FROM gen_candidate c JOIN gen_task t
                                ON t.task_id=c.task_id
                               WHERE c.candidate_id=gen_remote_image.candidate_id
                                 AND t.project_id=?)
                """, fetchedAt.toString(), candidateId.value().toString(),
                session.project().value().toString()) == 1;
    }

    public boolean preparationUsedByOtherCandidate(Session session, CandidateId candidateId,
                                                   PreparationId preparationId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(preparationId, "preparationId");
        return !sql().query("""
                SELECT 1 FROM gen_candidate c JOIN gen_task t ON t.task_id=c.task_id
                 WHERE t.project_id=? AND c.preparation_id=? AND c.candidate_id<>?
                 LIMIT 1
                """, row -> 1, session.project().value().toString(),
                preparationId.value().toString(), candidateId.value().toString()).isEmpty();
    }

    /** Find the sole local delivery still holding the execution slot. Never claim a remote request. */
    public CandidateRecord interruptedDelivery(Session session) {
        var rows = sql().query("""
                SELECT c.* FROM gen_candidate c JOIN gen_task t ON t.task_id=c.task_id
                    JOIN gen_attempt a ON a.task_id=c.task_id AND a.attempt_no=c.attempt_no
                WHERE t.project_id=? AND t.current_attempt_no=c.attempt_no AND c.ordinal=1
                  AND a.phase='DELIVERING' AND c.state IN ('TEMP_READY','PREPARING','RETAIN_PENDING')
                LIMIT 2""", GenerationRepository::readCandidate, session.project().value().toString());
        if (rows.size() > 1) throw new IllegalStateException("Multiple interrupted deliveries");
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public UUID preparationOwner(Session session, CandidateRecord expected) {
        var rows = sql().query("""
                SELECT c.preparation_session FROM gen_candidate c JOIN gen_task t ON t.task_id=c.task_id
                 WHERE t.project_id=? AND c.candidate_id=? AND c.revision=? AND c.preparation_session IS NOT NULL
                """, row -> UUID.fromString(row.getString(1)), session.project().value().toString(),
                expected.candidateId().value().toString(), expected.revision());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** Only V1 prepared rows predate the session marker and may need legacy receipt repair. */
    public boolean legacyPreparation(Session session, CandidateId candidate) {
        return !sql().query("""
                SELECT 1 FROM gen_candidate c JOIN gen_task t ON t.task_id=c.task_id
                 WHERE t.project_id=? AND c.candidate_id=? AND c.preparation_id IS NOT NULL
                   AND c.preparation_session IS NULL
                """, row -> 1, session.project().value().toString(), candidate.value().toString()).isEmpty();
    }

    /** Reopen a verified local response only if the prior session never allocated a retain key. */
    public boolean resetUnsubmittedPreparation(Session session, CandidateRecord expected) {
        return sql().update("""
                UPDATE gen_candidate SET state='TEMP_READY', preparation_id=NULL, preparation_session=NULL,
                       resource_id=NULL, revision=revision+1
                 WHERE candidate_id=? AND revision=? AND state='RETAIN_PENDING'
                   AND retain_operation_id IS NULL AND preparation_session IS NOT NULL
                   AND preparation_session<>? AND preparation_id=?
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, expected.candidateId().value().toString(), expected.revision(), session.id().value().toString(),
                expected.preparationId().value().toString(), session.project().value().toString()) == 1;
    }

    /** Core recovers unlocked preparations from older sessions on exclusive open. */
    public boolean preparedHere(Session session, CandidateId candidate, PreparationId preparation) {
        return !sql().query("""
                SELECT 1 FROM gen_candidate c JOIN gen_task t ON t.task_id=c.task_id
                 WHERE t.project_id=? AND c.candidate_id=? AND c.preparation_id=?
                   AND c.preparation_session=?
                """, row -> 1, session.project().value().toString(), candidate.value().toString(),
                preparation.value().toString(), session.id().value().toString()).isEmpty();
    }

    /** Persist the retain operation before calling CandidateService; it is the replay key. */
    public boolean setRetainOperation(Session session, CandidateId candidateId,
                                      OperationId operationId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(operationId, "operationId");
        return sql().update("""
                UPDATE gen_candidate SET retain_operation_id=?,revision=revision+1
                 WHERE candidate_id=? AND state='RETAIN_PENDING'
                   AND retain_operation_id IS NULL
                   AND resource_id IS NOT NULL AND preparation_id IS NOT NULL
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, operationId.value().toString(), candidateId.value().toString(),
                session.project().value().toString()) == 1;
    }

    public boolean markCandidateAvailable(Session session, CandidateId candidateId,
                                          OperationId retainOperationId, Instant retainedAt,
                                          String message) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(retainOperationId, "retainOperationId");
        Objects.requireNonNull(retainedAt, "retainedAt");
        return sql().update("""
                UPDATE gen_candidate SET state='AVAILABLE',retained_at=?,message=?,
                       revision=revision+1
                 WHERE candidate_id=? AND state='RETAIN_PENDING'
                   AND retain_operation_id=? AND resource_id IS NOT NULL
                   AND preparation_id IS NOT NULL
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, retainedAt.toString(), message, candidateId.value().toString(),
                retainOperationId.value().toString(),
                session.project().value().toString()) == 1;
    }

    /** Keep the host, path and attempt evidence. A rollback also restores the recovery URL. */
    public void retireDownloadQuery(Session session, CandidateId candidateId) {
        sql().update("""
                UPDATE gen_remote_image SET source_url=substr(source_url,1,instr(source_url,'?')-1)
                 WHERE candidate_id=? AND instr(source_url,'?')>1
                   AND EXISTS(SELECT 1 FROM gen_candidate c JOIN gen_task t ON t.task_id=c.task_id
                               WHERE c.candidate_id=gen_remote_image.candidate_id
                                 AND t.project_id=? AND c.state='AVAILABLE' AND t.state='SUCCEEDED')
                """, candidateId.value().toString(), session.project().value().toString());
    }

    /**
     * Lock one AVAILABLE candidate for this adoption attempt inside the caller's transaction.
     * adopt_operation_id is only a transaction-visible marker until link moves the candidate to
     * ADOPTED in the same Core transaction; a rollback leaves no persistent ADOPTING state.
     */
    public boolean lockCandidateAdoption(Session session, CandidateId candidateId,
                                         long expectedRevision, OperationId operationId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(operationId, "operationId");
        return sql().update("""
                UPDATE gen_candidate SET adopt_operation_id=?, revision=revision+1
                 WHERE candidate_id=? AND state='AVAILABLE' AND revision=?
                   AND adopt_operation_id IS NULL AND access='AVAILABLE'
                   AND resource_id IS NOT NULL AND retained_at IS NOT NULL
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, operationId.value().toString(), candidateId.value().toString(),
                expectedRevision, session.project().value().toString()) == 1;
    }

    /**
     * Finish adoption in the same transaction as Core's formal version and receipt. The
     * candidate must still be AVAILABLE and carry exactly this adoption operation marker.
     */
    public boolean linkCandidateAdoption(Session session, CandidateId candidateId,
                                         OperationId operationId, Ref frame, Instant adoptedAt,
                                         String message) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(adoptedAt, "adoptedAt");
        Objects.requireNonNull(message, "message");
        return sql().update("""
                UPDATE gen_candidate SET state='ADOPTED',adopted_asset_id=?,
                       adopted_version_id=?,adopted_at=?,message=?,revision=revision+1
                 WHERE candidate_id=? AND state='AVAILABLE' AND adopt_operation_id=?
                   AND access='AVAILABLE' AND resource_id IS NOT NULL
                   AND adopted_asset_id IS NULL AND adopted_version_id IS NULL
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, frame.asset().value().toString(), frame.version().value().toString(),
                adoptedAt.toString(), message, candidateId.value().toString(),
                operationId.value().toString(), session.project().value().toString()) == 1;
    }

    /** User chose not to use a candidate; this only marks review, never deletes history. */
    public boolean markCandidateRejected(Session session, CandidateId candidateId,
                                         long expectedRevision, String message) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        return sql().update("""
                UPDATE gen_candidate SET state='REJECTED',message=?,revision=revision+1
                 WHERE candidate_id=? AND state='AVAILABLE' AND revision=?
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, message, candidateId.value().toString(), expectedRevision,
                session.project().value().toString()) == 1;
    }

    public boolean markCandidateRetainFailed(Session session, CandidateId candidateId,
                                             OperationId operationId, String errorCode,
                                             String message) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(errorCode, "errorCode");
        Objects.requireNonNull(message, "message");
        return sql().update("""
                UPDATE gen_candidate SET state='RETAIN_FAILED',last_fetch_error=?,
                       message=?,revision=revision+1
                 WHERE candidate_id=? AND state='RETAIN_PENDING'
                   AND retain_operation_id=?
                   AND EXISTS(SELECT 1 FROM gen_task t
                              WHERE t.task_id=gen_candidate.task_id AND t.project_id=?)
                """, errorCode, message, candidateId.value().toString(),
                operationId.value().toString(), session.project().value().toString()) == 1;
    }

    private TaskRecord requireTask(Session session, TaskId taskId) {
        TaskRecord task = findTask(session, taskId);
        if (task == null) {
            throw new IllegalArgumentException("task does not belong to the current project");
        }
        return task;
    }

    private static TaskRecord readTask(ResultSet row) throws SQLException {
        return new TaskRecord(
                new TaskId(UUID.fromString(row.getString("task_id"))),
                new ProjectId(UUID.fromString(row.getString("project_id"))),
                new OperationId(UUID.fromString(row.getString("submit_operation_id"))),
                TaskState.valueOf(row.getString("state")),
                nullableUuid(row, "plan_id"),
                nullableUuid(row, "plan_step_id"),
                new Ref(new AssetId(UUID.fromString(row.getString("shot_asset_id"))),
                        new VersionId(UUID.fromString(row.getString("shot_version_id")))),
                readRef(row, "original_frame_asset_id", "original_frame_version_id"),
                new Endpoint(UUID.fromString(row.getString("endpoint_id")),
                        Mode.valueOf(row.getString("endpoint_mode")),
                        row.getString("endpoint_address"), row.getString("endpoint_model")),
                row.getLong("config_revision"),
                row.getString("prompt"),
                new Parameters(nullableInt(row, "params_count"), nullableInt(row, "params_width"),
                        nullableInt(row, "params_height"), row.getString("params_aspect")),
                nullableInt(row, "requested_count"),
                row.getInt("available_count"),
                nullableInt(row, "percent"),
                Support.valueOf(row.getString("can_query")),
                Support.valueOf(row.getString("can_cancel")),
                row.getInt("current_attempt_no"),
                Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("confirmed_at")),
                Instant.parse(row.getString("updated_at")),
                row.getString("message"));
    }

    private static TaskInputRecord readInput(ResultSet row) throws SQLException {
        return new TaskInputRecord(
                new TaskId(UUID.fromString(row.getString("task_id"))),
                row.getInt("ordinal"),
                new Ref(new AssetId(UUID.fromString(row.getString("asset_id"))),
                        new VersionId(UUID.fromString(row.getString("version_id")))),
                Use.valueOf(row.getString("use_kind")),
                row.getString("position"), row.getString("note"));
    }

    private static AttemptRecord readAttempt(ResultSet row) throws SQLException {
        return new AttemptRecord(
                new TaskId(UUID.fromString(row.getString("task_id"))),
                row.getInt("attempt_no"),
                AttemptRecord.Phase.valueOf(row.getString("phase")),
                AttemptRecord.RemoteOutcome.valueOf(row.getString("remote_outcome")),
                AttemptRecord.DeliveryState.valueOf(row.getString("delivery_state")),
                new OperationId(UUID.fromString(row.getString("operation_id"))),
                Instant.parse(row.getString("confirmed_at")),
                nullableInstant(row, "started_at"),
                nullableInstant(row, "finished_at"),
                row.getString("external_job_id"), nullableInt(row, "retry_of"),
                row.getString("error_code"), row.getString("message"),
                row.getInt("fetch_failures"),
                nullableUuid(row, "plan_id"),
                nullableUuid(row, "plan_step_id"),
                nullableLong(row, "plan_revision_seen"),
                nullableOperation(row, "start_feedback_operation_id"),
                nullableOperation(row, "ready_feedback_operation_id"),
                row.getString("feedback_state"));
    }

    private static SendIntentRecord readIntent(ResultSet row) throws SQLException {
        return new SendIntentRecord(
                UUID.fromString(row.getString("intent_id")),
                row.getInt("client_lookup") == 1,
                new TaskId(UUID.fromString(row.getString("task_id"))),
                row.getInt("attempt_no"), row.getInt("call_no"),
                Mode.valueOf(row.getString("mode")),
                UUID.fromString(row.getString("endpoint_id")),
                row.getString("model"), row.getLong("config_revision"),
                row.getString("payload_digest"),
                SendIntentRecord.State.valueOf(row.getString("state")),
                SendIntentRecord.SendEvidence.valueOf(row.getString("send_evidence")),
                Instant.parse(row.getString("created_at")),
                nullableInstant(row, "dispatch_started_at"),
                nullableInstant(row, "confirmed_at"),
                row.getString("error_code"), row.getString("message"));
    }

    private static CallRecord readCall(ResultSet row) throws SQLException {
        String cost = row.getString("cost_amount");
        return new CallRecord(
                UUID.fromString(row.getString("call_id")),
                UUID.fromString(row.getString("intent_id")),
                new TaskId(UUID.fromString(row.getString("task_id"))),
                row.getInt("attempt_no"), row.getInt("call_no"),
                Mode.valueOf(row.getString("mode")),
                UUID.fromString(row.getString("endpoint_id")),
                row.getString("model"),
                SendIntentRecord.SendEvidence.valueOf(row.getString("sent_evidence")),
                AttemptRecord.RemoteOutcome.valueOf(row.getString("remote_outcome")),
                row.getString("provider_request_id"),
                nullableInt(row, "http_status"), row.getString("error_code"),
                Instant.parse(row.getString("started_at")),
                nullableInstant(row, "remote_ack_at"), nullableInstant(row, "ended_at"),
                nullableInt(row, "input_tokens"), nullableInt(row, "output_tokens"),
                nullableInt(row, "total_tokens"), nullableInt(row, "reported_image_count"),
                cost == null ? null : new BigDecimal(cost), row.getString("currency"),
                row.getString("usage_source"));
    }

    private static CandidateRecord readCandidate(ResultSet row) throws SQLException {
        String media = row.getString("media");
        String access = row.getString("access");
        return new CandidateRecord(
                new CandidateId(UUID.fromString(row.getString("candidate_id"))),
                new TaskId(UUID.fromString(row.getString("task_id"))),
                row.getInt("attempt_no"), row.getInt("ordinal"),
                CandidateRecord.State.valueOf(row.getString("state")),
                row.getString("external_item_id"), row.getString("temp_ref"),
                row.getString("downloaded_sha256"), nullableLong(row, "byte_size"),
                row.getInt("fetch_attempt_count"), row.getString("last_fetch_error"),
                media == null ? null : Media.valueOf(media),
                nullableInt(row, "width"), nullableInt(row, "height"),
                access == null ? null : Access.valueOf(access),
                nullableResource(row, "resource_id"),
                nullablePreparation(row, "preparation_id"),
                row.getLong("revision"),
                nullableOperation(row, "retain_operation_id"),
                nullableOperation(row, "adopt_operation_id"),
                nullableAsset(row, "adopted_asset_id"),
                nullableVersion(row, "adopted_version_id"),
                nullableOperation(row, "cleanup_operation_id"),
                Instant.parse(row.getString("created_at")),
                nullableInstant(row, "retained_at"), nullableInstant(row, "adopted_at"),
                nullableInstant(row, "cleaned_at"), row.getString("message"));
    }

    private static RemoteImageRecord readRemoteImage(ResultSet row) throws SQLException {
        return new RemoteImageRecord(
                new CandidateId(UUID.fromString(row.getString("candidate_id"))),
                row.getString("source_url"), Media.valueOf(row.getString("media")),
                row.getInt("fetch_attempt_count"), row.getString("last_fetch_error"),
                Instant.parse(row.getString("created_at")), nullableInstant(row, "fetched_at"),
                row.getString("fetch_claim"));
    }

    private static Ref readRef(ResultSet row, String asset, String version) throws SQLException {
        String assetId = row.getString(asset);
        if (assetId == null) {
            return null;
        }
        return new Ref(new AssetId(UUID.fromString(assetId)), new VersionId(UUID.fromString(
                row.getString(version))));
    }

    private static UUID nullableUuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static Instant nullableInstant(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : Instant.parse(value);
    }

    private static Integer nullableInt(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }

    private static Long nullableLong(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }

    private static OperationId nullableOperation(ResultSet row, String column) throws SQLException {
        UUID id = nullableUuid(row, column);
        return id == null ? null : new OperationId(id);
    }

    private static ResourceId nullableResource(ResultSet row, String column) throws SQLException {
        UUID id = nullableUuid(row, column);
        return id == null ? null : new ResourceId(id);
    }

    private static PreparationId nullablePreparation(ResultSet row, String column) throws SQLException {
        UUID id = nullableUuid(row, column);
        return id == null ? null : new PreparationId(id);
    }

    private static AssetId nullableAsset(ResultSet row, String column) throws SQLException {
        UUID id = nullableUuid(row, column);
        return id == null ? null : new AssetId(id);
    }

    private static VersionId nullableVersion(ResultSet row, String column) throws SQLException {
        UUID id = nullableUuid(row, column);
        return id == null ? null : new VersionId(id);
    }

    private static String uuid(UUID value) {
        return value == null ? null : value.toString();
    }

    private static String operation(OperationId value) {
        return value == null ? null : value.value().toString();
    }

    private static String instant(Instant value) {
        return value == null ? null : value.toString();
    }

    private static String decimal(BigDecimal value) {
        return value == null ? null : value.toPlainString();
    }

    private static String refAsset(Ref ref) {
        return ref == null ? null : ref.asset().value().toString();
    }

    private static String refVersion(Ref ref) {
        return ref == null ? null : ref.version().value().toString();
    }
}

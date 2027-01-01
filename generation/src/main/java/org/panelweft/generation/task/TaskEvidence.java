package org.panelweft.generation.task;

import org.panelweft.api.Code;
import org.panelweft.api.Mode;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.TaskId;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CallRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.SendIntentRecord;
import org.panelweft.generation.store.TaskRecord;

/** Read one coherent snapshot in a single generation transaction, never using current settings. */
public record TaskEvidence(TaskRecord task, AttemptRecord attempt, SendIntentRecord intent,
                           CallRecord call, CandidateRecord candidate, boolean remoteImage) {

    public static Result<TaskEvidence> read(GenerationRepository repository, Session session,
                                            TaskId taskId, int attemptNo) {
        return read(repository, session, taskId, attemptNo, false);
    }

    /** A completed V1 simulation may have a preview identifier instead of today's payload digest.
     * Only read-only reconciliation can use that record, and must still check the original Core receipt. */
    public static Result<TaskEvidence> forReconciliation(GenerationRepository repository, Session session,
                                                         TaskId taskId, int attemptNo) {
        return read(repository, session, taskId, attemptNo, true);
    }

    private static Result<TaskEvidence> read(GenerationRepository repository, Session session,
                                              TaskId taskId, int attemptNo, boolean reconcile) {
        var task = repository.findTask(session, taskId);
        if (task == null || task.currentAttemptNo() != attemptNo) {
            return TaskResults.failed(Code.STATE_CONFLICT, "请核对当前项目中的原任务和尝试");
        }
        var attempt = repository.findAttempt(session, taskId, attemptNo);
        var intents = repository.listIntents(session, taskId, attemptNo);
        if (attempt == null || intents.size() > 1) return inconsistent();
        var intent = intents.isEmpty() ? null : intents.getFirst();
        var call = intent == null ? null : repository.findCallByIntent(session, intent.intentId());
        var candidate = repository.findCandidate(session, taskId, attemptNo, 1);
        if (intent == null) {
            if (!unclaimed(task, attempt) || repository.hasDeliveryEvidence(session, taskId, attemptNo)) {
                return inconsistent();
            }
        } else {
            var inputs = repository.findInputs(session, taskId);
            if (inputs.isEmpty() || !task.shot().equals(inputs.getFirst().input())
                    || intent.mode() != task.endpoint().mode()
                    || !intent.endpointId().equals(task.endpoint().id())
                    || !intent.model().equals(task.endpoint().model())
                    || intent.configRevision() != task.configRevision()
                    || (intent.state() == SendIntentRecord.State.CONFIRMED_SENT) != (call != null)) {
                return inconsistent();
            }
            if (call != null && (!taskId.equals(call.taskId()) || call.attemptNo() != attemptNo
                    || call.mode() != intent.mode() || call.callNo() != intent.callNo()
                    || !call.endpointId().equals(intent.endpointId()) || !call.model().equals(intent.model())
                    || call.remoteOutcome() != attempt.remoteOutcome()
                    || call.sentEvidence() != intent.sendEvidence())) return inconsistent();
            if (!intent.payloadDigest().equals(SendIntentCoordinator.payloadDigest(task, inputs))) {
                if (!reconcile || intent.payloadDigest().length() == 64 || task.state() != TaskState.SUCCEEDED
                        || task.planId() != null || intent.mode() != Mode.MOCK || call == null
                        || attempt.phase() != AttemptRecord.Phase.CLOSED
                        || attempt.remoteOutcome() != AttemptRecord.RemoteOutcome.SUCCEEDED
                        || attempt.deliveryState() != AttemptRecord.DeliveryState.READY
                        || candidate == null || candidate.retainedAt() == null || candidate.retainOperationId() == null
                        || !repository.legacyPreparation(session, candidate.candidateId())) return inconsistent();
            }
            if (intent.state() == SendIntentRecord.State.PREPARED
                    && (!unclaimed(task, attempt) || attempt.phase() != AttemptRecord.Phase.PREPARED
                    || intent.sendEvidence() != SendIntentRecord.SendEvidence.NOT_STARTED
                    || intent.dispatchStartedAt() != null || intent.confirmedAt() != null
                    || candidate == null || candidate.state() != CandidateRecord.State.EXPECTED)) return inconsistent();
            if (task.state() == TaskState.UNCERTAIN
                    && (attempt.phase() != AttemptRecord.Phase.CLOSED
                    || (intent.state() != SendIntentRecord.State.UNKNOWN && call == null)
                    || (attempt.remoteOutcome() != AttemptRecord.RemoteOutcome.UNKNOWN
                    && attempt.remoteOutcome() != AttemptRecord.RemoteOutcome.ACCEPTED))) return inconsistent();
            if (attempt.remoteOutcome() == AttemptRecord.RemoteOutcome.SUCCEEDED
                    && (candidate == null || call == null)) return inconsistent();
        }
        boolean remote = candidate != null && repository.findRemoteImage(session, candidate.candidateId()) != null;
        return TaskResults.ok(new TaskEvidence(task, attempt, intent, call, candidate, remote));
    }

    public boolean needsLegacyReceipt() {
        return intent != null && intent.payloadDigest().length() != 64;
    }

    private static boolean unclaimed(TaskRecord task, AttemptRecord attempt) {
        if (attempt.remoteOutcome() != AttemptRecord.RemoteOutcome.NOT_SENT
                || attempt.deliveryState() != AttemptRecord.DeliveryState.NOT_STARTED
                || attempt.startedAt() != null || attempt.externalJobId() != null
                || attempt.readyFeedbackOperationId() != null || task.availableCount() != 0) return false;
        if (task.planId() == null) {
            return task.state() == TaskState.QUEUED && attempt.phase() == AttemptRecord.Phase.PREPARED
                    && attempt.planId() == null && attempt.finishedAt() == null;
        }
        if (!task.planId().equals(attempt.planId()) || !task.planStepId().equals(attempt.planStepId())
                || task.originalFrame() == null || attempt.startFeedbackOperationId() == null
                || (attempt.attemptNo() == 1 && !task.submitOperationId().equals(attempt.operationId()))) return false;
        // A definitive STARTED rejection ends the attempt before any send intent was created.
        if (task.state() == TaskState.FAILED) return attempt.phase() == AttemptRecord.Phase.CLOSED;
        if (task.state() != TaskState.QUEUED || attempt.finishedAt() != null) return false;
        return attempt.phase() == AttemptRecord.Phase.PLAN_STARTING
                || attempt.phase() == AttemptRecord.Phase.PREPARED && "STARTED".equals(attempt.feedbackState());
    }

    /** No intent has been created. STARTED belongs to the plan, not to the transport. */
    public boolean reservedPlan() {
        return task.planId() != null && intent == null && task.state() == TaskState.QUEUED
                && attempt.phase() == AttemptRecord.Phase.PREPARED;
    }

    public boolean interruptedSend() {
        return intent == null ? task.planId() == null
                : intent.state() == SendIntentRecord.State.SENDING
                   || intent.state() == SendIntentRecord.State.PREPARED;
    }

    private static Result<TaskEvidence> inconsistent() {
        return TaskResults.failed(Code.PERSISTENCE_ERROR, "原任务与发送、调用或候选记录不一致，请保留现场核对");
    }
}

package org.panelweft.generation.task;

import org.panelweft.api.Code;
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
            boolean refusedStart = task.planId() != null && task.state() == TaskState.FAILED
                    && attempt.phase() == AttemptRecord.Phase.CLOSED
                    && attempt.startFeedbackOperationId() != null
                    && task.planId().equals(attempt.planId()) && task.planStepId().equals(attempt.planStepId());
            if ((!refusedStart && task.state() != TaskState.QUEUED) || candidate != null
                    || attempt.remoteOutcome() != AttemptRecord.RemoteOutcome.NOT_SENT) return inconsistent();
        } else {
            var inputs = repository.findInputs(session, taskId);
            if (inputs.isEmpty() || !task.shot().equals(inputs.getFirst().input())
                    || !intent.payloadDigest().equals(SendIntentCoordinator.payloadDigest(task, inputs))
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

    public boolean interruptedSend() {
        return intent == null ? task.planId() == null
                : intent.state() == SendIntentRecord.State.SENDING
                   || intent.state() == SendIntentRecord.State.PREPARED;
    }

    private static Result<TaskEvidence> inconsistent() {
        return TaskResults.failed(Code.PERSISTENCE_ERROR, "原任务与发送、调用或候选记录不一致，请保留现场核对");
    }
}

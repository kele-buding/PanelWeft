package org.panelweft.generation.workspace;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.store.*;
import org.panelweft.generation.store.AttemptRecord.*;
import org.panelweft.generation.store.CandidateRecord.State;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class GenerationStatusTest {
    private final TaskId id = new TaskId(randomUUID());
    private final OperationId op = new OperationId(randomUUID());
    private final Ref shot = new Ref(new AssetId(randomUUID()), new VersionId(randomUUID()));
    private final UUID plan = randomUUID(), step = randomUUID();
    private final Instant now = Instant.EPOCH;

    private GenerationStatus.Evidence read(TaskState taskState, Phase phase, RemoteOutcome outcome,
                                           DeliveryState delivery, State state) {
        var task = new TaskRecord(id, new ProjectId(randomUUID()), op, taskState, plan, step, shot, null,
                new Endpoint(randomUUID(), Mode.REAL, "https://example.org", "test"), 1, "测试",
                new Parameters(1, 1024, 1024, null), 1, 0, null, Support.NO, Support.NO, 1, now, now, now, null);
        var attempt = new AttemptRecord(id, 1, phase, outcome, delivery, op, now, null, null,
                null, null, null, null, 0, plan, step, 1L, null, null, "STARTED");
        var candidate = state == null ? null : new CandidateRecord(new CandidateId(randomUUID()), id, 1, 1,
                state, null, null, state == State.EXPECTED ? null : "test", null, 1, null, Media.PNG, null, null,
                Access.AVAILABLE, new ResourceId(randomUUID()), null, 1, op, null, null, null, null,
                now, null, null, null, null);
        return new GenerationStatus.Evidence(task, attempt, candidate);
    }

    private GenerationStatus closed(TaskState task, RemoteOutcome outcome) {
        return read(task, Phase.CLOSED, outcome, DeliveryState.NOT_STARTED, null).describe(false, null);
    }

    @Test void remoteUncertaintyIsNeitherAnExplicitFailureNorProofTheRequestWasNeverSent() {
        var unknown = closed(TaskState.UNCERTAIN, RemoteOutcome.UNKNOWN);
        assertEquals(JobState.QUEUED, unknown.state());
        assertTrue(unknown.message().contains("结果未知"));
        assertFalse(unknown.message().contains("失败"));
        assertTrue(closed(TaskState.UNCERTAIN, RemoteOutcome.NOT_SENT).message().contains("结果未知"));
        assertTrue(closed(TaskState.FAILED, RemoteOutcome.NOT_SENT).message().contains("未发送"));
        assertEquals(JobState.FAILED, closed(TaskState.FAILED, RemoteOutcome.FAILED).state());
        assertEquals(JobState.CANCELLED, closed(TaskState.CANCELLED, RemoteOutcome.CANCELLED).state());
    }

    @Test void interruptedIntentIsNotReportedAsAnActiveWorkerAfterReopen() {
        var sending = read(TaskState.RUNNING, Phase.SENDING, RemoteOutcome.NOT_SENT, DeliveryState.NOT_STARTED, null);
        assertEquals(JobState.RUNNING, sending.describe(true, null).state());
        assertTrue(sending.describe(true, null).message().contains("等待模型响应"));
        assertTrue(sending.describe(false, null).message().contains("结果未知"));
    }

    @Test void downloadAndRegistrationUseDifferentRecoveryInstructions() {
        var failed = read(TaskState.RUNNING, Phase.DELIVERING, RemoteOutcome.SUCCEEDED,
                DeliveryState.FAILED_RETRYABLE, State.EXPECTED);
        assertTrue(failed.describe(false, null).message().contains("恢复下载"));
        for (var state : List.of(State.TEMP_READY, State.RETAIN_PENDING)) {
            var prepared = read(TaskState.RUNNING, Phase.DELIVERING, RemoteOutcome.SUCCEEDED,
                    state == State.TEMP_READY ? DeliveryState.FAILED_RETRYABLE : DeliveryState.READY, state);
            assertTrue(prepared.describe(true, null).message().contains("正在登记"));
            var parked = prepared.describe(false, null);
            assertTrue(parked.message().contains("登记待核对"));
            assertFalse(parked.message().contains("恢复下载"));
            assertNull(parked.candidate());
        }
    }

    @Test void readyFeedbackRequiresTheExactPlanStepTaskAndAttempt() {
        var registered = read(TaskState.SUCCEEDED, Phase.CLOSED, RemoteOutcome.SUCCEEDED, DeliveryState.READY, State.AVAILABLE);
        var spec = new StepSpec(step, shot, Work.GENERATE, List.of(), List.of());
        var ready = new Step(spec, StepState.AWAITING_ACCEPTANCE, null, id, 1, null);
        for (var other : List.of(new Plan(randomUUID(), 1, List.of(ready)),
                new Plan(plan, 2, List.of(new Step(spec, StepState.RUNNING, null, id, 1, null))),
                new Plan(plan, 3, List.of(new Step(spec, StepState.AWAITING_ACCEPTANCE, null, id, 2, null))),
                new Plan(plan, 4, List.of(new Step(spec, StepState.AWAITING_ACCEPTANCE, null,
                        new TaskId(randomUUID()), 1, null))))) {
            assertTrue(registered.describe(false, other).message().contains("计划反馈待核对"));
        }
        var result = registered.describe(false, new Plan(plan, 5, List.of(ready)));
        assertEquals(JobState.COMPLETED, result.state());
        assertEquals(registered.image(), result.candidate());
        assertTrue(result.message().contains("等待审核"));
    }
}

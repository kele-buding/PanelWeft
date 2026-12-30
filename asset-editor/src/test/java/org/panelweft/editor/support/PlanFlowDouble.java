package org.panelweft.editor.support;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.Action;
import org.panelweft.api.Batch;
import org.panelweft.api.Code;
import org.panelweft.api.Fact;
import org.panelweft.api.Feedback;
import org.panelweft.api.OpKey;
import org.panelweft.api.Plan;
import org.panelweft.api.PlanDraft;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Requirement;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Step;
import org.panelweft.api.StepSpec;
import org.panelweft.api.StepState;
import org.panelweft.api.Status;
import org.panelweft.api.UpdatePlanService;
import org.panelweft.api.Window;
import org.panelweft.api.Work;
import org.panelweft.api.Write;
import org.panelweft.editor.service.EditorResults;

/**
 * Module-local plan double for A's manual-step tests. It mirrors the manual-step part of
 * Core's plan state machine (READY -> RUNNING -> FAILED/BLOCKED -> READY_TO_ACCEPT ->
 * AWAITING_ACCEPTANCE -> DONE) and records every feedback key and Write.step.
 */
public final class PlanFlowDouble implements UpdatePlanService {
    public record Seed(UUID plan, UUID step, Ref base, long revision) { }

    public final List<Feedback> feedbacks = new ArrayList<>();
    public final List<Write> writes = new ArrayList<>();
    public final Map<OpKey, Result<Receipt>> receipts = new LinkedHashMap<>();

    private final Map<UUID, PlanState> plans = new LinkedHashMap<>();
    private final Deque<Result<Receipt>> nextFeedback = new ArrayDeque<>();
    private final Deque<Fact> loseFeedback = new ArrayDeque<>();
    private final Deque<Code> failGet = new ArrayDeque<>();
    private CompletableFuture<Result<Receipt>> heldFeedback;
    private CompletableFuture<Result<Plan>> heldGet;

    private static final class PlanState {
        final UUID id;
        long revision = 1;
        final Map<UUID, Step> steps = new LinkedHashMap<>();
        final Map<UUID, StepSpec> specs = new LinkedHashMap<>();
        boolean blockedByFailure;

        PlanState(UUID id) { this.id = id; }

        Plan view() {
            return new Plan(id, revision, new ArrayList<>(steps.values()));
        }
    }

    public Seed seedManual(Ref base, List<Requirement> inputs) {
        UUID planId = UUID.randomUUID();
        UUID stepId = UUID.randomUUID();
        var state = new PlanState(planId);
        StepSpec spec = new StepSpec(stepId, base, Work.MANUAL, List.of(),
                inputs == null ? List.of() : List.copyOf(inputs));
        state.specs.put(stepId, spec);
        state.steps.put(stepId, new Step(spec, StepState.READY, null, null, null, null));
        plans.put(planId, state);
        return new Seed(planId, stepId, base, state.revision);
    }

    public Seed seedManual(Ref base) {
        return seedManual(base, List.of());
    }

    /** Adds a waiting predecessor step (used to test prerequisite revalidation). */
    public UUID addPredecessor(Seed seed, Ref base, StepState state, Ref result) {
        UUID id = UUID.randomUUID();
        var plan = plans.get(seed.plan());
        StepSpec spec = new StepSpec(id, base, Work.MANUAL, List.of(), List.of());
        plan.specs.put(id, spec);
        plan.steps.put(id, new Step(spec, state, result, null, null, null));
        return id;
    }

    /** Adds an input requirement to the seed step (used to test an unmet prerequisite). */
    public void addInput(Seed seed, Requirement requirement) {
        var plan = plans.get(seed.plan());
        Step current = plan.steps.get(seed.step());
        StepSpec old = current.spec();
        var inputs = new ArrayList<>(old.inputs());
        inputs.add(requirement);
        StepSpec spec = new StepSpec(old.id(), old.base(), old.work(), old.issues(), inputs);
        plan.specs.put(seed.step(), spec);
        plan.steps.put(seed.step(), new Step(spec, current.state(), current.result(), current.task(),
                current.attempt(), current.message()));
        plan.revision++;
    }

    /** Current stored plan view for a seed (used to complete a held get reply). */
    public Plan view(Seed seed) {
        return plans.get(seed.plan()).view();
    }

    /** Holds the next get reply so a test can race a late reload against an explicit exit. */
    public CompletableFuture<Result<Plan>> holdNextGet() {
        heldGet = new CompletableFuture<>();
        return heldGet;
    }

    public void revisePlan(Seed seed) {
        plans.get(seed.plan()).revision++;
    }

    public void changeStepBase(Seed seed, Ref newBase) {
        var plan = plans.get(seed.plan());
        Step current = plan.steps.get(seed.step());
        StepSpec old = current.spec();
        StepSpec spec = new StepSpec(old.id(), newBase, old.work(), old.issues(), old.inputs());
        plan.specs.put(seed.step(), spec);
        plan.steps.put(seed.step(), new Step(spec, current.state(), current.result(), current.task(),
                current.attempt(), current.message()));
        plan.revision++;
    }

    public Step step(Seed seed) {
        return plans.get(seed.plan()).steps.get(seed.step());
    }

    public long revision(Seed seed) {
        return plans.get(seed.plan()).revision;
    }

    /** Called by the test save double when a stepped formal write commits. */
    public void completeStep(UUID stepId, Ref result) {
        for (PlanState plan : plans.values()) {
            Step current = plan.steps.get(stepId);
            if (current == null) continue;
            plan.steps.put(stepId, new Step(current.spec(), StepState.DONE, result, current.task(),
                    current.attempt(), null));
            plan.revision++;
            plan.blockedByFailure = false;
            return;
        }
    }

    public void nextFeedback(Result<Receipt> result) {
        nextFeedback.add(result);
    }

    /** Commits the next feedback with the given fact but answers UNKNOWN (reply lost). */
    public void loseNextFeedbackReply(Fact fact) {
        loseFeedback.add(fact);
    }

    public void failNextGet(Code code) {
        failGet.add(code);
    }

    /** Applies the next feedback state change but holds its reply until the test completes it. */
    public CompletableFuture<Result<Receipt>> holdNextFeedback() {
        heldFeedback = new CompletableFuture<>();
        return heldFeedback;
    }

    public void setStepState(Seed seed, StepState state, Ref result) {
        var plan = plans.get(seed.plan());
        Step current = plan.steps.get(seed.step());
        plan.steps.put(seed.step(), new Step(current.spec(), state, result, null, null, null));
        plan.revision++;
    }

    @Override
    public CompletionStage<Result<PlanDraft>> preview(Query query, List<StepSpec> selected) {
        return done(EditorResults.failed(Code.STATE_CONFLICT, "计划替身不提供预案"));
    }

    @Override
    public CompletionStage<Result<Receipt>> create(Write write, PlanDraft confirmed) {
        return done(EditorResults.failed(Code.STATE_CONFLICT, "计划替身不提供创建"));
    }

    @Override
    public CompletionStage<Result<Batch<Plan>>> list(Window window) {
        return done(EditorResults.failed(Code.STATE_CONFLICT, "计划替身不提供列表"));
    }

    @Override
    public CompletionStage<Result<Plan>> get(Query query, UUID plan) {
        if (heldGet != null) {
            var future = heldGet;
            heldGet = null;
            return future;
        }
        if (!failGet.isEmpty()) {
            Code code = failGet.poll();
            return done(EditorResults.failed(code, code.name()));
        }
        PlanState state = plans.get(plan);
        if (state == null) return done(EditorResults.failed(Code.STATE_CONFLICT, "计划不存在"));
        return done(EditorResults.ok(state.view()));
    }

    @Override
    public CompletionStage<Result<Receipt>> feedback(Write write, Feedback fact) {
        writes.add(write);
        feedbacks.add(fact);
        if (!nextFeedback.isEmpty()) return done(nextFeedback.poll());
        if (write == null || write.session() == null) {
            return done(EditorResults.failed(Code.SESSION_INVALID, "会话无效"));
        }
        if (write.submitted() != null) {
            return done(EditorResults.failed(Code.INVALID_ARGUMENT, "反馈不携带草稿"));
        }
        if (write.step() != null && !write.step().equals(fact.step())) {
            return done(EditorResults.failed(Code.STATE_CONFLICT, "Write.step 与反馈步骤不一致"));
        }
        PlanState plan = plans.get(fact.plan());
        if (plan == null) return done(EditorResults.failed(Code.STATE_CONFLICT, "计划不存在"));
        Step current = plan.steps.get(fact.step());
        if (current == null) return done(EditorResults.failed(Code.STATE_CONFLICT, "步骤不存在"));
        if (fact.expectedRevision() != plan.revision) {
            return done(EditorResults.failed(Code.STATE_CONFLICT, "计划修订已变化"));
        }
        if (current.spec().work() != Work.MANUAL || fact.task() != null) {
            return done(EditorResults.failed(Code.STATE_CONFLICT, "手动步骤不接受任务反馈"));
        }
        StepState next = switch (fact.fact()) {
            case STARTED -> current.state() == StepState.READY ? StepState.RUNNING : null;
            case FAILED -> current.state() == StepState.RUNNING || current.state() == StepState.AWAITING_ACCEPTANCE
                    ? StepState.BLOCKED : null;
            case READY_TO_ACCEPT -> current.state() == StepState.RUNNING
                    || current.state() == StepState.BLOCKED && plan.blockedByFailure
                    ? StepState.AWAITING_ACCEPTANCE : null;
            case SAVED -> current.state() == StepState.DONE ? StepState.DONE : null;
            case PROGRESS, CANCELLED -> null;
        };
        if (next == null) return done(EditorResults.failed(Code.STATE_CONFLICT, "步骤状态不允许该反馈"));
        if (fact.fact() == Fact.SAVED) {
            return done(EditorResults.ok(receipt(write, fact.step())));
        }
        plan.revision++;
        plan.steps.put(fact.step(), new Step(current.spec(), next, current.result(), current.task(),
                current.attempt(), next == StepState.BLOCKED ? fact.message() : null));
        if (fact.fact() == Fact.FAILED) plan.blockedByFailure = true;
        if (fact.fact() == Fact.READY_TO_ACCEPT) plan.blockedByFailure = false;
        if (fact.fact() == Fact.STARTED) plan.blockedByFailure = false;
        Result<Receipt> receipt = EditorResults.ok(receipt(write, fact.step()));
        OpKey key = new OpKey(write.session().project(), Action.FEEDBACK, write.id());
        receipts.put(key, receipt);
        if (heldFeedback != null) {
            CompletableFuture<Result<Receipt>> held = heldFeedback;
            heldFeedback = null;
            return held;
        }
        if (!loseFeedback.isEmpty() && loseFeedback.peek() == fact.fact()) {
            loseFeedback.poll();
            return done(new Result<>(Status.UNKNOWN, null,
                    EditorResults.problem(Code.PENDING, "计划反馈结果待核对", null)));
        }
        return done(receipt);
    }

    private static Receipt receipt(Write write, UUID step) {
        return new Receipt(new OpKey(write.session().project(), Action.FEEDBACK, write.id()), Instant.now(),
                List.of(), null, List.of(step), 0, true, UUID.randomUUID());
    }

    private static <T> CompletionStage<Result<T>> done(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }
}

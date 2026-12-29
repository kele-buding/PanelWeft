package org.panelweft.core;

import java.util.*;
import org.panelweft.api.*;
import org.panelweft.core.PlanRepository.*;

import static org.panelweft.api.StepState.*;
import static org.panelweft.core.Results.*;

/** Pure state transitions. No callback, thread completion or candidate id can manufacture DONE. */
final class StepTransitions {
    private StepTransitions() {}

    static Result<Transition> feedback(Snapshot plan, Feedback feedback, boolean saved, boolean resumable) {
        var step = plan.steps().get(feedback.step());
        if (step == null || feedback.expectedRevision() != plan.revision()) return fail(Code.STATE_CONFLICT);
        boolean generated = step.spec().work() == Work.GENERATE;
        if (generated != (feedback.task() != null)) return fail(Code.STATE_CONFLICT);
        var block = plan.blocks().get(feedback.step());
        boolean retry = generated && feedback.fact() == Fact.STARTED && block == Block.SELF && !resumable
                && step.task() != null && step.task().equals(feedback.task())
                && feedback.attempt() == step.attempt() + 1;
        if (step.task() != null && !retry
                && (!step.task().equals(feedback.task()) || !step.attempt().equals(feedback.attempt()))) {
            return fail(Code.STATE_CONFLICT);
        }
        if (feedback.fact() == Fact.SAVED) return step.state() == DONE && saved
                ? ok(new Transition(step, null, Fact.SAVED)) : fail(Code.STATE_CONFLICT);
        var state = step.state();
        if (state == DONE || block == Block.UPSTREAM) return fail(Code.STATE_CONFLICT);
        if (plan.stale().containsKey(feedback.step())) {
            return PlanBasis.stale(step.spec().base(), plan.stale().get(feedback.step()));
        }
        if (plan.invalid().containsKey(feedback.step())) return fail(Code.STATE_CONFLICT);
        var live = project(plan, null).get(feedback.step());
        if (live.block() != block) return fail(Code.STATE_CONFLICT);
        StepState next = switch (feedback.fact()) {
            case STARTED -> state == READY || retry || block == Block.SELF && !generated && !resumable ? RUNNING : null;
            case PROGRESS -> state == RUNNING ? RUNNING : null;
            case READY_TO_ACCEPT -> state == RUNNING || block == Block.SELF && resumable
                    || block == Block.UNCERTAIN ? AWAITING_ACCEPTANCE : null;
            case FAILED, CANCELLED -> state == RUNNING || state == AWAITING_ACCEPTANCE
                    || block == Block.UNCERTAIN ? BLOCKED : null;
            case SAVED -> throw new IllegalStateException();
        };
        if (next == null) return fail(Code.STATE_CONFLICT);
        String message = feedback.message();
        if (next == BLOCKED && (message == null || message.isBlank())) {
            message = feedback.fact() == Fact.CANCELLED ? "操作已取消" : "处理失败，请核对原任务或稿件";
        }
        var value = new Step(step.spec(), next, null, feedback.task(), feedback.attempt(), message);
        return ok(new Transition(value, next == BLOCKED ? Block.SELF : null, feedback.fact()));
    }

    static Transition blocked(Step step, Block kind, String reason) {
        return new Transition(new Step(step.spec(), BLOCKED, null, step.task(), step.attempt(), reason), kind, null);
    }

    /** Read-only projection includes temporary invalid inputs and pending local operation keys. */
    static Map<UUID, Transition> project(Snapshot plan, Transition changed) {
        var result = new LinkedHashMap<UUID, Transition>();
        for (var step : plan.steps().values()) {
            UUID id = step.spec().id();
            var value = new Transition(step, plan.blocks().get(id), null);
            if (changed != null && changed.step().spec().id().equals(id)) {
                value = changed;
            } else if (step.state() != DONE && value.block() != Block.UNCERTAIN) {
                String cause = plan.invalid().get(id);
                if (cause != null) value = blocked(step, Block.SELF, cause);
                else if (value.block() != Block.SELF) value = dependencies(step, value, result);
            }
            result.put(id, value);
        }
        return result;
    }

    private static Transition dependencies(Step step, Transition current, Map<UUID, Transition> earlier) {
        boolean waiting = false;
        for (var input : step.spec().inputs()) {
            if (input.predecessor() == null) continue;
            var parent = earlier.get(input.predecessor()).step();
            if (parent.state() == BLOCKED) return blocked(step, Block.UPSTREAM, "前置步骤受阻 " + input.predecessor());
            if (parent.state() != DONE) waiting = true;
        }
        if (current.block() == Block.UPSTREAM || step.state() == WAITING || step.state() == READY) {
            return new Transition(new Step(step.spec(), waiting ? WAITING : READY, null, null, null, null), null, null);
        }
        return current;
    }

    /** Persist only the changed step and its affected downstreams. Do not journal a temporary read overlay. */
    static List<Transition> changes(Snapshot plan, Transition update) {
        if (update.fact() == Fact.SAVED) return List.of();
        var changed = new ArrayList<Transition>();
        var touched = new HashSet<UUID>();
        var projected = new LinkedHashMap<UUID, Transition>();
        for (var item : plan.steps().entrySet()) {
            UUID id = item.getKey();
            var step = item.getValue();
            var value = new Transition(step, plan.blocks().get(id), null);
            projected.put(id, value);
            if (id.equals(update.step().spec().id())) {
                if (value.step().equals(update.step()) && value.block() == update.block()) continue;
                value = update;
            } else {
                if (step.state() == DONE || value.block() == Block.SELF || value.block() == Block.UNCERTAIN
                        || step.spec().inputs().stream().noneMatch(i -> touched.contains(i.predecessor()))) continue;
                var next = dependencies(step, value, projected);
                if (value.equals(next)) continue;
                value = next;
            }
            projected.put(id, value);
            changed.add(value);
            touched.add(id);
        }
        return changed;
    }
}

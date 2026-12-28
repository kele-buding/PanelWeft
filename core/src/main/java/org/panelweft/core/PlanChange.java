package org.panelweft.core;

import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import org.panelweft.api.*;
import org.panelweft.core.PlanRepository.*;
import org.panelweft.core.WriteCoordinator.Operation;
import org.panelweft.persistence.ProjectTransactions;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Optimistic companion to DependencyPlan. Only the short delta application uses the writer. */
record PlanChange(Revision revision, Application mutation, Result<Receipt> rejection) {
    interface Application {
        Result<Receipt> finish(Operation op, Receipt receipt);
    }

    static final PlanChange NONE = new PlanChange(null, (op, receipt) -> ok(receipt));

    private PlanChange(Revision revision, Application mutation) { this(revision, mutation, null); }

    boolean current() { return revision == null || revision.equals(PlanRepository.revision()); }

    static CompletionStage<PlanChange> prepare(ProjectTransactions tx, Write write, Operation op, Object intent) {
        if (write.step() == null && !(intent instanceof Feedback || intent instanceof PlanDraft)) {
            return completedFuture(NONE);
        }
        var session = write.session();
        return tx.read(session.project().value(), session.id().value(), () -> read(write, op, intent))
                .thenApplyAsync(Supplier::get);
    }

    private static Supplier<PlanChange> read(Write write, Operation op, Object intent) {
        Revision revision = PlanRepository.revision();
        if (intent instanceof PlanDraft draft) {
            var basis = PlanBasis.read();
            return () -> {
                if (draft.revision() != revision.data()) return reject(revision, fail(Code.STALE_QUERY));
                var ordered = basis.preview(draft.selected());
                if (ordered.status() != Status.OK) return reject(revision, ordered);
                if (!ordered.value().equals(draft)) return reject(revision, fail(Code.INVALID_ARGUMENT));
                return new PlanChange(revision, (owner, receipt) -> {
                    PlanRepository.insert(owner, receipt.objects().getFirst(), draft, basis);
                    return ok(receipt);
                });
            };
        }
        var id = intent instanceof Feedback f ? f.step() : write.step();
        var plan = PlanRepository.load(PlanRepository.owner(id), op.seq());
        if (plan == null) return () -> reject(revision, fail(Code.STATE_CONFLICT));
        if (intent instanceof Feedback feedback) {
            if (!plan.id().equals(feedback.plan()) || write.step() != null && !write.step().equals(id)) {
                return () -> reject(revision, fail(Code.STATE_CONFLICT));
            }
            var saved = feedback.saved();
            var prior = saved == null ? null : OperationRepository.find(saved);
            boolean match = prior != null && prior.status() == Status.OK
                    && Objects.equals(plan.resultOps().get(id), prior.seq());
            boolean resumable = plan.blocks().get(id) == Block.SELF && resumable(id);
            if (feedback.task() != null && !sql().query("SELECT 1 FROM plan_step WHERE task_id=? AND id<>?",
                    row -> true, feedback.task().value().toString(), id.toString()).isEmpty()) {
                return () -> reject(revision, fail(Code.STATE_CONFLICT));
            }
            return () -> {
                var next = StepTransitions.feedback(plan, feedback, match, resumable);
                if (next.status() != Status.OK) return reject(revision, next);
                var changes = StepTransitions.changes(plan, next.value());
                return new PlanChange(revision, (owner, receipt) -> {
                    apply(owner, plan, changes);
                    return ok(new Receipt(owner.key(), receipt.recorded(), List.of(), null,
                            receipt.objects(), 0, !changes.isEmpty(), receipt.diagnostic()));
                });
            };
        }
        var step = plan.steps().get(id);
        var links = LinkRepository.links(step.spec().base(), plan.links().get(id));
        return () -> formal(revision, plan, step, links, op, intent);
    }

    static boolean resumable(UUID step) {
        var rows = sql().query("""
                SELECT t.state,t.fact,o.action FROM step_record t LEFT JOIN operation o ON o.seq=t.op
                 WHERE t.step_id=? ORDER BY t.plan_rev DESC LIMIT 2
                """, row -> switch (row.getString(1)) {
            case "BLOCKED" -> "CANCELLED".equals(row.getString(2)) ? -1
                    : row.getString(3) != null && !"FEEDBACK".equals(row.getString(3)) ? 1 : 0;
            case "AWAITING_ACCEPTANCE" -> 1;
            default -> 0;
        }, step.toString());
        return !rows.isEmpty() && rows.getFirst() >= 0 && rows.contains(1);
    }

    private static PlanChange reject(Revision revision, Result<?> rejection) {
        var result = new Result<Receipt>(rejection.status(), null, rejection.problem());
        return new PlanChange(revision, (op, receipt) -> result, result);
    }

    private static PlanChange formal(Revision revision, Snapshot plan, Step step, List<Link> links,
                                     Operation op, Object intent) {
        var spec = step.spec();
        var id = spec.id();
        if (plan.stale().containsKey(id)) return reject(revision, PlanBasis.stale(spec.base(), plan.stale().get(id)));
        var effective = StepTransitions.project(plan, null).get(id).step();
        if (effective.state() != StepState.AWAITING_ACCEPTANCE
                && (spec.work() == Work.GENERATE || effective.state() != StepState.RUNNING)
                || !matches(step, intent)) return reject(revision, fail(Code.STATE_CONFLICT));

        // The graph projector allocated IDs before this calculation, even if the save is later a no-op.
        var output = op.allocated().values().stream().filter(r -> r.asset().equals(spec.base().asset()))
                .findFirst().orElse(null);
        if (output == null) return new PlanChange(revision, (owner, receipt) ->
                receipt.changed() ? fail(Code.STATE_CONFLICT) : ok(receipt));
        var done = new Step(spec, StepState.DONE, output, step.task(), step.attempt(), null);
        var changes = StepTransitions.changes(plan, new Transition(done, null, null));
        return new PlanChange(revision, (owner, receipt) -> {
            if (!receipt.changed()) return ok(receipt);
            if (receipt.versions().isEmpty() || !receipt.versions().getFirst().saved().equals(output)
                    || !exactInputs(plan, spec, links, LinkRepository.links(output, 0))) {
                return fail(Code.STATE_CONFLICT);
            }
            apply(owner, plan, changes);
            return ok(receipt);
        });
    }

    private static boolean matches(Step step, Object intent) {
        var spec = step.spec();
        var base = spec.base();
        return switch (spec.work()) {
            case MANUAL -> switch (intent) {
                case AssetEdit edit -> base.equals(edit.base());
                case NovelEdit edit -> base.equals(edit.base());
                case ShotOrder order -> order.removed().isEmpty()
                        && order.members().stream().filter(m -> m.edit() != null).count() == 1
                        && order.members().stream().anyMatch(m -> base.equals(m.base()) && m.edit() != null);
                default -> false;
            };
            case REPLACE -> intent instanceof Swap swap && base.equals(swap.page())
                    || intent instanceof PageEdit edit && base.equals(edit.base());
            case GENERATE -> {
                if (!(intent instanceof Adoption adoption)) yield false;
                var source = adoption.selected().source();
                yield base.equals(source.originalFrame()) && base.equals(adoption.expectedFrame())
                        && source.task().equals(step.task()) && step.attempt() == source.attempt();
            }
        };
    }

    private record Position(Use use, String name) {}

    private static boolean exactInputs(Snapshot plan, StepSpec spec, List<Link> old, List<Link> saved) {
        if (old.size() != saved.size() || old.size() != spec.inputs().size()) return false;
        boolean replacement = false;
        var positions = new HashMap<Position, Ref>();
        for (int i = 0; i < old.size(); i++) {
            var input = spec.inputs().get(i);
            var expected = input.existing() == null ? plan.steps().get(input.predecessor()).result() : input.existing();
            var link = old.get(i);
            replacement |= !link.input().equals(expected);
            positions.put(new Position(link.use(), link.position()), expected);
        }
        for (var link : saved) {
            if (!link.input().equals(positions.remove(new Position(link.use(), link.position())))) return false;
        }
        return positions.isEmpty() && (spec.work() != Work.REPLACE || replacement);
    }

    private static void apply(Operation op, Snapshot plan, List<Transition> changes) {
        PlanRepository.apply(plan, changes, op.seq());
        changes.forEach(change -> op.steps().add(change.step()));
    }
}

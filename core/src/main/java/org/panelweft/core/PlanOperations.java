package org.panelweft.core;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.*;
import org.panelweft.core.PlanRepository.*;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

public final class PlanOperations implements UpdatePlanService {
    private final WriteCoordinator writes;
    private final SequencedSet<String> previews = new LinkedHashSet<>();
    private final RetryCheck retry;
    private final java.util.function.BiPredicate<Write, Feedback> ready;

    /** Optional assembly hook for B's P1 local, read-only evidence check. No provider calls. */
    @FunctionalInterface
    public interface RetryCheck {
        boolean confirmed(Write write, Feedback start);
    }

    public PlanOperations(WriteCoordinator writes) {
        this(writes, (write, start) -> false);
    }

    public PlanOperations(WriteCoordinator writes, RetryCheck retry) {
        this(writes, retry, (write, feedback) -> true);
    }

    /** Both callbacks run inside the final Core write transaction and may only read local evidence. */
    public PlanOperations(WriteCoordinator writes, RetryCheck retry,
                          java.util.function.BiPredicate<Write, Feedback> ready) {
        this.writes = Objects.requireNonNull(writes);
        this.retry = Objects.requireNonNull(retry);
        this.ready = Objects.requireNonNull(ready);
    }

    /** Keep a bounded set of issued content fingerprints, never the user's mutable selection. */
    private synchronized void remember(String digest) {
        previews.add(digest);
        if (previews.size() > 128) previews.removeFirst();
    }
    private synchronized boolean issued(String digest) { return previews.contains(digest); }

    @Override public CompletionStage<Result<PlanDraft>> preview(Query query, List<StepSpec> selected) {
        var frozen = List.copyOf(selected);
        return writes.read(query, () -> ok(PlanBasis.read())).thenApplyAsync(snapshot -> {
            if (snapshot.status() != Status.OK) return new Result<PlanDraft>(snapshot.status(), null, snapshot.problem());
            var result = snapshot.value().preview(frozen);
            if (!writes.current(query.session())) return fail(Code.SESSION_INVALID);
            if (result.status() == Status.OK) remember(OperationRepository.digest(query.session(), result.value()));
            return result;
        });
    }

    @Override public CompletionStage<Result<Receipt>> create(Write write, PlanDraft confirmed) {
        return CompletableFuture.supplyAsync(() -> OperationRepository.digest(write.session(), confirmed))
                .thenCompose(digest -> writes.execute(write, Action.CREATE_PLAN, null, confirmed, op -> {
                    if (write.submitted() != null) return fail(Code.INVALID_ARGUMENT);
                    if (!issued(digest)) return fail(Code.STALE_QUERY);
                    return receipt(op.key(), UUID.randomUUID());
                }));
    }

    @Override public CompletionStage<Result<Receipt>> feedback(Write write, Feedback fact) {
        return writes.execute(write, Action.FEEDBACK, null, fact, op -> {
            if (write.submitted() != null) return fail(Code.INVALID_ARGUMENT);
            if (fact.task() != null) {
                if (fact.fact() == Fact.READY_TO_ACCEPT
                        && (!PlanRepository.available(fact) || !ready.test(write, fact))) {
                    return fail(Code.STATE_CONFLICT);
                }
                if (fact.fact() == Fact.STARTED && PlanRepository.bound(fact.step())
                        && (!PlanRepository.noResult(fact.task()) || !retry.confirmed(write, fact))) {
                    return fail(Code.STATE_CONFLICT);
                }
            }
            return receipt(op.key(), fact.step());
        });
    }

    private static Result<Receipt> receipt(OpKey key, UUID object) {
        return ok(new Receipt(key, Instant.now(), List.of(), null, List.of(object), 0, true, UUID.randomUUID()));
    }

    @Override public CompletionStage<Result<Batch<Plan>>> list(Window window) {
        return writes.read(window.query(), () -> PlanRepository.list(window));
    }

    @Override public CompletionStage<Result<Plan>> get(Query query, UUID plan) {
        return writes.read(query, () -> {
            var current = PlanRepository.load(plan, null);
            return current == null ? fail(Code.STATE_CONFLICT) : ok(current.view());
        });
    }

    /**
     * Workbench-only lookup. Resolve the edit base or generation shot in one project snapshot.
     * A bound task may still be inspected after its inputs changed, never restarted by this lookup.
     */
    public CompletionStage<Result<Ref>> handoff(Query query, UUID plan, UUID id, Long revision,
                                                Work work, TaskId task, Integer attempt) {
        return writes.read(query, () -> {
            var snapshot = PlanRepository.load(plan, null);
            var step = snapshot == null ? null : snapshot.steps().get(id);
            if (step == null || step.spec().work() != work || !Objects.equals(task, step.task())
                    || !Objects.equals(attempt, step.attempt())) return fail(Code.STATE_CONFLICT);
            if (revision != null && revision != snapshot.revision()) return fail(Code.STALE_QUERY);
            boolean inspect = task != null;
            if (inspect && work != Work.GENERATE) return fail(Code.STATE_CONFLICT);
            if (!inspect) {
                var live = StepTransitions.project(snapshot, null).get(id);
                var state = live.step().state();
                if (snapshot.invalid().containsKey(id) || state == StepState.WAITING || state == StepState.DONE
                        || work == Work.GENERATE && state != StepState.READY
                        || state == StepState.BLOCKED && live.block() != Block.SELF) return fail(Code.STATE_CONFLICT);
            }
            if (work != Work.GENERATE) return ok(step.spec().base());
            return generationShot(snapshot, step.spec(), inspect);
        });
    }

    private static Result<Ref> generationShot(Snapshot snapshot, StepSpec spec, boolean inspect) {
        if (!AssetRepository.validInput(spec.base(), Kind.FRAME, inspect)) return fail(Code.ILLEGAL_REFERENCE);
        // The frozen ordinal identifies the SOURCE position. Its Requirement chooses the actual version.
        var links = LinkRepository.links(spec.base(), snapshot.links().get(spec.id()));
        if (links.size() != spec.inputs().size()) return fail(Code.ILLEGAL_REFERENCE);
        Ref shot = null;
        for (int i = 0; i < links.size(); i++) {
            var link = links.get(i);
            var actual = snapshot.resolve(spec.inputs().get(i));
            if (actual == null) return fail(Code.STATE_CONFLICT);
            if (!link.input().asset().equals(actual.asset())) return fail(Code.ILLEGAL_REFERENCE);
            if (link.use() == Use.SOURCE) {
                if (shot != null || !AssetRepository.validInput(actual, Kind.SHOT, inspect)) {
                    return fail(Code.ILLEGAL_REFERENCE);
                }
                shot = actual;
            }
        }
        return shot == null ? fail(Code.ILLEGAL_REFERENCE) : ok(shot);
    }

    /** A BLOCKED view can be a temporary invalid-input projection. Do not allocate another
     * READY feedback key for it. The actual write repeats these checks in PlanChange. */
    public CompletionStage<Result<Unit>> generationReady(Query query, UUID plan, UUID id, TaskId task,
                                                          int attempt, long revision) {
        return writes.read(query, () -> {
            var snapshot = PlanRepository.load(plan, null);
            var step = snapshot == null ? null : snapshot.steps().get(id);
            if (step == null || step.spec().work() != Work.GENERATE || task == null
                    || !task.equals(step.task()) || step.attempt() != attempt) return fail(Code.STATE_CONFLICT);
            if (revision != snapshot.revision() || snapshot.invalid().containsKey(id)) return fail(Code.STALE_QUERY);
            if (step.state() == StepState.AWAITING_ACCEPTANCE) return ok(Unit.DONE);
            var fact = new Feedback(plan, id, revision, Fact.READY_TO_ACCEPT, task, attempt, null, null);
            var next = StepTransitions.feedback(snapshot, fact, false,
                    snapshot.blocks().get(id) == Block.SELF && PlanChange.resumable(id));
            return next.status() == Status.OK ? ok(Unit.DONE) : fail(Code.STATE_CONFLICT);
        });
    }

    /**
     * Read-only evidence for an explicit recovery. An absent operation permits only original-key
     * arbitration. A replacement requires a second check against a durable, matching FAILED row.
     */
    public CompletionStage<Result<Unit>> checkFeedback(Query query, OperationId operation, Feedback original,
                                                        long observed, Status expected) {
        return writes.read(query, () -> {
            var key = new OpKey(query.session().project(), Action.FEEDBACK, operation);
            var prior = OperationRepository.find(key);
            if (expected == Status.UNKNOWN) {
                if (prior != null) return fail(Code.PENDING);
            } else {
                if (prior == null || prior.status() != expected) return fail(Code.PENDING);
                String basis = WriteCoordinator.textBasis(Action.FEEDBACK, null, original, null, original.step());
                if (!prior.digest().equals(OperationRepository.digest(basis, null))) return fail(Code.OPERATION_MISMATCH);
                if (expected == Status.OK) return ok(Unit.DONE);
                if (expected != Status.FAILED) return fail(Code.STATE_CONFLICT);
            }
            var plan = PlanRepository.load(original.plan(), null);
            if (plan == null || plan.revision() != observed || original.expectedRevision() > observed) {
                return fail(Code.STALE_QUERY);
            }
            var id = original.step();
            var step = plan.steps().get(id);
            if (step == null || plan.invalid().containsKey(id) || step.spec().work() == Work.MANUAL
                    || !Objects.equals(original.task(), step.task()) || !Objects.equals(original.attempt(), step.attempt())
                    || original.fact() == Fact.STARTED && step.spec().work() != Work.REPLACE
                    || original.fact() == Fact.SAVED || original.fact() == Fact.PROGRESS) return fail(Code.STATE_CONFLICT);
            var unchanged = PlanRepository.unchangedSince(plan, step, original.expectedRevision());
            if (unchanged.status() != Status.OK) return unchanged;
            var current = new Feedback(plan.id(), id, observed, original.fact(), step.task(), step.attempt(), null, null);
            if (step.task() != null && current.fact() == Fact.READY_TO_ACCEPT && !PlanRepository.available(current)) {
                return fail(Code.STATE_CONFLICT);
            }
            var next = StepTransitions.feedback(plan, current, false,
                    plan.blocks().get(id) == Block.SELF && PlanChange.resumable(id));
            return next.status() == Status.OK ? ok(Unit.DONE) : fail(Code.STATE_CONFLICT);
        });
    }

    /** Offer a user-confirmed local recovery only after checking the original journal and dependencies. */
    public CompletionStage<Result<Fact>> resumeReplacement(Query query, UUID plan, UUID id, long revision) {
        return writes.read(query, () -> {
            var snapshot = PlanRepository.load(plan, null);
            var step = snapshot == null ? null : snapshot.steps().get(id);
            if (step == null || snapshot.revision() != revision || step.spec().work() != Work.REPLACE
                    || snapshot.blocks().get(id) != Block.SELF || snapshot.invalid().containsKey(id)) {
                return fail(Code.STATE_CONFLICT);
            }
            return ok(PlanChange.resumable(id) ? Fact.READY_TO_ACCEPT : Fact.STARTED);
        });
    }

    /**
     * Workbench recovery only. The public plan revision covers all branches and a projected
     * BLOCKED state can be transient. Verify the failed command and the step as recorded at
     * confirmation, then return the last durable revision of just that step in this snapshot.
     */
    public CompletionStage<Result<Long>> replacementProgress(Query query, UUID plan, UUID step, long observed,
                                                               Ref page, DraftMark submitted, OpKey key, long origin) {
        if (key.action() != Action.REPLACE_SLOTS || !key.project().equals(query.session().project())
                || origin < 0 || observed < origin) return completedFuture(fail(Code.INVALID_ARGUMENT));
        return writes.read(query, () -> PlanRepository.replacementProgress(
                plan, step, observed, page, submitted, key, origin));
    }

    /** Workbench metadata. Plan itself intentionally has no wall-clock field. */
    public CompletionStage<Result<Instant>> created(Query query, UUID plan) {
        return writes.read(query, () -> PlanRepository.created(plan));
    }

    static Code reserve(long seq, Write write, Action action) {
        return reserve(seq, write.step(), action);
    }

    static Code reserve(long seq, UUID step, Action action) {
        if (step == null) return null;
        return switch (action) {
            case FEEDBACK, SAVE_ASSET, SAVE_SHOTS, SAVE_NOVEL, SAVE_PAGE, REPLACE_SLOTS, ADOPT ->
                    sql().query("SELECT 1 FROM operation WHERE step_id=? AND seq<>? AND status='UNKNOWN' LIMIT 1",
                            row -> true, step.toString(), seq).isEmpty() ? null : Code.STATE_CONFLICT;
            default -> Code.STATE_CONFLICT;
        };
    }

    /** Internal app handoff after the generation side has isolated an uncertain attempt. */
    public CompletionStage<Result<Unit>> uncertain(Session session, UUID plan, UUID step, TaskId task,
                                                    int attempt, long revision) {
        return reconcile(session, plan, step, task, attempt, revision, false);
    }

    /** Only the same attempt confirmed running by the generation side may resume tracking. */
    public CompletionStage<Result<Unit>> resumeTracking(Session session, UUID plan, UUID step, TaskId task,
                                                        int attempt, long revision) {
        return reconcile(session, plan, step, task, attempt, revision, true);
    }

    private CompletionStage<Result<Unit>> reconcile(Session session, UUID plan, UUID id, TaskId task,
                                                     int attempt, long revision, boolean running) {
        record Read(Revision basis, Snapshot snapshot) {}
        return writes.read(new Query(session, UUID.randomUUID()), () ->
                ok(new Read(PlanRepository.revision(), PlanRepository.load(plan, null)))).thenComposeAsync(result -> {
            if (result.status() != Status.OK) return completedFuture(new Result<>(result.status(), null, result.problem()));
            var snapshot = result.value().snapshot();
            var step = snapshot == null ? null : snapshot.steps().get(id);
            if (step == null || revision != snapshot.revision() || snapshot.invalid().containsKey(id)
                    || task == null || !task.equals(step.task()) || step.attempt() != attempt
                    || snapshot.blocks().get(id) != Block.UNCERTAIN && step.state() != StepState.RUNNING) {
                return completedFuture(fail(Code.STATE_CONFLICT));
            }
            if (running == (step.state() == StepState.RUNNING)) return completedFuture(ok(Unit.DONE));
            var next = running
                    ? new Transition(new Step(step.spec(), StepState.RUNNING, null, task, attempt, "已核实原任务仍在运行"), null, null)
                    : StepTransitions.blocked(step, Block.UNCERTAIN, "生成结果未定，仅核对原任务，禁止重发");
            var changes = StepTransitions.changes(snapshot, next);
            return writes.<Unit>mutate(session, () -> {
                if (!result.value().basis().equals(PlanRepository.revision())
                        || !sql().query("SELECT 1 FROM operation WHERE step_id=? AND status='UNKNOWN'",
                        r -> true, id.toString()).isEmpty()) return fail(Code.STATE_CONFLICT);
                PlanRepository.apply(snapshot, changes, null);
                return ok(Unit.DONE);
            }).thenApply(committed -> {
                if (committed.status() == Status.OK) {
                    writes.publishSteps(session, null, changes.stream().map(Transition::step).toList());
                }
                return committed;
            });
        });
    }
}

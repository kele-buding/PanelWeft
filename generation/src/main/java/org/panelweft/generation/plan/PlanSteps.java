package org.panelweft.generation.plan;

import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import org.panelweft.api.*;
import org.panelweft.generation.store.*;
import org.panelweft.generation.task.TaskResults;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.api.StepState.*;

/** Reads Core projections and resolves frozen Requirement ordinals against the exact base. */
final class PlanSteps {
    private final Session session;
    private final UpdatePlanService plans;
    private final AssetQueryService assets;
    private final AssetCommandService commands;
    private final ProjectService projects;
    private final GenerationRepository repository;
    private final ProjectTxSupport tx;

    PlanSteps(Session session, UpdatePlanService plans, AssetQueryService assets,
              AssetCommandService commands, ProjectService projects,
              GenerationRepository repository, ProjectTxSupport tx) {
        this.session = Objects.requireNonNull(session);
        this.plans = Objects.requireNonNull(plans);
        this.assets = Objects.requireNonNull(assets);
        this.commands = Objects.requireNonNull(commands);
        this.projects = Objects.requireNonNull(projects);
        this.repository = Objects.requireNonNull(repository);
        this.tx = Objects.requireNonNull(tx);
    }

    private Query query() { return new Query(session, UUID.randomUUID()); }

    CompletionStage<Result<PlanContext>> read(Location entry) {
        if (!session.equals(entry.session()) || entry.plan() == null || entry.step() == null
                || entry.view() != View.PAGE && entry.view() != View.GENERATE
                || entry.exact() == null || entry.task() != null || entry.draft() != null
                || entry.compareWith() != null) {
            return reject("请选择当前项目中的确切计划步骤和正式版本");
        }
        return plans.get(query(), entry.plan()).thenCompose(result -> {
            if (result.status() != Status.OK) return PlanSteps.<PlanContext>failure(result);
            var plan = result.value();
            var step = plan.ordered().stream().filter(s -> s.spec().id().equals(entry.step()))
                    .findFirst().orElse(null);
            boolean page = entry.view() == View.PAGE;
            if (!plan.id().equals(entry.plan()) || step == null
                    || step.spec().work() != (page ? Work.REPLACE : Work.GENERATE)
                    || page && (!entry.exact().equals(step.spec().base()) || step.task() != null)) {
                return reject("计划、处理方式或目标版本与当前步骤不一致");
            }
            if (step.state() == WAITING) return reject("尚在等待前置步骤的正式成果");
            if (step.state() == BLOCKED && step.task() == null && !page) return reject(reason(step));
            return assets.detail(query(), step.spec().base()).thenCompose(detail -> {
                if (detail.status() != Status.OK) return failure(detail);
                var target = detail.value();
                var spec = step.spec();
                if (target.kind() != (page ? Kind.PAGE : Kind.FRAME)
                        || !spec.base().equals(target.info().ref())
                        || step.state() != DONE && !spec.base().equals(target.info().current())
                        || target.effective().size() != spec.inputs().size()) {
                    return reject("原稿或引用已改变，请回到计划核对");
                }
                var inputs = new ArrayList<Link>();
                for (int i = 0; i < spec.inputs().size(); i++) {
                    var item = spec.inputs().get(i);
                    var actual = item.existing();
                    if (actual == null) {
                        actual = plan.ordered().stream().filter(pre -> pre.state() == DONE
                                && pre.spec().id().equals(item.predecessor())).map(Step::result)
                                .findFirst().orElse(null);
                    }
                    var old = target.effective().get(i);
                    if (actual == null || !old.input().asset().equals(actual.asset())) {
                        return reject("前置步骤没有可核实的正式成果，不能代用当前版本");
                    }
                    inputs.add(new Link(actual, old.use(), old.position(), old.note(), null, null));
                }
                if (page) {
                    if (!(target.content() instanceof PageLayout layout) || layout.slots().size() != inputs.size()
                            || inputs.stream().anyMatch(link -> link.use() != Use.PANEL
                            || layout.slots().stream().noneMatch(s -> s.position().name().equals(link.position())))) {
                        return reject("页面格位与计划不符，请刷新");
                    }
                    return completedFuture(ok(new PlanContext(entry, plan, step, target, inputs, null)));
                }
                var shots = inputs.stream().filter(l -> l.use() == Use.SOURCE).toList();
                if (shots.size() != 1 || !shots.getFirst().input().equals(entry.exact())
                        || inputs.stream().anyMatch(l -> !Set.of(Use.CHARACTER, Use.SCENE, Use.SOURCE).contains(l.use()))) {
                    return reject("计划指定的分镜或生成输入不符");
                }
                return tx.read(session, () -> {
                    var bound = step.task();
                    if (bound == null) bound = PlanAttempts.queued(session, plan.id(), spec.id());
                    return ok(new PlanContext(entry, plan, step, target, inputs, bound));
                });
            });
        }).exceptionally(TaskResults::storageFailure);
    }

    static String reason(Step step) {
        return step.message() == null || step.message().isBlank()
                ? "步骤尚未就绪，请返回计划核对前置和原操作" : step.message();
    }

    static PlanFeedback request(PlanContext context, long revision, Fact fact, OpKey basis) {
        var step = context.step();
        var body = new Feedback(context.plan().id(), step.spec().id(), revision, fact, step.task(),
                step.attempt(), fact == Fact.SAVED ? basis : null, null);
        var seed = "generation/" + body.plan() + "/" + body.step() + "/" + revision + "/" + fact
                + "/" + (basis == null ? "" : basis.id().value());
        var id = new OperationId(UUID.nameUUIDFromBytes(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return new PlanFeedback(id, body, basis);
    }

    CompletionStage<Result<PlanContext>> report(PlanContext context, Fact fact, OpKey basis) {
        return report(context, request(context, context.plan().revision(), fact, basis), null);
    }

    CompletionStage<Result<PlanContext>> ready(PlanContext context, AttemptRecord attempt, CandidateId candidate) {
        var ready = request(context, context.plan().revision(), Fact.READY_TO_ACCEPT, null);
        if (context.step().state() != BLOCKED) return report(context, ready, attempt);
        // A second tab must not undo FAILED before the original ADOPT is delivered.
        return projects.pending(Optional.of(session)).thenCompose(inbox -> {
            if (inbox.status() != Status.OK) return unresolved();
            if (inbox.value().stream().anyMatch(item -> item.key().action() == Action.ADOPT
                    && candidate.equals(item.candidate()))) return reject("请先在候选中核对并确认原采用结果");
            return report(context, ready, attempt);
        });
    }

    /** If Core already advanced while the UI was away, finish delivery without another transition.
     * Older projects and steps started outside this workspace may have no B binding. */
    CompletionStage<Result<PlanContext>> verifyPage(PlanContext current) {
        var fact = current.step().state() == RUNNING ? Fact.STARTED : Fact.READY_TO_ACCEPT;
        var probe = request(current, current.plan().revision(), fact, null);
        return tx.read(session, () -> probe.latest(session)).thenCompose(original -> {
            if (original == null) return completedFuture(ok(current));
            if (!original.equals(request(current, original.body().expectedRevision(), fact, null))) return unresolved();
            return lookup(original.id(), original.body().step()).thenCompose(result ->
                    result.status() == Status.OK ? completedFuture(ok(current)) : failure(result));
        });
    }

    private CompletionStage<Result<PlanContext>> report(PlanContext context, PlanFeedback desired,
                                                         AttemptRecord ready) {
        var fact = desired.body().fact();
        var state = context.step().state();
        boolean valid = desired.body().expectedRevision() == context.plan().revision() && switch (fact) {
            case READY_TO_ACCEPT -> state == RUNNING || state == BLOCKED;
            case FAILED, CANCELLED -> state == AWAITING_ACCEPTANCE || state == RUNNING;
            case STARTED -> state == READY || state == BLOCKED && context.step().spec().work() == Work.REPLACE;
            case SAVED -> state == DONE;
            default -> false;
        };
        return tx.read(session, () -> desired.latest(session)).thenCompose(previous -> {
            var pointer = ready == null ? null : ready.readyFeedbackOperationId();
            if (previous == null && pointer == null) {
                if (!valid) return PlanSteps.<Receipt>reject("请核对原反馈和计划状态，必要时重新规划");
                return bindAndSend(desired, null, ready);
            }
            // V4 has the READY key only. Reconstruct its body only if its deterministic key still matches.
            if (previous == null && !desired.id().equals(pointer)) {
                return lookup(pointer, desired.body().step()).thenCompose(found ->
                        nextAfterVerified(context, desired, null, ready, found, valid));
            }
            var original = previous == null ? desired : previous;
            if (ready != null && !original.id().equals(pointer)
                    || !original.equals(request(context, original.body().expectedRevision(), fact, desired.basis()))) {
                return unresolved();
            }
            return recover(original.id(), original.body(), () -> valid && original.equals(desired)
                    ? send(original.id(), original.body()) : stale()).thenCompose(found ->
                    nextAfterVerified(context, desired, previous, ready, found, valid));
        }).thenCompose(result -> result.status() == Status.OK ? read(context.entry()) : failure(result));
    }

    /** A retained candidate or page may become ready again after a verified failed save. */
    private CompletionStage<Result<Receipt>> nextAfterVerified(PlanContext context, PlanFeedback desired,
                                                                PlanFeedback previous, AttemptRecord ready,
                                                                Result<Receipt> result, boolean valid) {
        var fact = desired.body().fact();
        var state = context.step().state();
        // A cancelled page restarts from STARTED. Each new cycle must first verify the old binding.
        boolean retry = fact == Fact.READY_TO_ACCEPT && state == BLOCKED
                || context.step().spec().work() == Work.REPLACE
                && (fact == Fact.STARTED && state == BLOCKED || fact == Fact.READY_TO_ACCEPT && state == RUNNING);
        if (result.status() == Status.OK && valid && retry && !desired.equals(previous)
                && (previous != null || ready != null && !desired.id().equals(ready.readyFeedbackOperationId()))) {
            return bindAndSend(desired, previous, ready);
        }
        return completedFuture(result);
    }

    CompletionStage<Result<Receipt>> bindAndSend(PlanFeedback desired, PlanFeedback prior,
                                                   AttemptRecord ready) {
        return tx.write(session, () -> desired.bind(session, prior, ready), bound -> bound)
                .thenCompose(bound -> bound ? send(desired.id(), desired.body()) : unresolved());
    }

    CompletionStage<Result<Receipt>> send(OperationId id, Feedback feedback) {
        var write = new Write(session, id, null, null, feedback.step());
        return completedFuture(write).thenCompose(w -> plans.feedback(w, feedback))
                .thenCompose(reply -> reply.status() == Status.UNKNOWN ? completedFuture(reply)
                        : check(id, feedback.step(), reply, null, null))
                .exceptionally(error -> unknown());
    }

    CompletionStage<Result<Receipt>> lookup(OperationId id, UUID step) {
        return check(id, step, null, null, null);
    }

    CompletionStage<Result<Receipt>> recover(OperationId id, Feedback original,
                                              Supplier<CompletionStage<Result<Receipt>>> onMissing) {
        return check(id, original.step(), null, original, onMissing);
    }

    /** Outer query failure and accepted-but-pending must never cause a write. An empty lookup is
     * not proof of rollback. Only Core's same-key, same-body arbitration can close the admission gap. */
    private CompletionStage<Result<Receipt>> check(OperationId id, UUID step, Result<Receipt> direct,
                                                    Feedback original,
                                                    Supplier<CompletionStage<Result<Receipt>>> onMissing) {
        var key = new OpKey(session.project(), Action.FEEDBACK, id);
        return completedFuture(key).thenCompose(k -> commands.receipt(query(), k)).thenCompose(result -> {
            if (result.status() != Status.OK || !key.equals(result.value().key())) return unresolved();
            var outcome = result.value().outcome();
            if (outcome.status() == Status.UNKNOWN) {
                if (onMissing == null) return unresolved();
                return projects.pending(Optional.of(session)).thenCompose(inbox -> {
                    if (inbox.status() != Status.OK || inbox.value().stream().anyMatch(p -> key.equals(p.key()))) {
                        return unresolved();
                    }
                    return onMissing.get();
                });
            }
            if (direct != null && !direct.equals(outcome) || outcome.status() == Status.OK
                    && !outcome.value().objects().equals(List.of(step))) return unresolved();
            // A negative receipt has no objects. Require Core to compare the exact original digest
            // before interpreting or acknowledging it. The terminal record makes this a read-only replay.
            if (direct == null && outcome.status() != Status.OK) {
                return original == null ? unresolved() : send(id, original);
            }
            return projects.acknowledge(Optional.of(session), key, outcome.status()).handle((ack, error) -> outcome);
        }).exceptionally(error -> unknown());
    }

    CompletionStage<Boolean> confirmedFailure(TaskId task, CandidateId candidate, OpKey key) {
        if (key == null || key.action() != Action.ADOPT || !key.project().equals(session.project())) {
            return completedFuture(false);
        }
        return projects.pending(Optional.of(session)).thenCompose(pending -> {
            if (pending.status() != Status.OK || pending.value().stream().noneMatch(item ->
                    item.key().equals(key) && task.value().equals(item.subject()) && candidate.equals(item.candidate())
                            && item.status() == Status.FAILED)) return completedFuture(false);
            return commands.receipt(query(), key).thenApply(read -> read.status() == Status.OK
                    && key.equals(read.value().key()) && read.value().outcome().status() == Status.FAILED);
        });
    }

    static <T> Result<T> ok(T value) { return new Result<>(Status.OK, value, null); }
    static <T> CompletionStage<Result<T>> failure(Result<?> source) {
        return completedFuture(new Result<>(source.status(), null, source.problem()));
    }
    static <T> CompletionStage<Result<T>> stale() {
        return completedFuture(new Result<>(Status.FAILED, null, new Problem(Code.STALE_QUERY,
                "原反馈依据已变化，请返回计划核对或重新规划", null, UUID.randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null)));
    }
    static <T> CompletionStage<Result<T>> reject(String message) {
        return completedFuture(new Result<>(Status.FAILED, null, new Problem(Code.STATE_CONFLICT,
                message, null, UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null)));
    }
    static <T> CompletionStage<Result<T>> unresolved() { return completedFuture(unknown()); }
    static <T> Result<T> unknown() {
        return new Result<>(Status.UNKNOWN, null, new Problem(Code.PENDING,
                "原反馈结果未核实，请核对原任务或步骤，勿重新生成", null, UUID.randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null));
    }
}

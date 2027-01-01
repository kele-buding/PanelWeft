package org.panelweft.generation.plan;

import java.util.*;
import java.util.concurrent.CompletionStage;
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

    /** A fact at the same Core revision has one stable identity across reopens, including page steps. */
    static OperationId key(PlanContext context, Fact fact, OpKey saved) {
        var seed = "generation/" + context.plan().id() + "/" + context.step().spec().id() + "/"
                + context.plan().revision() + "/" + fact + "/" + (saved == null ? "" : saved.id().value());
        return new OperationId(UUID.nameUUIDFromBytes(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    CompletionStage<Result<PlanContext>> report(PlanContext context, Fact fact, OpKey saved) {
        var step = context.step();
        var feedback = new Feedback(context.plan().id(), step.spec().id(), context.plan().revision(),
                fact, step.task(), step.attempt(), saved, null);
        return send(key(context, fact, saved), feedback).thenCompose(result -> result.status() == Status.OK
                ? read(context.entry()) : failure(result));
    }

    /** An UNKNOWN direct result can only lead to an explicit lookup, never to automatic inference. */
    CompletionStage<Result<Receipt>> send(OperationId id, Feedback feedback) {
        var write = new Write(session, id, null, null, feedback.step());
        return completedFuture(write).thenCompose(w -> plans.feedback(w, feedback))
                .thenCompose(reply -> reply.status() == Status.UNKNOWN ? completedFuture(reply)
                        : lookup(id, feedback.step()).thenApply(checked ->
                        checked.equals(reply) ? checked : PlanSteps.<Receipt>unknown()))
                .exceptionally(error -> unknown());
    }

    CompletionStage<Result<Receipt>> lookup(OperationId id, UUID step) {
        var key = new OpKey(session.project(), Action.FEEDBACK, id);
        return commands.receipt(query(), key).thenCompose(result -> {
            if (result.status() != Status.OK || !key.equals(result.value().key())) return unresolved();
            var outcome = result.value().outcome();
            if (outcome.status() == Status.UNKNOWN || outcome.status() == Status.OK
                    && !outcome.value().objects().equals(List.of(step))) return unresolved();
            // A failed ACK leaves a project inbox item, without changing the verified operation.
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
    static <T> CompletionStage<Result<T>> reject(String message) {
        return completedFuture(new Result<>(Status.FAILED, null, new Problem(Code.STATE_CONFLICT,
                message, null, UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null)));
    }
    static <T> CompletionStage<Result<T>> unresolved() { return completedFuture(unknown()); }
    static <T> Result<T> unknown() {
        return new Result<>(Status.UNKNOWN, null, new Problem(Code.PENDING,
                "原反馈结果未核实，请核对原任务或步骤，未再次发送", null, UUID.randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null));
    }
}

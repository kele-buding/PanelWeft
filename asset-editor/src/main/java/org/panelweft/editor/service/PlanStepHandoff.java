package org.panelweft.editor.service;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.Edit;
import org.panelweft.api.Fact;
import org.panelweft.api.Feedback;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.Plan;
import org.panelweft.api.Problem;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Requirement;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Step;
import org.panelweft.api.StepSpec;
import org.panelweft.api.StepState;
import org.panelweft.api.Unit;
import org.panelweft.api.UpdatePlanService;
import org.panelweft.api.Work;
import org.panelweft.api.Write;
import org.panelweft.editor.model.PlanMode;
import org.panelweft.editor.model.SaveAttempt;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.ui.Location;

/**
 * A-D02 manual plan-step handoff. Opening a step only locates it; the user must explicitly
 * start it, which sends an independent STARTED feedback and re-reads the plan before the
 * editor becomes ACTIVE. Any failed feedback, stale revision, changed target or unresolved
 * unknown blocks formal saves. Only an explicit exit turns the editor back into an ordinary
 * independent editor (Write.step=null). A confirmed save failure on a still-valid manuscript
 * is reported through FAILED and then READY_TO_ACCEPT; the re-save stays restricted to the
 * same protected draft. Feedback UNKNOWN keeps its original key and is only verified through
 * receipt()/acknowledge(); SAVED is never sent to advance a step.
 */
public final class PlanStepHandoff implements AutoCloseable {
    public record StepContext(UUID plan, UUID step, Ref base, long revision, PlanMode mode, String reason) { }

    @FunctionalInterface
    public interface ManuscriptCheck {
        Result<Unit> check(SaveAttempt failed);
    }

    private final Session session;
    private final UpdatePlanService plans;
    private final ProjectService projects;
    private final AssetCommandService commands;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;

    private final RequestToken loadToken = new RequestToken();
    private final RequestToken startToken = new RequestToken();
    private final RequestToken reloadToken = new RequestToken();
    private final RequestToken recoveryToken = new RequestToken();
    private final RequestToken verifyToken = new RequestToken();
    private final RequestToken readToken = new RequestToken();

    private UUID planId;
    private UUID stepId;
    private PlanMode mode = PlanMode.NONE;
    private Step step;
    private long expectedRevision;
    private Ref targetBase;
    private List<Requirement> inputs = List.of();
    private String blockReason;
    private Problem problem;
    private SaveAttempt retrySource;
    private UUID activeStepId;
    private SaveAttempt recoverySource;
    private ManuscriptCheck recoveryCheck;
    private Write activeFeedbackWrite;
    private OpKey activeFeedbackKey;
    private Fact activeFeedbackFact;
    private PlanMode activeFeedbackPhase;
    private Problem ackProblem;
    /** Already applied feedback results whose delivery acknowledgement still needs the original key. */
    private final Map<OpKey, Status> pendingAcks = new LinkedHashMap<>();
    private final Set<OpKey> ackInFlight = new java.util.HashSet<>();
    private boolean closed;

    public PlanStepHandoff(Session session, UpdatePlanService plans, ProjectService projects,
                           AssetCommandService commands, UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        this.session = Objects.requireNonNull(session, "session");
        this.plans = Objects.requireNonNull(plans, "plans");
        this.projects = Objects.requireNonNull(projects, "projects");
        this.commands = commands;
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
    }

    public Session session() { return session; }
    public UUID planId() { return planId; }
    public UUID stepId() { return stepId; }
    public PlanMode mode() { return mode; }
    public Step step() { return step; }
    public long expectedRevision() { return expectedRevision; }
    public Ref targetBase() { return targetBase; }
    public List<Requirement> inputs() { return inputs; }
    public String blockReason() { return blockReason; }
    public Problem problem() { return problem; }
    public SaveAttempt retrySource() { return retrySource; }
    public boolean feedbackUnknown() { return mode == PlanMode.FEEDBACK_UNKNOWN; }
    public OpKey activeFeedbackKey() { return activeFeedbackKey; }
    public Problem ackProblem() { return ackProblem; }
    public Set<OpKey> pendingAcknowledgements() { return Set.copyOf(pendingAcks.keySet()); }
    public boolean acknowledging() { return !ackInFlight.isEmpty(); }
    public boolean closed() { return closed; }

    /** True when Location carried a plan or step identity (complete or incomplete). */
    public boolean planContext() {
        return planId != null || stepId != null;
    }

    /** True for the only two modes that allow an independent formal save without a step. */
    public boolean independent() {
        return !planContext() || mode == PlanMode.EXITED;
    }

    public boolean isActive() {
        return mode == PlanMode.ACTIVE;
    }

    public boolean restricted() {
        return mode == PlanMode.ACTIVE && retrySource != null;
    }

    /** Local save permission. Context freshness is re-verified by revalidate() before dispatch. */
    public boolean canSave() {
        if (closed) return false;
        return switch (mode) {
            case NONE, EXITED, ACTIVE -> true;
            default -> false;
        };
    }

    /** The step UUID carried by Write.step, only while ACTIVE. */
    public UUID activeStepId() {
        return mode == PlanMode.ACTIVE ? stepId : null;
    }

    /** True while a feedback/save/recovery is in flight or unresolved; exit is refused. */
    public boolean busy() {
        return mode == PlanMode.STARTING || mode == PlanMode.RESTORING || mode == PlanMode.FEEDBACK_UNKNOWN;
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
    }

    private void changed() {
        if (!closed) listener.run();
    }

    private <T> CompletionStage<Result<T>> read(Supplier<CompletionStage<Result<T>>> call) {
        return ui.deliver(() -> {
            try {
                return EditorResults.guard(call.get());
            } catch (RuntimeException failure) {
                return EditorResults.completedFailure(Code.PERSISTENCE_ERROR);
            }
        });
    }

    private <T> CompletionStage<Result<T>> write(Supplier<CompletionStage<Result<T>>> call) {
        return ui.deliver(() -> {
            try {
                return EditorResults.guardWrite(call.get());
            } catch (RuntimeException failure) {
                return EditorResults.completed(new Result<>(Status.UNKNOWN, null,
                        EditorResults.problem(Code.PENDING, "计划反馈结果待核对，请只核对原操作", null)));
            }
        });
    }

    private CompletionStage<Result<Plan>> fetchPlan() {
        return read(() -> plans.get(new Query(session, UUID.randomUUID()), planId));
    }

    private Step findStep(Plan plan) {
        if (plan == null || stepId == null) return null;
        for (Step item : plan.ordered()) {
            if (stepId.equals(item.spec().id())) return item;
        }
        return null;
    }

    private static boolean inputsSatisfied(Plan plan, StepSpec spec) {
        for (Requirement requirement : spec.inputs()) {
            if (requirement.predecessor() == null) continue;
            boolean done = plan.ordered().stream().anyMatch(candidate ->
                    requirement.predecessor().equals(candidate.spec().id()) && candidate.state() == StepState.DONE);
            if (!done) return false;
        }
        return true;
    }

    /** Project the immutable ordered requirements onto the original frame's exact link positions. */
    CompletionStage<Result<List<Link>>> frameInputs(Ref base, List<Link> original) {
        return fetchPlan().thenApply(read -> {
            if (read.status() != Status.OK) return new Result<>(read.status(), null, read.problem());
            var plan = read.value();
            var owner = findStep(plan);
            if (!live() || !plan.id().equals(planId) || owner == null || owner.spec().work() != Work.MANUAL
                    || !base.equals(owner.spec().base()) || owner.spec().inputs().size() != original.size()
                    || owner.state() == StepState.WAITING || owner.state() == StepState.DONE) {
                return EditorResults.failed(Code.STATE_CONFLICT, "画格或计划依据已变化，请返回计划核对");
            }
            var links = new java.util.ArrayList<Link>();
            for (int i = 0; i < original.size(); i++) {
                var old = original.get(i);
                var input = owner.spec().inputs().get(i);
                var ref = input.existing() != null ? input.existing() : plan.ordered().stream()
                        .filter(s -> s.spec().id().equals(input.predecessor()) && s.state() == StepState.DONE)
                        .map(Step::result).filter(Objects::nonNull).findFirst().orElse(null);
                if (ref == null || !ref.asset().equals(old.input().asset())) {
                    return EditorResults.failed(Code.STATE_CONFLICT, "计划输入与原画格引用不符，请返回计划核对");
                }
                links.add(new Link(ref, old.use(), old.position(), old.note(), old.sourceNovel(), old.chapterIndex()));
            }
            return EditorResults.ok(List.copyOf(links));
        });
    }

    private boolean targetMatches(Ref base) {
        return base != null && targetBase != null && base.equals(targetBase);
    }

    private void block(String reason, Problem source) {
        mode = PlanMode.BLOCKED;
        blockReason = reason;
        problem = source;
    }

    private static String describe(Problem problem) {
        return problem == null ? "计划步骤不可用" : problem.message();
    }

    // ---------------------------------------------------------------- open / locate

    /** Reads the plan only to locate the step. It never sends STARTED. */
    public CompletionStage<Result<Optional<StepContext>>> load(Location target) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (target == null || (target.plan() == null && target.step() == null)) {
            mode = PlanMode.NONE;
            return EditorResults.completed(EditorResults.ok(Optional.empty()));
        }
        planId = target.plan();
        stepId = target.step();
        mode = PlanMode.LOCATED;
        if (planId == null || stepId == null) {
            block("计划步骤标识不完整", null);
            changed();
            return EditorResults.completed(EditorResults.ok(Optional.of(context())));
        }
        long token = loadToken.next();
        return fetchPlan().thenCompose(read -> ui.deliver(() -> {
            if (!live() || !loadToken.accepts(token)) return EditorResults.completedFailure(Code.SESSION_INVALID);
            if (read.status() != Status.OK) {
                block("计划读取失败，请重读计划", read.problem());
                changed();
                return EditorResults.completed(EditorResults.ok(Optional.of(context())));
            }
            applyLocatedPlan(read.value(), target);
            changed();
            return EditorResults.completed(EditorResults.ok(Optional.of(context())));
        }));
    }

    private void applyLocatedPlan(Plan plan, Location target) {
        expectedRevision = plan.revision();
        Step found = findStep(plan);
        if (found == null) {
            block("步骤不存在", null);
            return;
        }
        step = found;
        targetBase = found.spec().base();
        inputs = found.spec().inputs();
        if (found.spec().work() != Work.MANUAL) {
            block("不是手动更新步骤", null);
            return;
        }
        if (target != null && target.exact() != null && !target.exact().equals(targetBase)
                || target != null && target.exact() == null && target.asset() != null
                && !target.asset().equals(targetBase.asset())) {
            block("步骤目标与打开的编辑对象不符", null);
            return;
        }
        if (found.state() != StepState.READY) {
            block(reasonForState(found.state()), null);
            return;
        }
        if (!inputsSatisfied(plan, found.spec())) {
            block("前置步骤尚未完成", null);
            return;
        }
        mode = PlanMode.LOCATED;
        blockReason = null;
        problem = null;
    }

    private static String reasonForState(StepState state) {
        return switch (state) {
            case WAITING -> "等待前置步骤完成";
            case RUNNING -> "步骤已在执行中，请重读计划核对";
            case AWAITING_ACCEPTANCE -> "步骤等待确认，请重读计划核对";
            case BLOCKED -> "步骤当前受阻，请重读计划核对";
            case DONE -> "步骤已完成";
            case READY -> "步骤可执行";
        };
    }

    private StepContext context() {
        return new StepContext(planId, stepId, targetBase, expectedRevision, mode, blockReason);
    }

    // ---------------------------------------------------------------- explicit start

    /** User-confirmed start: re-reads the plan, sends STARTED, then re-reads RUNNING. */
    public CompletionStage<Result<Step>> start() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (mode == PlanMode.EXITED) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "已退出计划编辑，不能开始旧步骤"));
        }
        if (mode != PlanMode.LOCATED || step == null || step.state() != StepState.READY) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前步骤不能开始"));
        }
        long token = startToken.next();
        mode = PlanMode.STARTING;
        blockReason = null;
        problem = null;
        changed();
        return fetchPlan().thenCompose(read -> ui.deliver(() -> {
            if (!live() || !startToken.accepts(token) || mode == PlanMode.EXITED)
                return EditorResults.completedFailure(Code.SESSION_INVALID);
            if (read.status() != Status.OK) {
                block("计划读取失败，请重读计划", read.problem());
                changed();
                return EditorResults.completed(new Result<Step>(read.status(), null, read.problem()));
            }
            Plan plan = read.value();
            Step found = findStep(plan);
            String invalid = validateStart(plan, found);
            if (invalid != null) {
                block(invalid, null);
                changed();
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, invalid));
            }
            expectedRevision = plan.revision();
            step = found;
            targetBase = found.spec().base();
            inputs = found.spec().inputs();
            OperationId opId = new OperationId(UUID.randomUUID());
            Write write = new Write(session, opId, null, null, stepId);
            Feedback feedback = new Feedback(planId, stepId, expectedRevision, Fact.STARTED,
                    null, null, null, null);
            return sendFeedback(write, feedback, Fact.STARTED, PlanMode.STARTING);
        }));
    }

    private String validateStart(Plan plan, Step found) {
        if (found == null) return "步骤不存在";
        if (plan.revision() != expectedRevision) return "计划修订已变化，请重读计划";
        if (found.spec().work() != Work.MANUAL) return "不是手动更新步骤";
        if (!targetBase.equals(found.spec().base())) return "步骤目标已变化";
        if (found.state() != StepState.READY) return reasonForState(found.state());
        if (!inputsSatisfied(plan, found.spec())) return "前置步骤尚未完成";
        return null;
    }

    private CompletionStage<Result<Step>> sendFeedback(Write write, Feedback feedback, Fact fact, PlanMode phase) {
        OpKey key = new OpKey(session.project(), Action.FEEDBACK, write.id());
        activeFeedbackWrite = write;
        activeFeedbackKey = key;
        activeFeedbackFact = fact;
        activeFeedbackPhase = phase;
        return write(() -> plans.feedback(write, feedback)).thenCompose(result -> {
            final Result<Receipt> reply = result == null
                    ? new Result<>(Status.UNKNOWN, null,
                    EditorResults.problem(Code.PENDING, "计划反馈结果待核对", null))
                    : result;
            return ui.<Result<Step>>deliver(() -> {
            if (!live()) return EditorResults.completed(new Result<Step>(Status.FAILED, null,
                    EditorResults.problem(Code.SESSION_INVALID, "会话已失效", null)));
            return switch (reply.status()) {
                case OK -> {
                    acknowledge(key, Status.OK);
                    activeFeedbackKey = null;
                    yield afterFeedbackOk(fact, phase);
                }
                case CHECK, FAILED -> {
                    acknowledge(key, reply.status());
                    activeFeedbackKey = null;
                    block("计划反馈失败：" + describe(reply.problem()), reply.problem());
                    changed();
                    yield EditorResults.completed(new Result<Step>(reply.status(), null, reply.problem()));
                }
                case UNKNOWN -> {
                    mode = PlanMode.FEEDBACK_UNKNOWN;
                    problem = reply.problem();
                    blockReason = "计划反馈结果待核对，请只核对原操作";
                    changed();
                    yield EditorResults.completed(new Result<Step>(Status.UNKNOWN, null, reply.problem()));
                }
            };
        });
        });
    }

    /** After a feedback OK: re-read the plan and only advance the local mode when it matches. */
    private CompletionStage<Result<Step>> afterFeedbackOk(Fact fact, PlanMode phase) {
        long token = recoveryToken.next();
        return fetchPlan().thenCompose(read -> ui.<Result<Step>>deliver(() -> {
            if (!live() || !recoveryToken.accepts(token) || mode == PlanMode.EXITED) {
                return EditorResults.completed(new Result<Step>(Status.FAILED, null,
                        EditorResults.problem(Code.SESSION_INVALID, "会话已失效", null)));
            }
            if (read.status() != Status.OK) {
                block("计划复读失败，请重读计划", read.problem());
                changed();
                return EditorResults.completed(new Result<Step>(read.status(), null, read.problem()));
            }
            Plan plan = read.value();
            Step found = findStep(plan);
            expectedRevision = plan.revision();
            step = found;
            if (found == null) {
                block("步骤不存在", null);
                changed();
                return EditorResults.completed(new Result<Step>(Status.FAILED, null,
                        EditorResults.problem(Code.STATE_CONFLICT, "步骤不存在", null)));
            }
            targetBase = found.spec().base();
            inputs = found.spec().inputs();
            if (fact == Fact.STARTED) {
                if (found.state() == StepState.RUNNING && inputsSatisfied(plan, found.spec())) {
                    mode = PlanMode.ACTIVE;
                    blockReason = null;
                    problem = null;
                    changed();
                    return EditorResults.completed(EditorResults.ok(found));
                }
                block("步骤未进入执行状态：" + reasonForState(found.state()), null);
                changed();
                return EditorResults.completed(new Result<Step>(Status.FAILED, null,
                        EditorResults.problem(Code.STATE_CONFLICT, blockReason, null)));
            }
            if (fact == Fact.FAILED) {
                if (found.state() == StepState.BLOCKED) {
                    return continueReadyToAccept(plan, found).thenApply(unit -> unit.status() == Status.OK
                            ? EditorResults.ok(found) : new Result<Step>(unit.status(), null, unit.problem()));
                }
                block("步骤未进入受阻状态：" + reasonForState(found.state()), null);
                changed();
                return EditorResults.completed(new Result<Step>(Status.FAILED, null,
                        EditorResults.problem(Code.STATE_CONFLICT, blockReason, null)));
            }
            // READY_TO_ACCEPT
            if (found.state() == StepState.AWAITING_ACCEPTANCE && inputsSatisfied(plan, found.spec())) {
                SaveAttempt source = recoverySource;
                if (source == null || recoveryCheck == null || recoveryCheck.check(source).status() != Status.OK) {
                    block("原稿已变化，不能恢复受限重存", null);
                    changed();
                    return EditorResults.completed(new Result<Step>(Status.FAILED, null,
                            EditorResults.problem(Code.STATE_CONFLICT, blockReason, null)));
                }
                retrySource = source;
                mode = PlanMode.ACTIVE;
                blockReason = null;
                problem = null;
                changed();
                return EditorResults.completed(EditorResults.ok(found));
            }
            block("步骤未进入待采纳状态：" + reasonForState(found.state()), null);
            changed();
            return EditorResults.completed(new Result<Step>(Status.FAILED, null,
                    EditorResults.problem(Code.STATE_CONFLICT, blockReason, null)));
        }));
    }

    // ---------------------------------------------------------------- save gating

    /**
     * Re-reads the plan before a formal save is dispatched. Returns the step UUID to put in
     * Write.step (or null when independent). The read is delivered on the UI thread.
     */
    public CompletionStage<Result<UUID>> revalidate(DraftId draftId, long sequence, Edit snapshot, Ref rebaseTo) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!planContext()) return EditorResults.completed(EditorResults.ok(null));
        if (mode == PlanMode.EXITED) return EditorResults.completed(EditorResults.ok(null));
        if (mode == PlanMode.FEEDBACK_UNKNOWN) {
            return EditorResults.completed(new Result<>(Status.UNKNOWN, null,
                    EditorResults.problem(Code.PENDING, "计划反馈结果待核对，请只核对原操作", null)));
        }
        if (mode != PlanMode.ACTIVE) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT,
                    blockReason == null ? "计划步骤当前不可保存" : blockReason));
        }
        long token = recoveryToken.next();
        return fetchPlan().thenCompose(read -> ui.deliver(() -> {
            if (!live() || !recoveryToken.accepts(token) || mode == PlanMode.EXITED)
                return EditorResults.completedFailure(Code.SESSION_INVALID);
            if (read.status() != Status.OK) {
                block("计划复验失败，请重读计划", read.problem());
                changed();
                return EditorResults.completed(new Result<UUID>(read.status(), null, read.problem()));
            }
            Plan plan = read.value();
            Step found = findStep(plan);
            String invalid = validateActive(plan, found, draftId, sequence, snapshot, rebaseTo);
            if (invalid != null) {
                block(invalid, null);
                changed();
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, invalid));
            }
            expectedRevision = plan.revision();
            step = found;
            targetBase = found.spec().base();
            inputs = found.spec().inputs();
            changed();
            return EditorResults.completed(EditorResults.ok(stepId));
        }));
    }

    private String validateActive(Plan plan, Step found, DraftId draftId, long sequence, Edit snapshot, Ref rebaseTo) {
        if (found == null) return "步骤不存在";
        if (plan.revision() != expectedRevision) return "计划修订已变化，请重读计划";
        if (found.spec().work() != Work.MANUAL) return "不是手动更新步骤";
        if (!targetBase.equals(found.spec().base())) return "步骤目标已变化";
        if (!inputsSatisfied(plan, found.spec())) return "前置步骤尚未完成";
        if (retrySource == null) {
            if (found.state() != StepState.RUNNING) return "步骤不在执行状态，请重读计划";
        } else {
            if (found.state() != StepState.AWAITING_ACCEPTANCE) return "步骤不在待确认状态，请重读计划";
            if (!sameRetry(draftId, sequence, snapshot)) return "仅允许重存受保护的同一原稿";
            if (rebaseTo != null) return "受限重存不能改稿或重定基准";
        }
        if (rebaseTo != null && rebaseTo.asset().equals(targetBase.asset()) && !rebaseTo.equals(targetBase)) {
            return "计划目标版本已变化";
        }
        return null;
    }

    private boolean sameRetry(DraftId draftId, long sequence, Edit snapshot) {
        SaveAttempt source = retrySource;
        if (source == null || draftId == null || !draftId.equals(source.submitted().draft())) return false;
        if (source.snapshotSeq() != sequence) return false;
        return source.snapshot() == null || sameEdit(source.snapshot(), snapshot);
    }

    private static boolean sameEdit(Edit first, Edit second) {
        if (Objects.equals(first, second)) return true;
        if (first instanceof AssetEdit a && second instanceof AssetEdit b
                && a.kind() == Kind.FRAME && b.kind() == Kind.FRAME) {
            return Objects.equals(a.base(), b.base())
                    && Objects.equals(a.baseLinkRevision(), b.baseLinkRevision())
                    && Objects.equals(a.name(), b.name())
                    && Objects.equals(a.content(), b.content())
                    && Objects.equals(a.inputs(), b.inputs())
                    && Objects.equals(a.sourceNote(), b.sourceNote())
                    && Objects.equals(a.changeNote(), b.changeNote());
        }
        return false;
    }

    // ---------------------------------------------------------------- after formal save

    /** Called on the UI thread after a stepped save was applied OK. Core already made it DONE. */
    public void onSaveCommitted(SaveAttempt attempt) {
        if (attempt == null || attempt.write().step() == null || !planContext() || !live()
                || mode == PlanMode.EXITED) return;
        mode = PlanMode.BLOCKED;
        blockReason = "已提交，正在核对步骤与正式结果";
        activeStepId = null;
        retrySource = null;
        problem = null;
        changed();
        long token = readToken.next();
        fetchPlan().thenAccept(read -> ui.run(() -> {
            if (!live() || !readToken.accepts(token) || mode == PlanMode.EXITED) return;
            if (read.status() != Status.OK) {
                block("保存已提交，计划重读失败，请重读计划核对", read.problem());
                changed();
                return;
            }
            Plan plan = read.value();
            expectedRevision = plan.revision();
            Step found = findStep(plan);
            step = found;
            if (found != null && found.state() == StepState.DONE) {
                blockReason = "步骤已完成";
                problem = null;
            } else {
                blockReason = "保存已提交，步骤状态待核对，请重读计划";
            }
            changed();
        }));
    }

    /** Called on the UI thread when a stepped formal save ends in a definite FAILED. */
    public void beginRecovery(SaveAttempt attempt) {
        if (attempt == null || attempt.write().step() == null || !planContext() || !live()) return;
        mode = PlanMode.RESTORING;
        blockReason = "保存失败，正在核对步骤与原稿";
        problem = attempt.problem();
        retrySource = null;
        recoverySource = attempt;
        changed();
    }

    /**
     * Verifies the original failure with the plan, reports FAILED when needed, then reports
     * READY_TO_ACCEPT only when the manuscript and prerequisites are still valid. A successful
     * re-read returns to a restricted ACTIVE that only accepts the same protected draft.
     */
    public CompletionStage<Result<Unit>> recoverAfterSaveFailure(SaveAttempt failed, ManuscriptCheck check) {
        if (failed == null || failed.write().step() == null || !planContext() || !live()) {
            return EditorResults.completed(EditorResults.ok(Unit.DONE));
        }
        recoverySource = failed;
        recoveryCheck = check;
        long token = recoveryToken.next();
        mode = PlanMode.RESTORING;
        blockReason = "保存失败，正在核对步骤与原稿";
        changed();
        return fetchPlan().thenCompose(read -> ui.deliver(() -> {
            if (!live() || !recoveryToken.accepts(token)) return EditorResults.completedFailure(Code.SESSION_INVALID);
            if (read.status() != Status.OK) {
                block("计划读取失败，请重读计划", read.problem());
                changed();
                return EditorResults.completed(new Result<Unit>(read.status(), null, read.problem()));
            }
            Plan plan = read.value();
            Step found = findStep(plan);
            expectedRevision = plan.revision();
            step = found;
            if (found == null) {
                block("步骤不存在", null);
                changed();
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "步骤不存在"));
            }
            targetBase = found.spec().base();
            inputs = found.spec().inputs();
            if (found.state() == StepState.RUNNING || found.state() == StepState.AWAITING_ACCEPTANCE) {
                OperationId opId = new OperationId(UUID.randomUUID());
                Write write = new Write(session, opId, null, null, stepId);
                String reason = failed.problem() == null ? "保存失败，请核对原稿" : failed.problem().message();
                Feedback feedback = new Feedback(planId, stepId, plan.revision(), Fact.FAILED,
                        null, null, null, reason);
                return sendRecoveryFeedback(write, feedback, Fact.FAILED);
            }
            if (found.state() == StepState.BLOCKED) {
                return continueReadyToAccept(plan, found);
            }
            block("步骤状态不允许恢复：" + reasonForState(found.state()), null);
            changed();
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, blockReason));
        }));
    }

    private CompletionStage<Result<Unit>> sendRecoveryFeedback(Write write, Feedback feedback, Fact fact) {
        OpKey key = new OpKey(session.project(), Action.FEEDBACK, write.id());
        activeFeedbackWrite = write;
        activeFeedbackKey = key;
        activeFeedbackFact = fact;
        activeFeedbackPhase = PlanMode.RESTORING;
        return write(() -> plans.feedback(write, feedback)).thenCompose(result -> {
            final Result<Receipt> reply = result == null
                    ? new Result<>(Status.UNKNOWN, null,
                    EditorResults.problem(Code.PENDING, "计划反馈结果待核对", null))
                    : result;
            return ui.<Result<Unit>>deliver(() -> {
            if (!live()) return EditorResults.completed(new Result<Unit>(Status.FAILED, null,
                    EditorResults.problem(Code.SESSION_INVALID, "会话已失效", null)));
            if (reply.status() == Status.OK) {
                acknowledge(key, Status.OK);
                activeFeedbackKey = null;
                long token = recoveryToken.next();
                return fetchPlan().thenCompose(read -> ui.<Result<Unit>>deliver(() -> {
                    if (!live() || !recoveryToken.accepts(token)) {
                        return EditorResults.completed(new Result<Unit>(Status.FAILED, null,
                                EditorResults.problem(Code.SESSION_INVALID, "会话已失效", null)));
                    }
                    if (read.status() != Status.OK) {
                        block("计划复读失败，请重读计划", read.problem());
                        changed();
                        return EditorResults.completed(new Result<Unit>(read.status(), null, read.problem()));
                    }
                    Plan plan = read.value();
                    Step found = findStep(plan);
                    expectedRevision = plan.revision();
                    step = found;
                    if (fact == Fact.READY_TO_ACCEPT) {
                        if (found != null && found.state() == StepState.AWAITING_ACCEPTANCE
                                && inputsSatisfied(plan, found.spec())
                                && recoverySource != null && recoveryCheck != null
                                && recoveryCheck.check(recoverySource).status() == Status.OK) {
                            retrySource = recoverySource;
                            mode = PlanMode.ACTIVE;
                            blockReason = null;
                            problem = null;
                            changed();
                            return EditorResults.completed(EditorResults.ok(Unit.DONE));
                        }
                    } else if (found != null && found.state() == StepState.BLOCKED) {
                        return continueReadyToAccept(plan, found);
                    }
                    block("步骤未进入受阻状态：" + (found == null ? "步骤不存在" : reasonForState(found.state())), null);
                    changed();
                    return EditorResults.completed(new Result<Unit>(Status.FAILED, null,
                            EditorResults.problem(Code.STATE_CONFLICT, blockReason, null)));
                }));
            }
            if (reply.status() == Status.UNKNOWN) {
                mode = PlanMode.FEEDBACK_UNKNOWN;
                problem = reply.problem();
                blockReason = "计划反馈结果待核对，请只核对原操作";
                changed();
                return EditorResults.completed(new Result<Unit>(Status.UNKNOWN, null, reply.problem()));
            }
            acknowledge(key, reply.status());
            activeFeedbackKey = null;
            block("计划反馈失败：" + describe(reply.problem()), reply.problem());
            changed();
            return EditorResults.completed(new Result<Unit>(reply.status(), null, reply.problem()));
        });
        });
    }

    private CompletionStage<Result<Unit>> continueReadyToAccept(Plan plan, Step found) {
        if (!targetBase.equals(found.spec().base())) {
            block("步骤目标已变化，不能恢复原稿重存", null);
            changed();
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, blockReason));
        }
        if (!inputsSatisfied(plan, found.spec())) {
            block("前置步骤已变化，不能恢复原稿重存", null);
            changed();
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, blockReason));
        }
        if (recoverySource == null || recoveryCheck == null || recoveryCheck.check(recoverySource).status() != Status.OK) {
            block("原稿或草稿保护已变化，不能恢复原稿重存", null);
            changed();
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, blockReason));
        }
        OperationId opId = new OperationId(UUID.randomUUID());
        Write write = new Write(session, opId, null, null, stepId);
        Feedback feedback = new Feedback(planId, stepId, plan.revision(), Fact.READY_TO_ACCEPT,
                null, null, null, "保存失败，原稿仍有效，确认后可重新保存");
        return sendRecoveryFeedback(write, feedback, Fact.READY_TO_ACCEPT);
    }

    // ---------------------------------------------------------------- unknown feedback

    /** Only verifies the original feedback key; never sends a new operation. */
    public CompletionStage<Result<Lookup>> verifyFeedbackUnknown() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (mode != PlanMode.FEEDBACK_UNKNOWN || activeFeedbackKey == null || commands == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待核对的计划反馈"));
        }
        long token = verifyToken.next();
        OpKey key = activeFeedbackKey;
        return read(() -> commands.receipt(new Query(session, UUID.randomUUID()), key)).thenCompose(lookup -> ui.deliver(() -> {
            if (!live() || !verifyToken.accepts(token) || mode != PlanMode.FEEDBACK_UNKNOWN
                    || !key.equals(activeFeedbackKey)) {
                return EditorResults.completedFailure(Code.SESSION_INVALID);
            }
            if (lookup.status() != Status.OK) {
                return EditorResults.completed(new Result<Lookup>(lookup.status(), null, lookup.problem()));
            }
            Result<Receipt> inner = lookup.value().outcome();
            if (inner.status() == Status.UNKNOWN) {
                return EditorResults.completed(EditorResults.ok(lookup.value()));
            }
            acknowledge(key, inner.status());
            activeFeedbackKey = null;
            Fact fact = activeFeedbackFact;
            PlanMode phase = activeFeedbackPhase;
            if (inner.status() == Status.OK) {
                return afterFeedbackOk(fact, phase).thenApply(applied -> applied.status() == Status.OK
                        ? EditorResults.ok(lookup.value())
                        : new Result<Lookup>(applied.status(), null, applied.problem()));
            }
            block("计划反馈失败：" + describe(inner.problem()), inner.problem());
            changed();
            return EditorResults.completed(EditorResults.ok(lookup.value()));
        }));
    }

    // ---------------------------------------------------------------- reload / exit

    /** Re-reads the plan and restores the local mode when the latest state still matches. */
    public CompletionStage<Result<Step>> reloadPlan() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!planContext()) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有计划上下文"));
        if (mode == PlanMode.EXITED) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "已退出计划编辑，不能重新绑定旧步骤"));
        }
        if (mode == PlanMode.STARTING || mode == PlanMode.RESTORING || mode == PlanMode.FEEDBACK_UNKNOWN) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "有在途或待核对的计划反馈"));
        }
        final PlanMode before = mode;
        long token = reloadToken.next();
        return fetchPlan().thenCompose(read -> ui.deliver(() -> {
            if (!live() || !reloadToken.accepts(token) || mode == PlanMode.EXITED || mode != before)
                return EditorResults.completedFailure(Code.SESSION_INVALID);
            if (read.status() != Status.OK) {
                block("计划读取失败，请重读计划", read.problem());
                changed();
                return EditorResults.completed(new Result<Step>(read.status(), null, read.problem()));
            }
            Plan plan = read.value();
            expectedRevision = plan.revision();
            Step found = findStep(plan);
            if (found == null) {
                block("步骤不存在", null);
                changed();
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "步骤不存在"));
            }
            inputs = found.spec().inputs();
            step = found;
            if (targetBase != null && !targetBase.equals(found.spec().base())) {
                block("步骤目标已变化，请从计划重新进入", null);
            } else if (found.spec().work() != Work.MANUAL) {
                block("不是手动更新步骤", null);
            } else if (!inputsSatisfied(plan, found.spec())) {
                block("前置步骤尚未完成", null);
            } else if (found.state() == StepState.READY) {
                targetBase = found.spec().base();
                mode = PlanMode.LOCATED;
                blockReason = null;
                problem = null;
            } else if (found.state() == StepState.RUNNING) {
                targetBase = found.spec().base();
                mode = PlanMode.ACTIVE;
                blockReason = null;
                problem = null;
            } else if (found.state() == StepState.AWAITING_ACCEPTANCE && retrySource != null) {
                targetBase = found.spec().base();
                mode = PlanMode.ACTIVE;
                blockReason = null;
                problem = null;
            } else {
                block(reasonForState(found.state()), null);
            }
            changed();
            if (mode == PlanMode.BLOCKED) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, blockReason));
            }
            return EditorResults.completed(EditorResults.ok(found));
        }));
    }

    /**
     * Explicit user exit from the plan context. Refused while any feedback/save is in flight
     * or unresolved; otherwise clears the step, retry authorization and old confirmations.
     */
    public Result<Unit> exitPlanContext(boolean editorBusy) {
        if (!live()) return EditorResults.failed(Code.SESSION_INVALID, "会话已失效");
        if (!planContext()) return EditorResults.ok(Unit.DONE);
        if (editorBusy || busy()) {
            return EditorResults.failed(Code.STATE_CONFLICT, "有在途保存或核对未完成，不能退出计划上下文");
        }
        mode = PlanMode.EXITED;
        activeStepId = null;
        retrySource = null;
        recoverySource = null;
        recoveryCheck = null;
        activeFeedbackWrite = null;
        activeFeedbackKey = null;
        activeFeedbackFact = null;
        activeFeedbackPhase = null;
        blockReason = null;
        problem = null;
        loadToken.invalidate();
        startToken.invalidate();
        reloadToken.invalidate();
        recoveryToken.invalidate();
        verifyToken.invalidate();
        readToken.invalidate();
        changed();
        return EditorResults.ok(Unit.DONE);
    }

    private void acknowledge(OpKey key, Status status) {
        if (key == null) return;
        pendingAcks.put(key, status);
        ackInFlight.add(key);
        try {
            EditorResults.guard(projects.acknowledge(Optional.of(session), key, status))
                    .whenComplete((result, error) -> ui.run(() -> {
                        if (!live()) return;
                        ackInFlight.remove(key);
                        if (error == null && result != null && result.status() == Status.OK) {
                            ackSucceeded(key, status);
                        } else {
                            ackFailed();
                        }
                    }));
        } catch (RuntimeException failure) {
            ackInFlight.remove(key);
            ackFailed();
        }
    }

    private void ackSucceeded(OpKey key, Status status) {
        pendingAcks.remove(key, status);
        if (pendingAcks.isEmpty()) ackProblem = null;
        changed();
    }

    private void ackFailed() {
        ackProblem = EditorResults.problem(Code.PENDING,
                "计划反馈已处理，交付确认失败，请重试确认交付", null);
        changed();
    }

    /** Re-sends only the acknowledgement of already applied plan feedback results. */
    public CompletionStage<Result<Unit>> retryAcknowledge() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (pendingAcks.isEmpty()) {
            ackProblem = null;
            return EditorResults.completed(EditorResults.ok(Unit.DONE));
        }
        return ui.deliver(() -> {
            if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
            var entries = pendingAcks.entrySet().stream()
                    .filter(entry -> !ackInFlight.contains(entry.getKey()))
                    .map(entry -> Map.entry(entry.getKey(), entry.getValue())).toList();
            if (entries.isEmpty()) return EditorResults.completed(EditorResults.ok(Unit.DONE));
            CompletionStage<Result<Unit>> chain = EditorResults.completed(EditorResults.ok(Unit.DONE));
            for (var entry : entries) {
                chain = chain.thenCompose(previous -> previous.status() == Status.OK
                        ? retryOneAck(entry.getKey(), entry.getValue())
                        : EditorResults.completed(previous));
            }
            return chain;
        });
    }

    private CompletionStage<Result<Unit>> retryOneAck(OpKey key, Status status) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!pendingAcks.containsKey(key) || ackInFlight.contains(key)) {
            return EditorResults.completed(EditorResults.ok(Unit.DONE));
        }
        ackInFlight.add(key);
        CompletionStage<Result<Unit>> stage;
        try {
            stage = EditorResults.guard(projects.acknowledge(Optional.of(session), key, status));
        } catch (RuntimeException failure) {
            stage = EditorResults.completedFailure(Code.PENDING);
        }
        var answer = new CompletableFuture<Result<Unit>>();
        stage.whenComplete((result, error) -> ui.run(() -> {
            if (!live()) {
                ackInFlight.remove(key);
                answer.complete(EditorResults.failed(Code.SESSION_INVALID));
                return;
            }
            ackInFlight.remove(key);
            if (error == null && result != null && result.status() == Status.OK) {
                ackSucceeded(key, status);
                answer.complete(EditorResults.ok(Unit.DONE));
            } else {
                ackFailed();
                answer.complete(EditorResults.failed(Code.PENDING, "计划反馈交付确认失败，请重试确认交付"));
            }
        }));
        return answer;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        pendingAcks.clear();
        ackInFlight.clear();
        loadToken.invalidate();
        startToken.invalidate();
        reloadToken.invalidate();
        recoveryToken.invalidate();
        verifyToken.invalidate();
        readToken.invalidate();
    }
}

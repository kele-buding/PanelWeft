package org.panelweft.generation.plan;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.store.*;
import org.panelweft.generation.task.*;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.api.StepState.*;
import static org.panelweft.generation.plan.PlanSteps.*;
import static org.panelweft.generation.store.AttemptRecord.Phase.*;

/** Session-scoped plan handoff. Only explicit generate/resume can cross the inference boundary. */
public final class PlanWorkflow {
    private final Set<TaskId> active = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final PlanSteps steps;
    private final Session session;
    private final GenerationRepository repository;
    private final ProjectTxSupport tx;

    public PlanWorkflow(Session session, UpdatePlanService plans, AssetQueryService assets,
                        AssetCommandService commands, ProjectService projects,
                        GenerationRepository repository, ProjectTxSupport tx) {
        this.steps = new PlanSteps(session, plans, assets, commands, projects, repository, tx);
        this.session = session;
        this.repository = repository;
        this.tx = tx;
    }

    public CompletionStage<Result<PlanContext>> read(Location entry) { return steps.read(entry); }

    public CompletionStage<Result<GenerationPreview>> preview(LocalGeneration local, Location entry,
                                                               GenerationDraft draft) {
        if (entry.view() != View.GENERATE) return reject("请从计划指定的分镜进入");
        return read(entry).thenCompose(reply -> {
            if (reply.status() != Status.OK) return failure(reply);
            var context = reply.value();
            if (!context.canGenerate()) return reject("步骤已绑定任务或不可执行，请核对原任务");
            return local.preview(entry, new GenerationDraft(draft.taskId(), draft.selectedLinks(),
                    draft.originalFrame(), draft.userPrompt(), draft.parameters(), draft.endpointId(), context));
        });
    }

    /** Re-read the still unbound step before admitting the immutable preview. */
    public CompletionStage<Result<CandidateView>> generate(LocalGeneration local, GenerationPreview preview,
                                                            OperationId confirmation) {
        var context = preview.plan();
        if (context == null || !session.equals(preview.session())
                || !session.equals(local.session())) return reject("生成预览不属于当前计划会话");
        return read(context.entry()).thenCompose(checked -> {
            if (checked.status() != Status.OK) return failure(checked);
            if (!checked.value().canGenerate() || !context.equals(checked.value())) {
                return reject("计划已改变或已关联任务，请重读后核对");
            }
            return local.submit(preview, confirmation).thenCompose(task -> task.status() == Status.OK
                    ? resume(local, task.value().task()) : failure(task));
        });
    }

    private record Bound(TaskRecord task, AttemptRecord attempt, List<TaskInputRecord> inputs,
                         boolean sent, CandidateRecord candidate) {
        Location entry(Session session) {
            return new Location(View.GENERATE, session, task.shot().asset(), task.shot(), null, null,
                    null, null, null, null, task.planId(), task.planStepId());
        }

        boolean matches(PlanContext context) {
            var step = context.step();
            return task.taskId().equals(step.task()) && Objects.equals(step.attempt(), attempt.attemptNo())
                    && matchesInputs(context);
        }

        boolean matchesInputs(PlanContext context) {
            if (!task.originalFrame().equals(context.originalFrame())) return false;
            var expected = new ArrayList<Link>();
            expected.add(context.source());
            expected.addAll(context.selectedLinks());
            return expected.equals(inputs.stream().map(input -> new Link(input.input(), input.useKind(),
                    input.position(), input.note(), null, null)).toList());
        }

        boolean failedWithoutResult() {
            return attempt.phase() == CLOSED && (task.state() == TaskState.FAILED || task.state() == TaskState.CANCELLED)
                    && Set.of(AttemptRecord.RemoteOutcome.NOT_SENT, AttemptRecord.RemoteOutcome.FAILED,
                            AttemptRecord.RemoteOutcome.CANCELLED).contains(attempt.remoteOutcome())
                    && (candidate == null || candidate.state() == CandidateRecord.State.EXPECTED
                    && candidate.resourceId() == null && candidate.downloadedSha256() == null
                    && candidate.retainOperationId() == null && candidate.preparationId() == null);
        }

        boolean unsent() {
            return !sent && task.state() == TaskState.QUEUED
                    && (attempt.phase() == PLAN_STARTING || attempt.phase() == PREPARED)
                    && attempt.remoteOutcome() == AttemptRecord.RemoteOutcome.NOT_SENT;
        }
    }

    private CompletionStage<Bound> load(TaskId id) {
        return tx.read(session, () -> {
            TaskRecord task = repository.findTask(session, id);
            if (task == null || task.planId() == null || task.originalFrame() == null) return null;
            int number = task.currentAttemptNo();
            var attempt = repository.findAttempt(session, id, number);
            if (attempt == null || attempt.startFeedbackOperationId() == null
                    || !task.planId().equals(attempt.planId()) || !task.planStepId().equals(attempt.planStepId())) {
                return null;
            }
            return new Bound(task, attempt, repository.findInputs(session, id),
                    !repository.listIntents(session, id, number).isEmpty(),
                    repository.findCandidate(session, id, number, 1));
        });
    }

    /** Explicit continuation only. A lost STARTED callback is resolved by the original key. */
    public CompletionStage<Result<CandidateView>> resume(LocalGeneration local, TaskId id) {
        if (!session.equals(local.session())) return reject("任务会话已失效，请重开原项目");
        if (!active.add(id)) return reject("正在核对本次生成，请勿重复启动");
        return completedFuture(id).thenCompose(this::load).thenCompose(bound -> {
            if (bound == null || !bound.unsent()) {
                return PlanSteps.<CandidateView>reject("请核对原任务，已有发送证据或已结束，不能再次生成");
            }
            return start(bound).thenCompose(started -> {
                if (started.status() != Status.OK) return failure(started);
                return reserve(bound).thenCompose(acquired -> acquired ? dispatch(local, id)
                        : reject("其他任务正在执行，稍后请核对并继续原任务"));
            });
        }).exceptionally(TaskResults::storageFailure).whenComplete((ignored, failure) -> active.remove(id))
                .toCompletableFuture().minimalCompletionStage();
    }

    private CompletionStage<Result<Unit>> start(Bound bound) {
        var attempt = bound.attempt();
        return tx.write(session, () -> PlanAttempts.claimStart(session, attempt), claimed -> claimed)
                .thenCompose(claimed -> {
                    var start = attempt.startFeedbackOperationId();
                    var feedback = new Feedback(attempt.planId(), attempt.planStepId(), attempt.planRevisionSeen(),
                            Fact.STARTED, attempt.taskId(), attempt.attemptNo(), null, null);
                    if (claimed) return steps.send(start, feedback);
                    if (!"START_REQUESTED".equals(attempt.feedbackState())) {
                        return steps.lookup(start, attempt.planStepId());
                    }
                    return read(bound.entry(session)).thenCompose(current -> {
                        if (current.status() != Status.OK) {
                            return current.problem().code() == Code.STATE_CONFLICT ? stale() : unresolved();
                        }
                        var context = current.value();
                        boolean valid = context.plan().revision() == feedback.expectedRevision()
                                && context.step().state() == READY && context.step().task() == null
                                && attempt.taskId().equals(context.task()) && bound.matchesInputs(context);
                        return steps.recover(start, feedback, valid);
                    });
                }).thenCompose(outcome -> {
                    if (outcome.status() == Status.UNKNOWN) return unresolved();
                    if (outcome.status() == Status.OK) return running(bound);
                    if (outcome.problem().code() == Code.STALE_QUERY) return failure(outcome);
                    return read(bound.entry(session)).thenCompose(rechecked -> {
                        if (rechecked.status() != Status.OK || rechecked.value().step().task() != null) {
                            return failure(outcome);
                        }
                        return tx.write(session, () -> {
                            var now = Instant.now();
                            var id = attempt.taskId();
                            return repository.updateAttemptAfterSend(session, id, attempt.attemptNo(), PLAN_STARTING,
                                    CLOSED, AttemptRecord.RemoteOutcome.NOT_SENT, AttemptRecord.DeliveryState.NOT_STARTED,
                                    now, null, outcome.problem().code().name(), "计划启动被拒，未外发", 0)
                                    && repository.updateTaskStatus(session, id, TaskState.QUEUED, TaskState.FAILED,
                                            now, "计划启动被拒，未外发");
                        }, changed -> changed).thenCompose(ignored -> failure(outcome));
                    });
                });
    }

    private CompletionStage<Boolean> reserve(Bound bound) {
        return tx.write(session, () -> {
            var current = repository.findAttempt(session, bound.task().taskId(), bound.attempt().attemptNo());
            if (current == null) return false;
            if (current.phase() == PREPARED) return "STARTED".equals(current.feedbackState());
            return !repository.hasOpenAttempt(session) && PlanAttempts.prepare(session, current);
        }, changed -> changed);
    }

    /** Install as the LocalGeneration dispatch guard. It is also checked after provider preflight. */
    public CompletionStage<Result<Unit>> beforeSend(TaskId task) {
        return load(task).thenCompose(bound -> {
            if (bound == null || !bound.unsent() || bound.attempt().phase() != PREPARED
                    || !"STARTED".equals(bound.attempt().feedbackState())) {
                return PlanSteps.<Unit>reject("没有可核实的计划启动依据，未外发");
            }
            return steps.lookup(bound.attempt().startFeedbackOperationId(), bound.task().planStepId())
                    .thenCompose(found -> found.status() == Status.OK ? running(bound) : failure(found));
        }).exceptionally(TaskResults::storageFailure);
    }

    private CompletionStage<Result<Unit>> running(Bound bound) {
        return read(bound.entry(session)).thenCompose(reply -> {
            if (reply.status() != Status.OK) return failure(reply);
            return bound.matches(reply.value()) && reply.value().step().state() == RUNNING
                    ? completedFuture(ok(Unit.DONE)) : reject("步骤未在运行或任务、尝试、实际输入已变化，未外发");
        });
    }

    private CompletionStage<Result<CandidateView>> dispatch(LocalGeneration local, TaskId id) {
        return local.dispatch(id).thenCompose(result -> result.status() == Status.OK
                ? local.land(result.value()) : PlanSteps.<CandidateRecord>failure(result))
                .thenCompose(result -> result.status() == Status.OK
                        ? local.retain(result.value().candidateId()) : PlanSteps.<CandidateView>failure(result))
                .thenCompose(result -> {
                    if (result.status() == Status.OK) {
                        return ready(id).thenCompose(status -> status.status() == Status.OK
                                ? completedFuture(result) : failure(status));
                    }
                    return load(id).thenCompose(bound -> {
                        if (bound != null && bound.unsent() && bound.attempt().phase() == PREPARED) {
                            return tx.write(session, () -> {
                                if (!repository.listIntents(session, id, bound.attempt().attemptNo()).isEmpty()) return false;
                                PlanAttempts.queue(session, bound.task());
                                return true;
                            }, changed -> changed).thenApply(ignored -> result);
                        }
                        if (bound != null && bound.failedWithoutResult()) {
                            return terminal(bound, null).thenApply(ignored -> result);
                        }
                        return completedFuture(result);
                    });
                });
    }

    /** Re-check the original retained candidate when recovering from a failed formal save. */
    public CompletionStage<Result<PlanContext>> ready(TaskId task) {
        return load(task).thenCompose(bound -> {
            if (bound == null || bound.task().state() != TaskState.SUCCEEDED
                    || bound.candidate() == null || bound.candidate().state() != CandidateRecord.State.AVAILABLE
                    || bound.candidate().access() != Access.AVAILABLE) {
                return PlanSteps.<PlanContext>reject("没有待采用的可读原候选，请先核对原任务");
            }
            return read(bound.entry(session)).thenCompose(reply -> {
                if (reply.status() != Status.OK) return failure(reply);
                var context = reply.value();
                if (!bound.matches(context)) return reject("原任务、输入或尝试与计划不符");
                if (context.step().state() == AWAITING_ACCEPTANCE && bound.attempt().readyFeedbackOperationId() == null) {
                    return completedFuture(reply);
                }
                return steps.ready(context, bound.attempt(), bound.candidate().candidateId()).thenCompose(result -> {
                    if (result.status() != Status.OK) return failure(result);
                    return result.value().step().state() == AWAITING_ACCEPTANCE && bound.matches(result.value())
                            ? completedFuture(result) : reject("尚未确认步骤待采用，请核对原候选");
                });
            });
        }).exceptionally(TaskResults::storageFailure);
    }

    /** Only a durable failed adoption for this exact candidate can block a ready step. Call before ACK. */
    public CompletionStage<Result<PlanContext>> failed(TaskId task, OpKey operation) {
        return load(task).thenCompose(bound -> {
            if (bound == null || bound.task().state() != TaskState.SUCCEEDED || bound.candidate() == null
                    || bound.candidate().state() != CandidateRecord.State.AVAILABLE) {
                return PlanSteps.<PlanContext>reject("原候选状态不符，不能报告采用失败");
            }
            return steps.confirmedFailure(task, bound.candidate().candidateId(), operation).thenCompose(confirmed ->
                    confirmed ? terminal(bound, operation) : reject("未查实原采用失败，请先核对该操作"));
        }).exceptionally(TaskResults::storageFailure);
    }

    /** Explicitly finish a locally confirmed failure after a lost callback. Never infer a remote outcome. */
    public CompletionStage<Result<PlanContext>> reconcileFailed(TaskId task) {
        return load(task).thenCompose(bound -> {
            if (bound == null || !bound.failedWithoutResult()) {
                return PlanSteps.<PlanContext>reject("尚未查实任务失败或取消，请核对原任务");
            }
            return terminal(bound, null);
        }).exceptionally(TaskResults::storageFailure);
    }

    private CompletionStage<Result<PlanContext>> terminal(Bound bound, OpKey basis) {
        return read(bound.entry(session)).thenCompose(reply -> {
            if (reply.status() != Status.OK) return failure(reply);
            var current = reply.value();
            if (!bound.matches(current)) return reject("当前计划绑定与原任务或尝试不符");
            var fact = bound.task().state() == TaskState.CANCELLED ? Fact.CANCELLED : Fact.FAILED;
            return steps.report(current, fact, basis);
        });
    }

    /** Read-only until the user explicitly starts a page step or confirms a reconstructed preview. */
    public CompletionStage<Result<PlanContext>> startPage(Location entry) {
        if (entry.view() != View.PAGE) return reject("请选择目标页面");
        return read(entry).thenCompose(reply -> {
            if (reply.status() != Status.OK) return failure(reply);
            var context = reply.value();
            return switch (context.step().state()) {
                case READY -> steps.report(context, Fact.STARTED, null);
                case BLOCKED -> steps.report(context, Fact.READY_TO_ACCEPT, null);
                case RUNNING, AWAITING_ACCEPTANCE -> completedFuture(reply);
                default -> reject(reason(context.step()));
            };
        });
    }

    public CompletionStage<Result<PlanContext>> pageReady(PlanContext context) {
        if (context.step().spec().work() != Work.REPLACE) return reject("请选择换图步骤");
        return switch (context.step().state()) {
            case RUNNING -> steps.report(context, Fact.READY_TO_ACCEPT, null);
            case AWAITING_ACCEPTANCE -> completedFuture(ok(context));
            default -> reject(reason(context.step()));
        };
    }

    public CompletionStage<Result<PlanContext>> pageFailed(PlanContext context) {
        if (context.step().spec().work() != Work.REPLACE) return reject("请选择换图步骤");
        return steps.report(context, Fact.FAILED, null);
    }

    /** Receipt verification only. A successful formal write itself advanced the Core step. */
    public CompletionStage<Result<PlanContext>> saved(Location entry, Receipt receipt) {
        return read(entry).thenCompose(reply -> {
            if (reply.status() != Status.OK) return failure(reply);
            var step = reply.value().step();
            if (step.state() != DONE || !session.project().equals(receipt.key().project())
                    || receipt.versions().size() != 1 || !step.result().equals(receipt.versions().getFirst().saved())) {
                return reject("正式成果与计划不符，请核对原回执");
            }
            return steps.report(reply.value(), Fact.SAVED, receipt.key());
        });
    }
}

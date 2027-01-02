package org.panelweft.app;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.scene.control.*;
import org.panelweft.api.*;
import org.panelweft.api.Feedback;
import org.panelweft.core.Results;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.candidate.CandidateAdoption;
import org.panelweft.generation.plan.PlanWorkflow;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.ui.*;

import static java.util.UUID.randomUUID;
import static org.panelweft.api.StepState.*;
import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Cut one READY before Core receives it, then use the production desktop for all recovery and saves. */
public final class PlanReadyWorkbenchProbe extends DesktopWalkthrough {
    private enum Recovery { PLAN, TASK, CANDIDATE }

    private final Path directory;
    private final TaskId task = new TaskId(randomUUID());
    private OperationId interrupted;
    private long revision;
    private DemoProject demo;
    private Plan prior;
    private GenerationSource source;

    private PlanReadyWorkbenchProbe(LifecycleProbe windows, Path out) {
        super(windows, out);
        directory = windows.root().resolve("就绪恢复");
    }

    private UpdatePlanService interruptReady(UpdatePlanService real) {
        return (UpdatePlanService) Proxy.newProxyInstance(UpdatePlanService.class.getClassLoader(),
                new Class<?>[]{UpdatePlanService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("feedback") && args[1] instanceof Feedback value
                            && value.fact() == Fact.READY_TO_ACCEPT && task.equals(value.task())) {
                        check(interrupted == null, "Unexpected retry while generating");
                        interrupted = ((Write) args[0]).id();
                        revision = value.expectedRevision();
                        return CompletableFuture.completedFuture(Results.fail(Code.PENDING));
                    }
                    return method.invoke(real, args);
                });
    }

    private void prepare() throws Exception {
        var module = new PlanPageWorkbenchProbe.Module();
        try (var runtime = ProjectRuntime.assemble(windows.root().resolve("准备"), module)) {
            demo = DemoProject.seedForUpdate(runtime, directory);
            var session = demo.session();
            var story = new UpdateStory(runtime, null, demo);
            var shot = ok(runtime.queries().detail(new Query(session, randomUUID()), story.keep))
                    .effective().getFirst().input();
            var independent = new StepSpec(randomUUID(), story.keep, Work.GENERATE, List.of(),
                    List.of(new Requirement(shot, null), new Requirement(story.role, null)));
            var page = new StepSpec(story.replace.id(), demo.page(), Work.REPLACE, story.replace.issues(),
                    List.of(new Requirement(null, story.draw.id()), new Requirement(null, independent.id())));
            var preview = ok(runtime.plans().preview(new Query(session, randomUUID()), List.of(story.draw, independent, page)));
            var created = ok(runtime.plans().create(new Write(session, new OperationId(randomUUID()), null, null, null), preview));
            story.plan = created.objects().getFirst();
            ok(runtime.acknowledge(runtime.session(), created.key(), Status.OK));
            var repository = new GenerationRepository();
            var plans = new PlanWorkflow(session, interruptReady(runtime.plans()), runtime.queries(), runtime.commands(),
                    runtime, repository, module.tx);
            plans.useReadyCheck(runtime.plans()::generationReady);
            plans.useFeedbackCheck(runtime.plans()::checkFeedback);
            var local = ok(runtime.localGeneration().orElseThrow().execute(session,
                    service -> CompletableFuture.completedFuture(Results.ok(service))));
            local.planGuard(plans::beforeSend);
            var adoption = new CandidateAdoption(session, repository, module.tx, runtime.queries(), runtime.commands(),
                    runtime.resources(), runtime.candidates(), runtime);
            for (var step : List.of(story.draw, independent)) {
                boolean first = step == story.draw;
                var id = first ? task : new TaskId(randomUUID());
                var ref = step.inputs().getFirst().existing();
                var entry = new Location(View.GENERATE, session, ref.asset(), ref, null, null, null, null,
                        null, null, story.plan, step.id());
                var draft = new GenerationDraft(id, ok(plans.read(entry)).selectedLinks(), step.base(),
                        "左臂菱形袖章", new Parameters(1, null, null, null), LocalGeneration.MOCK.endpoint().id());
                var result = plans.generate(local, ok(plans.preview(local, entry, draft)), new OperationId(randomUUID()))
                        .toCompletableFuture().get(20, TimeUnit.SECONDS);
                check(result.status() == (first ? Status.UNKNOWN : Status.OK), "Unexpected generation result");
                var candidate = module.tx.read(session, () -> repository.findCandidate(session, id, 1, 1))
                        .toCompletableFuture().get(10, TimeUnit.SECONDS);
                var review = ok(adoption.review(candidate.candidateId()));
                var key = new OpKey(session.project(), Action.RETAIN, candidate.retainOperationId());
                ok(runtime.acknowledge(runtime.session(), key, Status.OK));
                if (first) {
                    source = review.view().source();
                    check(interrupted != null && story.read().revision() == revision, "Missing interrupted READY");
                } else {
                    var saved = adoption.adopt(review, "丁 · 投递", "独立步骤正常采用")
                            .toCompletableFuture().get(15, TimeUnit.SECONDS);
                    check(saved.outcome().status() == Status.OK
                            && adoption.acknowledge(saved).toCompletableFuture().get(10, TimeUnit.SECONDS), "Save lower frame");
                }
            }
            prior = story.read();
            check(prior.revision() >= revision + 2 && prior.ordered().stream().map(Step::state).toList()
                    .equals(List.of(RUNNING, DONE, WAITING)), "Other step did not advance independently");
            ok(runtime.close(session));
        }
    }

    private Plan read() { return ok(project.runtime().plans().get(query(project), prior.id())); }

    private void evidence(boolean recovered, boolean adopted) {
        var id = task.value().toString();
        var old = interrupted.value().toString();
        check(count("gen_task") == 2 && count("gen_attempt") == 2 && count("gen_call") == 2
                && count("gen_call WHERE task_id=? AND attempt_no=1", id) == 1
                && count("gen_candidate") == 2 && count("gen_candidate WHERE candidate_id=? AND task_id=? AND state=?",
                source.candidate().value().toString(), id, adopted ? "ADOPTED" : "AVAILABLE") == 1,
                "Original task, attempt or candidate changed");
        check(count("gen_plan_feedback WHERE task_id=? AND fact='READY_TO_ACCEPT'", id) == (recovered ? 2 : 1)
                && count("gen_plan_feedback WHERE task_id=? AND operation_id=? AND expected_revision=?", id, old, revision) == 1
                && count("operation WHERE action='FEEDBACK' AND operation_id=?", old) == (recovered ? 1 : 0)
                && count("step_record WHERE task_id=? AND fact='READY_TO_ACCEPT'", id) == (recovered ? 1 : 0),
                "Unexpected READY binding, replay or transition");
        if (recovered) {
            check(count("operation WHERE action='FEEDBACK' AND operation_id=? AND status='FAILED'", old) == 1
                    && count("""
                        gen_attempt a JOIN gen_plan_feedback f ON f.operation_id=a.ready_feedback_operation_id
                        JOIN operation o ON o.operation_id=f.operation_id AND o.action='FEEDBACK'
                        WHERE a.task_id=? AND f.task_id=a.task_id AND f.attempt_no=a.attempt_no
                          AND f.expected_revision=? AND f.operation_id<>? AND o.status='OK'
                        """, id, prior.revision(), old) == 1, "Unverified old or new feedback receipt");
        }
    }

    private void run(Recovery from) throws Exception {
        prepare();
        ok(fx(() -> desktop.open(null, directory)));
        use(fx(() -> desktop.windows().getFirst()));
        size(stage, 1360, 780);
        check(!project.context().session().equals(demo.session()) && read().equals(prior), "Reopen changed plan");
        panel("plan");
        click(stage, "#plans-" + prior.id());
        until(() -> find("plan-review-status") instanceof Label l && l.getText().contains("不会重新调用模型"));
        var planTab = fx(this::selectedTab);
        capture("01-interrupted");
        command("任务详情");
        until(() -> button(tab().content(), "核对步骤就绪") != null && find("task-plan-status") instanceof Label l
                && l.getText().contains("计划状态尚未同步") && l.getText().contains("不会重新调用模型"));
        press("task-review");
        until(() -> find("candidate-plan-basis") instanceof Label l && l.getText().contains("计划状态尚未同步"));
        var candidateTab = fx(this::selectedTab);
        check(fx(() -> tab().location().candidate().equals(source.candidate())), "Wrong original candidate");
        capture("02-retained");
        check(read().equals(prior), "Read-only navigation changed plan");
        evidence(false, false);
        switch (from) {
            case PLAN -> {
                press("generation-return-plan");
                until(() -> selectedTab() == planTab && button(tab().content(), "核对原任务") != null);
                command("核对原任务");
                until(() -> !tab().dirty() && button(tab().content(), "查看候选") != null);
            }
            case TASK -> {
                command("所属任务");
                command("核对步骤就绪");
                until(() -> find("task-plan-status") instanceof Label l && l.getText().contains("待确认"));
            }
            case CANDIDATE -> {
                press("candidate-adopt");
                answer(ButtonType.NO);
                check(read().equals(prior), "Cancellation advanced the plan");
                evidence(false, false);
            }
        }
        if (from != Recovery.CANDIDATE) {
            var synced = read();
            check(synced.revision() == prior.revision() + 1 && synced.ordered().getFirst().state() == AWAITING_ACCEPTANCE
                    && synced.ordered().getLast().state() == WAITING, "Recovery must only unlock adoption");
            evidence(true, false);
            capture("03-restored");
            if (from == Recovery.PLAN) command("查看候选");
            press("task-review");
            until(() -> selectedTab() == candidateTab && find("candidate-adopt") instanceof Button b && !b.isDisabled()
                    && find("candidate-plan-basis") instanceof Label l && !l.getText().contains("尚未同步"));
        }
        press("candidate-adopt");
        answer(ButtonType.YES);
        until(() -> find("candidate-open") != null);
        press("generation-return-plan");
        until(() -> selectedTab() == planTab && find("plan-steps") instanceof TableView<?> table
                && table.getItems().size() == 3 && ((Step) table.getItems().getLast()).state() == READY);
        var accepted = read();
        var frame = accepted.ordered().getFirst().result();
        check(frame.asset().equals(demo.frame().asset()) && detail(frame).info().versionNumber() == 2
                && detail(frame).generation().equals(source)
                && detail(demo.frame()).effective().getLast().input().equals(demo.role())
                && detail(frame).effective().getLast().input().equals(source.inputs().getLast().input())
                && !source.inputs().getLast().input().equals(demo.role()), "Wrong adopted version or inputs");
        change(() -> ((TableView<?>) find("plan-steps")).getSelectionModel().selectLast());
        press("plan-action");
        press("plan-page-action");
        command("保存新版本");
        answer(ButtonType.YES);
        until(() -> find("plan-page-status") instanceof Label status && status.getText().contains("已保存页面"));
        press("plan-page-back");
        until(() -> selectedTab() == planTab && find("plan-steps") instanceof TableView<?> table
                && table.getItems().size() == 3 && ((Step) table.getItems().getLast()).state() == DONE);
        var complete = read();
        var page = complete.ordered().getLast().result();
        check(PlansPanel.completed(complete) && page.asset().equals(demo.page().asset())
                && detail(page).info().versionNumber() == 2
                && detail(page).effective().stream().map(Link::input).toList()
                .equals(List.of(frame, prior.ordered().get(1).result()))
                && detail(demo.page()).effective().getFirst().input().equals(demo.frame())
                && count("operation WHERE action='ADOPT'") == 2 && count("operation WHERE action='REPLACE_SLOTS'") == 1,
                "Wrong downstream replacement");
        evidence(true, true);
        capture("04-complete");
        check(close(desktop, project), "Close recovered project");
        System.out.println("PASS " + from + " recovery after independent progress, one call per task, two frames and one page saved");
    }

    public static void main(String[] args) throws Exception {
        var from = args.length < 2 ? Recovery.PLAN : switch (args[1]) {
            case "--task" -> Recovery.TASK;
            case "--candidate" -> Recovery.CANDIDATE;
            default -> throw new IllegalArgumentException("Expected --task or --candidate");
        };
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        var out = Path.of(args[0]);
        var windows = new LifecycleProbe(out);
        windows.start();
        var test = new PlanReadyWorkbenchProbe(windows, out);
        try { test.run(from); }
        catch (Throwable failure) {
            if (test.stage != null && fx(test.stage::isShowing)) test.capture("failure");
            throw failure;
        } finally {
            try { windows.stop(); }
            finally { Platform.exit(); }
        }
    }
}

package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import org.panelweft.api.*;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Continuous UI acceptance on the real project created from the production welcome dialog. */
public final class Integration02Desktop extends DesktopWalkthrough {
    private Ref role, updated, frame, scene, shot, lower, page, last, generated, replaced;
    private UUID plan;
    private Tab planTab;
    private Tab originalForm;
    private Location review;
    private final boolean single;
    private final boolean jointRejection;
    private final boolean controlledRecovery;
    private Plan originalPlan;
    private ControlledImages wire;
    private Location rejectedCandidate;

    private Integration02Desktop(LifecycleProbe windows, Path out, String mode) {
        super(windows, out);
        jointRejection = "--rejected".equals(mode);
        controlledRecovery = "--controlled-recovery".equals(mode);
        single = controlledRecovery || jointRejection || "--single".equals(mode);
    }

    private TableView<?> table() { return (TableView<?>) tab().content().lookup(".table-view"); }
    private Step step(int row) { return (Step) table().getItems().get(row); }
    private Plan readPlan() { return ok(project.runtime().plans().get(query(project), plan)); }
    private Ref current(AssetId id) { return ok(project.runtime().queries().summary(query(project), id)).current(); }
    private List<Slot> slots(Ref ref) { return ((PageLayout) detail(ref).content()).slots(); }
    private List<Issue> impacts(Ref ref) {
        return ok(project.runtime().dependencies().impacts(new Window(query(project), 0, 100, null), ref))
                .items().stream().flatMap(i -> i.causes().stream()).toList();
    }

    private ComboBox<?> pick(String title) {
        return tab().content().lookupAll(".combo-box").stream().filter(ComboBox.class::isInstance)
                .map(n -> (ComboBox<?>) n).filter(b -> title.equals(b.getAccessibleText())).findFirst().orElseThrow();
    }

    private void edit() throws Exception {
        size(stage, 1360, 780);
        var order = order();
        page = current(order.getFirst());
        last = current(order.getLast());
        frame = slots(page).getFirst().frame();
        lower = slots(page).getLast().frame();
        var inputs = detail(frame).effective();
        scene = inputs.stream().filter(l -> l.use() == Use.SCENE).findFirst().orElseThrow().input();
        shot = inputs.stream().filter(l -> l.use() == Use.SOURCE).findFirst().orElseThrow().input();
        check(impacts(null).isEmpty(), "Expected an unchanged project");
        asset("林遥");
        until(() -> tab() instanceof EditTab e && e.ready() && e.baseRef() != null);
        var editor = fx(() -> (EditTab) tab());
        role = fx(editor::baseRef);
        check(detail(role).info().versionNumber() == 1 && uses(frame, role) && uses(lower, role), "Original inputs");
        change(() -> ((TextArea) editor.content().lookup(".text-area")).setText("海岛邮差，蓝外套左臂改缝菱形袖章。"));
        command("保存");
        until(() -> !editor.leaveBlocked() && !editor.dirty() && !role.equals(editor.baseRef()));
        updated = fx(editor::baseRef);
        check(detail(updated).info().versionNumber() == 2 && updated.asset().equals(role.asset()), "Role V2");
        capture("01-character");
        var changes = impacts(null);
        for (var expected : List.of(frame, lower, page)) {
            check(changes.stream().anyMatch(i -> i.output().equals(expected) && i.actual().equals(role)
                    && updated.equals(i.target())), "No impact on " + detail(expected).name());
        }
        panel("impact");
        click(stage, "#changes-all");
        until(() -> tab() instanceof ImpactTab && table() != null && table().getItems().size() == changes.size());
        var impact = fx(this::selectedTab);
        selectIssue(page);
        capture("02-impact");
        command("高亮路径");
        until(() -> tab() instanceof GraphTab g && g.ready() && g.exact.equals(page) && g.marked.size() >= 2);
        capture("03-path");
        select(impact);
        selectIssue(lower);
        change(() -> {
            ((TextField) tab().content().lookup(".text-field")).setText("投递发生在换装前，保留圆形袖章。");
            pick("复核决定").getSelectionModel().selectFirst();
        });
        command("确认本项");
        until(() -> !tab().dirty() && table().getItems().size() == changes.size() - 1);
        check(impacts(lower).stream().anyMatch(i -> i.state() == IssueState.KEPT && i.actual().equals(role)),
                "Lower panel review not recorded");
        if (!single) {
            asset("乙 · 岸与桥");
            export(true);
            select(impact);
        }
        System.out.println("Role V1 → V2, scoped review, direct and indirect impacts verified");
    }

    private boolean uses(Ref output, Ref input) {
        return detail(output).effective().stream().anyMatch(l -> l.input().equals(input));
    }

    private void selectIssue(Ref ref) throws Exception {
        until(() -> tab() instanceof ImpactTab && table() != null
                && table().getItems().stream().anyMatch(i -> i instanceof Issue issue && issue.output().equals(ref)));
        change(() -> {
            var rows = table();
            for (int i = 0; i < rows.getItems().size(); i++) {
                if (((Issue) rows.getItems().get(i)).output().equals(ref)) {
                    rows.getSelectionModel().select(i);
                    rows.scrollTo(i);
                    return;
                }
            }
            throw new AssertionError("Missing selected impact");
        });
    }

    private CheckBox inclusion(Ref ref) {
        return table().lookupAll(".table-row-cell").stream()
                .filter(n -> n instanceof TableRow<?> r && r.getItem() instanceof Issue i && i.output().equals(ref))
                .map(n -> (CheckBox) n.lookup(".check-box")).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private void include(Ref ref) throws Exception {
        selectIssue(ref);
        until(() -> inclusion(ref) != null);
        change(() -> { if (!inclusion(ref).isSelected()) inclusion(ref).fire(); });
    }

    private void createPlan(String prefix) throws Exception {
        boolean joint = !single || jointRejection && prefix.isEmpty();
        if (joint) include(page);
        include(frame);
        int count = joint ? 2 : 1;
        command("更新预案 (" + count + ")");
        until(() -> tab() instanceof PlanTab p && p.editor() != null && table() != null && table().getItems().size() == count);
        change(() -> {
            if (joint) {
                pick("前置 TOP").getSelectionModel().selectLast();
                table().getSelectionModel().select(1);
            }
            pick("处理方式").getSelectionModel().selectLast();
            pick("前置 左臂袖章").getSelectionModel().selectLast();
        });
        capture(prefix + "04-choices");
        command("预览顺序");
        until(() -> button(tab().content(), "确认创建") != null);
        var ordered = fx(() -> (StepSpec) table().getItems().getFirst());
        check(ordered.work() == Work.GENERATE && ordered.base().equals(frame)
                && ordered.inputs().contains(new Requirement(updated, null))
                && ordered.inputs().contains(new Requirement(scene, null)), "Missing selected inputs");
        capture(prefix + "05-order");
        command("确认创建");
        until(() -> tab() instanceof PlanTab p && p.location().plan() != null && !p.location().plan().equals(plan)
                && find("plan-action") != null && table().getItems().size() == count);
        planTab = fx(this::selectedTab);
        plan = fx(() -> tab().location().plan());
        var created = readPlan();
        check(created.ordered().getFirst().state() == StepState.READY && created.ordered().getFirst().task() == null,
                "Creating plan submitted a task");
        if (joint) {
            change(() -> {
                table().getSelectionModel().select(1);
                check(step(1).state() == StepState.WAITING && find("plan-action").isDisabled(), "Early replacement");
                table().getSelectionModel().selectFirst();
            });
            var waiting = created.ordered().getLast();
            check(waiting.spec().inputs().contains(new Requirement(null, ordered.id()))
                    && waiting.spec().inputs().contains(new Requirement(lower, null)), "Wrong page binding");
        }
        panel("plan");
        capture(prefix + "06-created");
    }

    private void generate(String prefix) throws Exception {
        until(() -> find("plan-action") instanceof Button b && !b.isDisabled());
        change(() -> {
            var start = (Button) find("plan-action");
            start.fire();
            start.fire();
        });
        until(() -> find("generation-base") instanceof TextArea text && text.getText().contains("菱形袖章"));
        check(fx(() -> tab().location().exact().equals(shot) && plan.equals(tab().location().plan())), "Shot handoff");
        var form = fx(this::selectedTab);
        if (jointRejection && prefix.isEmpty()) originalForm = form;
        change(() -> ((TextArea) find("generation-addition")).setText("退潮的清晨，林遥在海堤上远眺，左臂为菱形袖章。"));
        if (wire != null) Integration03Desktop.configure(this, wire);
        capture(prefix + "07-generate");
        press("generation-preview");
        until(() -> find("generation-final") != null);
        press("generation-send");
        answer(ButtonType.NO);
        check(readPlan().ordered().getFirst().task() == null, "Cancellation submitted task");
        change(() -> ((TextArea) find("generation-addition")).appendText(" 海面有晨雾。"));
        until(() -> find("generation-final") == null && find("generation-send").isDisabled());
        select(planTab);
        press("plan-action");
        until(() -> selectedTab() == form);
        check(fx(() -> ((TextArea) find("generation-addition")).getText().contains("晨雾")), "Lost prompt");
        press("generation-preview");
        until(() -> find("generation-final") != null && !find("generation-send").isDisabled());
        capture(prefix + "08-preview");
        change(() -> {
            var submit = (Button) find("generation-send");
            submit.fire();
            submit.fire();
        });
        if (wire == null) answer(ButtonType.YES);
        else Integration03Desktop.observeSubmission(this, wire);
        if (controlledRecovery) restorePlanDownload(form);
        until(() -> find("generation-review") != null);
        var waiting = readPlan().ordered().getFirst();
        check(waiting.task() != null && waiting.state() == StepState.AWAITING_ACCEPTANCE && waiting.result() == null
                && current(frame.asset()).equals(frame) && (single || readPlan().ordered().getLast().state() == StepState.WAITING),
                "Candidate prematurely became a result");
        select(planTab);
        until(() -> button(tab().content(), "查看候选") != null);
        command("查看候选");
        until(() -> find("task-review") != null);
        check(fx(() -> tab().location().task().equals(waiting.task())), "Wrong task");
        var task = fx(this::selectedTab);
        picture();
        capture(prefix + "09-task");
        press("task-review");
        until(() -> find("candidate-adopt") != null);
        var candidate = fx(this::selectedTab);
        review = fx(() -> tab().location());
        panel("generate");
        until(() -> ((ListView<?>) node(stage, "#side-generate #task-rows")).getItems().size() == (prefix.isEmpty() ? 1 : 2));
        select(form);
        press("generation-review");
        until(() -> selectedTab() == candidate);
        command("所属任务");
        until(() -> selectedTab() == task);
        press("task-review");
        until(() -> selectedTab() == candidate && find("candidate-adopt") != null);
        picture();
        capture(prefix + "10-candidate");
        System.out.println("Confirmed once, exact plan and task reused, pending candidate verified");
    }

    private boolean jobShows(TaskId task, JobState state, String progress) {
        var rows = ((ListView<?>) node(stage, "#bottom-job-list")).getItems();
        return rows.size() == 1 && rows.getFirst() instanceof JobView row && task.value().equals(row.job())
                && project.context().session().equals(row.session()) && row.state() == state
                && BottomPanel.describe(row).contains(progress);
    }

    private boolean formShows(String text) {
        return originalForm.getContent().lookupAll(".label").stream()
                .anyMatch(n -> n instanceof Label l && l.getText() != null && l.getText().contains(text));
    }

    private void restorePlanDownload(Tab form) throws Exception {
        originalForm = form;
        click(stage, "#nav-jobs");
        var started = readPlan();
        var first = started.ordered().getFirst();
        var task = first.task();
        check(task != null && first.state() == StepState.RUNNING && first.result() == null, "Lost plan binding");
        until(() -> jobShows(task, JobState.QUEUED, "恢复下载") && formShows("恢复下载"));
        check(fx(() -> find("generation-review") == null && find("generation-preview").isDisabled()
                && find("generation-send").isDisabled()), "Failed delivery released an occupied step");
        command("查看原任务");
        until(() -> task.equals(tab().location().task()) && find("task-resume-download") != null);
        check(wire.posts.get() == 1 && wire.gets.get() == 1 && count("gen_attempt WHERE remote_outcome='SUCCEEDED'"
                + " AND delivery_state='FAILED_RETRYABLE'") == 1, "Not the original failed download");
        wire.failDownload = false;
        press("task-resume-download");
        answer(ButtonType.YES);
        until(() -> find("task-review") != null && find("task-plan-status") instanceof Label l
                && l.getText().contains("计划状态尚未同步") && formShows("计划反馈待核对")
                && jobShows(task, JobState.COMPLETED, "计划反馈待核对"));
        check(readPlan().equals(started) && count("gen_candidate WHERE task_id=? AND state='AVAILABLE'",
                task.value().toString()) == 1, "Download advanced the plan or lost the original candidate");
        capture("plan-pending");
        command("核对步骤就绪");
        // The hidden generation tab, including its original result label, must update without reactivation.
        until(() -> find("task-plan-status") instanceof Label l && l.getText().contains("待确认")
                && jobShows(task, JobState.COMPLETED, "等待审核") && formShows("等待审核") && !formShows("计划反馈待核对"));
        var ready = readPlan();
        check(ready.revision() == started.revision() + 1 && task.equals(ready.ordered().getFirst().task())
                && ready.ordered().getFirst().state() == StepState.AWAITING_ACCEPTANCE,
                "Ready feedback must advance this step exactly once");
        select(form);
        until(() -> find("generation-review") instanceof Button b && b.getText().equals("核对并采用") && !b.isDisabled());
        check(fx(() -> find("generation-preview").isDisabled() && find("generation-send").isDisabled()
                && find("generation-final") == null && !formShows("计划反馈待核对")), "Stale feedback or resubmission");
        capture("plan-ready");
        click(stage, "#toggle-bottom");
    }

    private void recovery() throws Exception {
        sample(true);
        edit();
        createPlan("");
        wire.failDownload = true;
        generate("");
        adopt();
        select(originalForm);
        until(() -> find("generation-review") instanceof Button b && b.getText().equals("查看采用记录")
                && button(tab().content(), "查看正式画格") != null);
        check(fx(() -> find("generation-preview").isDisabled() && find("generation-send").isDisabled()
                && button(tab().content(), "核对并采用") == null && !formShows("计划反馈待核对")),
                "Adopted plan can still generate or accept a candidate");
        capture("plan-adopted");
        check(wire.posts.get() == 1 && wire.gets.get() == 2 && count("gen_call") == 1 && count("gen_task") == 1
                && count("gen_candidate") == 1 && count("gen_candidate WHERE state='ADOPTED' AND task_id=? AND candidate_id=?",
                review.task().value().toString(), review.candidate().value().toString()) == 1,
                "Plan recovery repeated an inference, download, task or candidate");
        check(close(desktop, project), "Close after plan recovery");
        System.out.println("PASS background plan download, explicit ready feedback, original adoption, 1 POST / 2 GET");
    }

    private void rejectAndReplan() throws Exception {
        var rejected = readPlan().ordered().getFirst();
        var oldPlan = plan;
        command("不采用");
        answer(ButtonType.YES);
        until(() -> find("candidate-replan") != null);
        check(current(frame.asset()).equals(frame) && readPlan().ordered().getFirst().equals(rejected),
                "Rejection changed final version or plan");
        if (jointRejection) inspectRejection();
        else press("candidate-replan");
        until(() -> tab() instanceof ImpactTab);
        createPlan("retry-");
        if (jointRejection) assertRejectionHistory(false);
        generate("retry-");
        check(!readPlan().ordered().getFirst().task().equals(rejected.task())
                && ok(project.runtime().plans().get(query(project), oldPlan)).ordered().getFirst().equals(rejected),
                "Overwrote a rejected review");
    }

    private void rejectionDetails() throws Exception {
        until(() -> tab() instanceof PlanTab && find("plan-review-status") instanceof Label label
                && label.getText().contains("唯一候选已拒绝") && label.getText().contains("重新规划")
                && button(tab().content(), "查看拒绝记录") != null);
        check(fx(() -> button(tab().content(), "查看候选") == null
                && button(tab().content(), "核对原任务") == null && step(1).state() == StepState.WAITING),
                "Rejected task still offers acceptance or unlocked the page");
    }

    private void assertRejectionHistory(boolean adopted) {
        var old = ok(project.runtime().plans().get(query(project), originalPlan.id()));
        check(old.ordered().getFirst().task().equals(rejectedCandidate.task())
                && old.ordered().stream().allMatch(s -> s.result() == null)
                && (old.ordered().getLast().state() == StepState.WAITING || old.ordered().getLast().state() == StepState.BLOCKED)
                && current(page.asset()).equals(page), "Rejected plan or dependent page was advanced");
        int expected = adopted ? 2 : 1;
        check(count("gen_candidate WHERE candidate_id=? AND task_id=? AND state='REJECTED'",
                        rejectedCandidate.candidate().value().toString(), rejectedCandidate.task().value().toString()) == 1
                && count("gen_task") == expected && count("gen_call") == expected && count("gen_candidate") == expected
                && count("operation WHERE action='ADOPT'") == (adopted ? 1 : 0)
                && count("operation WHERE action='REPLACE_SLOTS'") == 0, "Implicit generation or loss of history");
    }

    private void inspectRejection() throws Exception {
        originalPlan = readPlan();
        rejectedCandidate = review;
        var rejectedTab = fx(this::selectedTab);
        select(originalForm);
        until(() -> find("generation-review") instanceof Button b && b.getText().equals("查看拒绝记录"));
        press("generation-review");
        until(() -> selectedTab() == rejectedTab && find("candidate-replan") != null);
        press("generation-return-plan");
        rejectionDetails();
        capture("rejected-plan");
        check(impacts(null).stream().anyMatch(i -> i.output().equals(frame)), "Rejection removed the impact");
        var first = project;
        check(close(desktop, first), "Close after rejection");
        ok(fx(() -> desktop.open(first.id(), first.context().project().directory())));
        use(fx(() -> desktop.windows().getLast()));
        size(stage, 1360, 780);
        check(readPlan().equals(originalPlan), "Restart changed rejected plan");
        ok(fx(() -> host.open(StartViews.overview(project.context().session()))));
        until(() -> find("overview-plan-" + plan) instanceof Button b
                && b.getGraphic().lookupAll(".label").stream().anyMatch(n ->
                n instanceof Label l && l.getText().contains("已拒绝")));
        panel("plan");
        until(() -> stage.getScene().lookup("#plans-" + plan) instanceof Button b && b.getText().contains("已拒绝"));
        capture("rejected-overview");
        click(stage, "#plans-all");
        until(() -> find("plans") instanceof TableView<?> list && list.lookupAll(".label").stream()
                .anyMatch(n -> n instanceof Label l && l.getText().contains("已拒绝")));
        click(stage, "#plans-" + plan);
        rejectionDetails();
        press("plan-action");
        until(() -> find("candidate-replan") != null);
        var history = fx(this::selectedTab);
        check(fx(() -> review.candidate().equals(tab().location().candidate()) && find("candidate-adopt") == null),
                "Rejection record opened another candidate or offered adoption");
        command("所属任务");
        until(() -> find("task-review") instanceof Button b && b.getText().equals("查看拒绝记录")
                && find("task-plan-status") instanceof Label l && l.getText().contains("唯一候选已拒绝")
                && review.task().equals(tab().location().task()));
        press("task-review");
        until(() -> selectedTab() == history && find("candidate-replan") != null);
        press("generation-return-plan");
        rejectionDetails();
        press("plan-replan");
        until(() -> tab() instanceof ImpactTab && frame.equals(tab().location().exact()));
        selectIssue(frame);
        capture("rejected-replan");
        assertRejectionHistory(false);
    }

    private void resumeCandidate() throws Exception {
        var original = readPlan();
        var first = project;
        check(close(desktop, first), "Close with a candidate awaiting review");
        ok(fx(() -> desktop.open(first.id(), first.context().project().directory())));
        use(fx(() -> desktop.windows().getLast()));
        size(stage, 1360, 780);
        panel("plan");
        click(stage, "#plans-" + plan);
        until(() -> tab() instanceof PlanTab && button(tab().content(), "核对原任务") != null);
        planTab = fx(this::selectedTab);
        command("核对原任务");
        until(() -> !tab().dirty() && button(tab().content(), "查看候选") != null);
        check(readPlan().equals(original), "Rechecking the original task advanced the plan twice");
        command("查看候选");
        until(() -> find("task-review") != null);
        press("task-review");
        until(() -> find("candidate-adopt") != null);
        var reopened = fx(() -> tab().location());
        check(!reopened.session().equals(review.session()) && reopened.task().equals(review.task())
                && reopened.candidate().equals(review.candidate()), "Lost candidate across restart");
        review = reopened;
        System.out.println("Reopened and reconciled original task and candidate without a second transition");
    }

    private void adopt() throws Exception {
        press("candidate-adopt");
        answer(ButtonType.NO);
        check(current(frame.asset()).equals(frame), "Cancelled adoption created a version");
        until(() -> find("candidate-adopt") instanceof Button b && !b.isDisabled());
        change(() -> {
            var submit = (Button) find("candidate-adopt");
            submit.fire();
            submit.fire();
        });
        answer(ButtonType.YES);
        until(() -> find("candidate-open") != null);
        press("candidate-open");
        until(() -> find("frame-redraw") != null);
        picture();
        capture("11-frame");
        generated = fx(() -> tab().location().exact());
        var data = detail(generated);
        var source = data.generation();
        check(generated.asset().equals(frame.asset()) && data.info().versionNumber() == 2
                && source.originalFrame().equals(frame) && source.task().equals(review.task())
                && source.candidate().equals(review.candidate()) && source.attempt() == 1
                && source.endpoint().mode() == (wire == null ? Mode.MOCK : Mode.REAL) && source.shot().equals(shot)
                && uses(generated, scene) && uses(generated, updated) && uses(generated, shot)
                && !uses(generated, role) && uses(frame, role)
                && current(lower.asset()).equals(lower) && current(page.asset()).equals(page), "Incorrect adoption");
        press("generation-return-plan");
        until(() -> selectedTab() == planTab && step(0).state() == StepState.DONE
                && table().getSelectionModel().getSelectedIndex() == 0);
        check(readPlan().ordered().getFirst().result().equals(generated), "Wrong plan result");
        panel("plan");
        capture("12-adopted");
        observations();
        var open = impacts(null);
        check(open.stream().anyMatch(i -> i.output().equals(frame) && i.actual().equals(role))
                && open.stream().anyMatch(i -> i.output().equals(page) && i.actual().equals(frame)
                && generated.equals(i.target()) && i.positions().equals(List.of("TOP"))), "Missing live V1 dependency");
        check(open.stream().noneMatch(i -> i.output().equals(generated) && i.actual().equals(role)),
                "Duplicate role issue on the new frame");
        System.out.println("Frame V2 and V1 references preserved. Candidate adoption resolved only its own causes");
    }

    private void observations() {
        for (var i : impacts(null)) {
            var output = detail(i.output());
            var actual = detail(i.actual());
            System.out.printf("Impact %s V%d → %s V%d %s %s %s%n", output.name(), output.info().versionNumber(),
                    actual.name(), actual.info().versionNumber(), i.kind(), i.state(), i.positions());
        }
    }

    private void swap() throws Exception {
        until(() -> step(1).state() == StepState.READY);
        change(() -> table().getSelectionModel().select(1));
        press("plan-action");
        until(() -> find("plan-page-top-before") != null && find("plan-page-bottom-after") != null);
        check(fx(() -> tab().location().exact().equals(page) && tab().location().plan().equals(plan)
                && ((Label) find("plan-page-bottom")).getText().contains("保留")), "Wrong plan page");
        press("plan-page-action");
        until(() -> find("plan-page-action") instanceof Button b && b.getText().equals("保存新版本") && !b.isDisabled());
        capture("13-swap");
        press("plan-page-action");
        answer(ButtonType.NO);
        check(current(page.asset()).equals(page) && readPlan().ordered().getLast().result() == null, "Cancelled swap");
        until(() -> find("plan-page-action") instanceof Button b && !b.isDisabled());
        change(() -> {
            var save = (Button) find("plan-page-action");
            save.fire();
            save.fire();
        });
        answer(ButtonType.YES);
        until(() -> find("plan-page-status") instanceof Label status && status.getText().contains("已保存页面"));
        replaced = current(page.asset());
        check(detail(replaced).info().versionNumber() == 2 && slots(replaced).getFirst().frame().equals(generated)
                && slots(replaced).getLast().frame().equals(lower) && slots(page).getFirst().frame().equals(frame)
                && slots(page).getLast().equals(slots(replaced).getLast()) && current(last.asset()).equals(last),
                "Slot or history changed");
        press("plan-page-back");
        until(() -> selectedTab() == planTab && step(1).state() == StepState.DONE
                && table().getSelectionModel().getSelectedIndex() == 1);
        check(readPlan().ordered().getLast().result().equals(replaced) && PlansPanel.completed(readPlan()), "Plan incomplete");
        capture("14-complete");
        graph(replaced, generated, updated, "15-new-graph");
        select(planTab);
        press("plan-impacts");
        until(() -> tab() instanceof ImpactTab && table() != null);
        var remaining = impacts(null);
        System.out.println("Open issues after swap: " + remaining.size());
        observations();
        check(remaining.size() == 1, "Expected only the retained lower panel to need review");
        for (var issue : remaining) {
            check(issue.output().equals(replaced) && issue.actual().equals(role)
                    && updated.equals(issue.target()) && issue.positions().equals(List.of("BOTTOM")), "Unrelated open cause");
            selectIssue(replaced);
            change(() -> {
                ((TextField) tab().content().lookup(".text-field")).setText("下格为换装前的投递情节，明确沿用原画格。");
                pick("复核决定").getSelectionModel().selectFirst();
            });
            command("确认本项");
            until(() -> !tab().dirty());
        }
        until(() -> table().getItems().isEmpty());
        press("export-verify");
        until(() -> find("export-preflight") instanceof Label l && l.getText().contains("已核实 2 页原件"));
        check(impacts(null).isEmpty(), "Export still blocked");
        capture("16-reviewed");
        select(planTab);
        press("plan-page-export");
        export(false);
        verifyImages();
        System.out.println("Page V2, unchanged lower panel and second page, reviewed release, four decoded PNGs verified");
    }

    private void graph(Ref output, Ref expectedFrame, Ref expectedRole, String name) throws Exception {
        if (output.equals(page)) {
            ok(fx(() -> host.open(EvidenceViews.at(View.HISTORY, project.context().session(), page))));
            until(() -> find("history-versions") instanceof TableView<?> list && list.getItems().size() == 2);
            command("依赖追溯");
            until(() -> find("trace-paths") instanceof TableView<?> table && !table.getItems().isEmpty());
        }
        command("查看依赖图");
        until(() -> tab() instanceof GraphTab graph && graph.ready() && output.equals(graph.exact)
                && graph.scene.edges().stream().anyMatch(e -> e.output().equals(output) && e.link().input().equals(expectedFrame))
                && graph.scene.edges().stream().anyMatch(e -> e.output().equals(expectedFrame) && e.link().input().equals(expectedRole)));
        capture(name);
    }

    private void export(boolean draft) throws Exception {
        var dialog = modal("page-export", "export-all");
        click(dialog, "#export-next");
        until(() -> ((Label) node(dialog, "#export-status")).getText().contains(draft ? "只能导出样稿" : "可导出成品"));
        check(fx(() -> node(dialog, "#export-next").isDisabled() == draft), "Release not gated");
        captureDialog(dialog, draft ? "before-sample" : "17-preflight");
        if (draft) click(dialog, "#export-sample");
        click(dialog, "#export-next");
        until(() -> ((Label) node(dialog, "#export-status")).getText().equals("已发布 2 / 2 页"));
        if (!draft) captureDialog(dialog, "18-export");
        click(dialog, "#export-close");
        until(() -> !dialog.isShowing());
    }

    private BufferedImage image(String kind, int index) throws Exception {
        var file = project.context().project().directory().resolve("exports/PanelWeft-" + kind + "-000" + index + ".png");
        var png = ImageIO.read(file.toFile());
        check(png.getWidth() == 1200 && png.getHeight() == 1700, "PNG dimensions");
        return png;
    }

    private void verifyImages() throws Exception {
        var before = image("样稿", 1);
        var after = image("成品", 1);
        var end = image("成品", 2);
        check(order().equals(List.of(page.asset(), last.asset())), "Page order");
        try (var files = Files.list(project.context().project().directory().resolve("exports"))) {
            check(files.filter(p -> p.toString().endsWith(".png")).count() == 4, "Unexpected extra publication");
        }
        check(!Arrays.equals(row(before, 420), row(after, 420)) && after.getRGB(470, 420) != after.getRGB(5, 5)
                && after.getRGB(470, 1190) != after.getRGB(5, 5), "Top did not change or empty new page");
        for (int y = 840; y < 1700; y++) check(Arrays.equals(row(before, y), row(after, y)), "Changed bottom");
        var previous = image("样稿", 2);
        for (int y = 0; y < 1700; y++) check(Arrays.equals(row(previous, y), row(end, y)), "Changed second page");
    }

    private static int[] row(BufferedImage image, int y) { return image.getRGB(0, y, 1200, 1, null, 0, 1200); }

    private void isolated(Desktop.ProjectWindow other) throws Exception {
        check(ok(other.runtime().plans().list(new Window(query(other), 0, 40, null))).items().isEmpty(), "Foreign plan");
        check(other.runtime().generation().orElseThrow().status(query(other), review.task()).toCompletableFuture()
                .get(10, TimeUnit.SECONDS).status() != Status.OK, "Foreign task");
        check(other.runtime().queries().summary(query(other), frame.asset()).toCompletableFuture()
                .get(10, TimeUnit.SECONDS).status() != Status.OK, "Foreign frame");
        var otherReview = new Location(View.CANDIDATE, other.context().session(), null, null, null, null, null, null,
                review.task(), review.candidate(), null, null);
        check(fx(() -> other.host().open(otherReview)).toCompletableFuture().get(10, TimeUnit.SECONDS).status() != Status.OK,
                "Foreign candidate");
    }

    private void run() throws Exception {
        sample(true);
        ok(fx(() -> desktop.sample(windows.root())));
        var other = fx(() -> desktop.windows().getLast());
        change(stage::toFront);
        edit();
        createPlan("");
        generate("");
        if (wire != null) check(wire.posts.get() == 1 && wire.gets.get() == 1, "Unexpected retry");
        if (single) rejectAndReplan();
        else resumeCandidate();
        adopt();
        if (jointRejection) assertRejectionHistory(true);
        if (!single) {
            swap();
            graph(page, frame, role, "19-old-graph");
        }
        isolated(other);
        check(close(desktop, other), "Close second project");
        ok(fx(() -> desktop.open(other.id(), other.context().project().directory())));
        var reopened = fx(() -> desktop.windows().getLast());
        isolated(reopened);
        check(close(desktop, reopened), "Close reopened second window");
        var first = project;
        check(close(desktop, first), "Close primary project");
        ok(fx(() -> desktop.open(first.id(), first.context().project().directory())));
        use(fx(() -> desktop.windows().getFirst()));
        check(PlansPanel.completed(readPlan()) && detail(generated).info().versionNumber() == 2
                && uses(frame, role) && uses(generated, updated) && current(lower.asset()).equals(lower)
                && current(page.asset()).equals(single ? page : replaced), "Restart state");
        check(ok(project.runtime().pending(project.runtime().session())).isEmpty(), "Unacknowledged result");
        if (jointRejection) {
            assertRejectionHistory(true);
            System.out.println("PASS rejected plan and downstream wait, overview, history, targeted replan, two explicit calls");
        }
        panel("plan");
        click(stage, "#plans-" + plan);
        until(() -> tab() instanceof PlanTab && table() != null && table().getItems().size() == (single ? 1 : 2));
        check(close(desktop, project), "Close reopened primary window");
        System.out.println("PASS " + (single ? "single, rejection and explicit replan" : "two-step update and export")
                + ", isolated windows and restart");
    }

    public static void main(String[] args) throws Exception {
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        var out = Path.of(args[0]);
        var windows = new LifecycleProbe(out);
        var mode = args.length > 1 ? args[1] : "";
        var wire = "--controlled".equals(mode) || "--controlled-recovery".equals(mode) ? new ControlledImages() : null;
        windows.start(wire == null ? ImageServices.production() : wire.services());
        var test = new Integration02Desktop(windows, out, mode);
        test.wire = wire;
        try {
            if (test.controlledRecovery) test.recovery();
            else test.run();
        } catch (Throwable failure) {
            failure.printStackTrace();
            if (test.stage != null && fx(test.stage::isShowing)) {
                test.capture("failure");
                var dialog = fx(() -> owned(test.stage));
                if (dialog != null) test.captureDialog(dialog, "failure-dialog");
            }
            throw failure;
        } finally {
            try { windows.stop(); }
            finally { Platform.exit(); }
        }
    }
}

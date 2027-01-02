package org.panelweft.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.stage.Stage;
import org.panelweft.api.AssetId;
import org.panelweft.api.Code;
import org.panelweft.api.Fact;
import org.panelweft.api.Feedback;
import org.panelweft.api.OperationId;
import org.panelweft.api.OrderKind;
import org.panelweft.api.Plan;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Requirement;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Step;
import org.panelweft.api.StepSpec;
import org.panelweft.api.StepState;
import org.panelweft.api.TextContent;
import org.panelweft.api.Use;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Work;
import org.panelweft.api.Write;
import org.panelweft.editor.model.PlanMode;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.Typography;
import org.panelweft.ui.View;
import org.panelweft.ui.WorkspaceTab;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/**
 * Real formal-workbench acceptance for A25-01 / A25-03: explicit plan-step start/exit
 * through the shared editor context bar, the full "前往编辑 -> 显式开始 -> 修改 -> 保存 ->
 * 返回计划" control path, blocked states, stale-plan rejection, independent exit save,
 * history read-only and tab-switch input retention. Every state transition is triggered
 * through JavaFX controls; the probe never calls PlanStepHandoff methods directly.
 */
public final class PlanStepProbe {
    @FunctionalInterface
    private interface Check { boolean get() throws Exception; }

    private final LifecycleProbe windows;
    private final Path out;
    private Desktop.ProjectWindow project;
    private Stage stage;
    private ProjectRuntime runtime;
    private Session session;

    private PlanStepProbe(Path out) throws Exception {
        this.out = Files.createDirectories(out);
        this.windows = new LifecycleProbe(out);
    }

    public static void main(String[] args) throws Exception {
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            new PlanStepProbe(Path.of(args[0])).run();
        } finally {
            Platform.exit();
        }
    }

    private Query query() { return new Query(session, UUID.randomUUID()); }
    private Node content() { return active(project).content(); }
    private EditTab edit() { return (EditTab) active(project); }

    private static void await(String description, Check condition) throws Exception {
        for (int i = 0; i < 400; i++) {
            if (condition.get()) return;
            Thread.sleep(50);
        }
        throw new AssertionError("条件未满足：" + description);
    }

    private Node barNode() {
        if (!(active(project) instanceof EditTab)) return null;
        return content().lookup(".plan-context");
    }

    private String barTextNow() {
        var bar = barNode();
        if (bar == null) return "";
        return String.join(" | ", bar.lookupAll(".label").stream()
                .filter(n -> n instanceof Label label && label.isVisible() && label.getText() != null)
                .map(n -> ((Label) n).getText()).toList());
    }

    private Button barButton(String text) {
        var bar = barNode();
        if (bar == null) return null;
        return bar.lookupAll(".button").stream()
                .filter(n -> n instanceof Button b && text.equals(b.getText()) && b.isVisible() && b.isManaged())
                .map(Button.class::cast).findFirst().orElse(null);
    }

    private void pressBar(String text) throws Exception {
        until(() -> {
            var b = barButton(text);
            return b != null && !b.isDisabled() && b.getWidth() > 0;
        });
        change(() -> {
            var b = barButton(text);
            check(b != null && !b.isDisabled(), "缺少或禁用计划栏按钮 " + text);
            b.fire();
        });
    }

    private Button contentButton(String text) {
        return content().lookupAll(".button").stream()
                .filter(n -> n instanceof Button b && text.equals(b.getText()) && b.isVisible() && b.isManaged())
                .map(Button.class::cast).findFirst().orElse(null);
    }

    private Button paneButton(String text) {
        return contentButton(text);
    }

    private MenuItem saveItem() {
        var bar = (MenuBar) stage.getScene().lookup(".menu-bar");
        for (Menu menu : bar.getMenus()) {
            if (!"编辑".equals(menu.getText())) continue;
            for (MenuItem item : menu.getItems()) if ("保存".equals(item.getText())) return item;
        }
        throw new AssertionError("找不到工作台保存菜单");
    }

    private boolean saveMenuEnabledNow() {
        return !saveItem().isDisable();
    }

    private boolean saveMenuEnabled() throws Exception {
        return fx(this::saveMenuEnabledNow);
    }

    private void workbenchSave() throws Exception {
        change(() -> {
            var item = saveItem();
            check(!item.isDisable(), "工作台保存应可用");
            item.fire();
        });
    }

    private List<TextArea> editableAreasNow() {
        return content().lookupAll(".text-area").stream()
                .filter(n -> n instanceof TextArea area && area.isEditable() && !area.isDisabled())
                .map(TextArea.class::cast).toList();
    }

    private void editDescription(String text) throws Exception {
        until(() -> !editableAreasNow().isEmpty());
        change(() -> editableAreasNow().getFirst().setText(text));
    }

    private String descriptionNow() {
        var areas = editableAreasNow();
        return areas.isEmpty() ? "" : areas.getFirst().getText();
    }

    private Ref shotNamed(String name) {
        for (AssetId id : ok(runtime.structures().order(query(), OrderKind.SHOTS)).members()) {
            var summary = ok(runtime.queries().summary(query(), id));
            if (name.equals(summary.name())) return summary.current();
        }
        throw new AssertionError("缺少分镜 " + name);
    }

    private UUID createPlan(StepSpec... steps) {
        var preview = ok(runtime.plans().preview(query(), List.of(steps)));
        var receipt = ok(runtime.plans().create(
                new Write(session, new OperationId(UUID.randomUUID()), null, null, null), preview));
        ok(runtime.acknowledge(Optional.of(session), receipt.key(), Status.OK));
        return receipt.objects().getFirst();
    }

    private void externalStart(UUID planId, StepSpec step) {
        long revision = ok(runtime.plans().get(query(), planId)).revision();
        var write = new Write(session, new OperationId(UUID.randomUUID()), null, null, step.id());
        var feedback = new Feedback(planId, step.id(), revision, Fact.STARTED, null, null, null, null);
        var receipt = ok(runtime.plans().feedback(write, feedback));
        ok(runtime.acknowledge(Optional.of(session), receipt.key(), Status.OK));
    }

    private List<Requirement> inputsFor(Ref base) {
        return ok(runtime.queries().detail(query(), base)).effective().stream()
                .map(link -> new Requirement(link.input(), null)).toList();
    }

    private List<Requirement> inputsWithPredecessor(Ref base, AssetId asset, UUID predecessor) {
        return ok(runtime.queries().detail(query(), base)).effective().stream()
                .map(link -> link.input().asset().equals(asset)
                        ? new Requirement(null, predecessor)
                        : new Requirement(link.input(), null))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private TableView<Step> stepsTable() {
        return (TableView<Step>) active(project).content().lookup("#plan-steps");
    }

    private PlanTab openPlanTab(UUID planId, UUID stepId) throws Exception {
        ok(fx(() -> project.host().open(EvidenceViews.plan(session, planId, stepId))));
        until(() -> active(project) instanceof PlanTab t && t.content().lookup("#plan-steps") instanceof TableView<?>);
        var tab = fx(() -> (PlanTab) active(project));
        selectProjectedStep(tab, ok(runtime.plans().get(query(), planId)), stepId);
        return tab;
    }

    private static Step step(Plan plan, UUID id) {
        return plan.ordered().stream().filter(s -> id.equals(s.spec().id())).findFirst().orElseThrow();
    }

    private void selectProjectedStep(PlanTab tab, Plan expected, UUID id) throws Exception {
        // Independent writes can change both projected states without changing the plan revision.
        var target = step(expected, id);
        until(() -> active(project) == tab && stepsTable().getItems().equals(expected.ordered()));
        change(() -> {
            var table = stepsTable();
            check(table.getItems().equals(expected.ordered()), "表格已偏离 Core 的步骤投影");
            table.getSelectionModel().select(table.getItems().indexOf(target));
        });
        until(() -> active(project) == tab && stepsTable().getItems().equals(expected.ordered())
                && target.equals(stepsTable().getSelectionModel().getSelectedItem()));
    }

    private void assertDownstreamGuard(PlanTab tab, Plan expected, StepSpec downstream) throws Exception {
        selectProjectedStep(tab, expected, downstream.id());
        if (step(expected, downstream.id()).state() == StepState.WAITING) {
            until(() -> contentButton("等待前置") != null && contentButton("等待前置").isDisabled());
        } else {
            check(step(expected, downstream.id()).state() == StepState.BLOCKED, "失效前置的下游应受阻");
            pressContentButton("核对后重试");
            until(() -> active(project) == tab && tab.status.getText().startsWith("请刷新计划"));
        }
        check(fx(() -> contentButton("前往编辑") == null), "前置未满足不得提供前往编辑");
        var base = downstream.base();
        var route = fx(() -> project.host().open(new Location(View.EDIT, session, base.asset(), base, null, null,
                null, null, null, null, expected.id(), downstream.id()))).toCompletableFuture().join();
        check(route.status() != Status.OK && route.problem().code() == Code.STATE_CONFLICT,
                "前置未满足的步骤应因状态冲突拒绝进入编辑");
        check(fx(() -> active(project) == tab), "前置未满足不得打开编辑页");
        check(expected.equals(ok(runtime.plans().get(query(), expected.id()))), "前置未完成不得推进计划或步骤");
        check(ok(runtime.queries().summary(query(), base.asset())).current().equals(base), "下游正式版本不得改变");
    }

    private void pressContentButton(String text) throws Exception {
        until(() -> {
            var b = contentButton(text);
            return b != null && !b.isDisabled() && b.getWidth() > 0;
        });
        change(() -> {
            var b = contentButton(text);
            check(b != null && !b.isDisabled(), "缺少或禁用按钮 " + text);
            b.fire();
        });
    }

    private void selectTab(WorkspaceTab page) throws Exception {
        change(() -> {
            var tab = project.host().tabs().getTabs().stream()
                    .filter(t -> t.getUserData() == page).findFirst().orElseThrow(() -> new AssertionError("找不到标签"));
            project.host().tabs().getSelectionModel().select(tab);
        });
    }

    private void closeSelectedTab() throws Exception {
        change(() -> {
            var tab = project.host().tabs().getSelectionModel().getSelectedItem();
            Event.fireEvent(tab, new Event(Tab.TAB_CLOSE_REQUEST_EVENT));
        });
    }

    private void answer(String text) throws Exception {
        until(() -> owned(stage) != null);
        var dialog = fx(() -> owned(stage));
        change(() -> {
            var root = dialog.getScene().getRoot();
            var target = root.lookupAll(".button").stream()
                    .filter(n -> n instanceof Button b && text.equals(b.getText()) && b.isVisible() && !b.isDisabled())
                    .map(Button.class::cast).findFirst().orElseThrow(() -> new AssertionError("对话框缺少按钮 " + text));
            target.fire();
        });
    }

    private void shot(String name) throws Exception {
        var image = fx(() -> raster(stage.getScene().snapshot(null)));
        javax.imageio.ImageIO.write(image, "png", out.resolve("plan-" + name + ".png").toFile());
        System.out.println("captured plan-" + name + ".png");
    }

    private void run() throws Exception {
        windows.start();
        until(() -> windows.launcher().getScene().lookup("#sample-project") != null);
        click(windows.launcher(), "#sample-project");
        until(() -> owned(windows.launcher()) != null);
        var dialog = fx(() -> owned(windows.launcher()));
        input(dialog, "sample-parent", windows.root().toString());
        until(() -> !node(dialog, "#sample-submit").isDisabled());
        click(dialog, "#sample-submit");
        until(() -> windows.desktop().windows().size() == 1);
        project = fx(() -> windows.desktop().windows().getFirst());
        stage = project.stage();
        runtime = project.runtime();
        session = project.context().session();
        until(() -> active(project) instanceof OverviewTab);
        // A macOS visual area of 827 px can clamp an 800 px scene to 799 px.
        // Ask for the full test height including decorations before checking exact dimensions.
        double minimum = fx(stage::getMinHeight);
        change(() -> stage.setMinHeight(800 + stage.getHeight() - stage.getScene().getHeight()));
        size(stage, 1280, 800);
        change(() -> stage.setMinHeight(minimum));
        change(() -> {
            project.host().showLibrary();
            project.host().panes().left(true);
        });

        // ---------- 1. Full manual plan step through real controls ----------
        Ref delivery = shotNamed("投递");
        var stepSpec = new StepSpec(UUID.randomUUID(), delivery, Work.MANUAL, List.of(), inputsFor(delivery));
        UUID plan1 = createPlan(stepSpec);
        var planTab = openPlanTab(plan1, stepSpec.id());
        pressContentButton("前往编辑");
        until(() -> active(project) instanceof EditTab e && e.handoff() != null && e.ready()
                && e.handoff().mode() == PlanMode.LOCATED);
        var planEdit = edit();
        until(() -> barNode() != null && barTextNow().contains("计划步骤")
                && barTextNow().contains("投递") && barTextNow().contains("尚未开始"));
        check(fx(() -> barButton("开始执行") != null && !barButton("开始执行").isDisabled()),
                "LOCATED 应提供开始执行");
        check(fx(() -> barButton("退出计划编辑") != null && !barButton("退出计划编辑").isDisabled()),
                "应提供退出计划编辑");
        check(fx(() -> barButton("重读计划") != null && !barButton("重读计划").isDisabled()),
                "应提供重读计划");
        check(fx(() -> barButton("核对原操作") == null), "普通定位不应出现核对原操作");
        System.out.println("BAR located: " + fx(this::barTextNow));

        editDescription("计划内修改：雨夜投递");
        until(planEdit::dirty);
        check(fx(() -> paneButton("保存") != null && paneButton("保存").isDisabled()),
                "未开始步骤时面板保存应禁用");
        check(!saveMenuEnabled(), "未开始步骤时工作台保存应禁用");
        check(!fx(() -> planEdit.enabled().contains(TabAction.SAVE)), "未开始步骤 enabled 不应含 SAVE");
        Ref unchanged = ok(runtime.queries().summary(query(), delivery.asset())).current();
        check(unchanged.equals(delivery), "未开始步骤不应产生写入");

        pressBar("开始执行");
        until(() -> planEdit.handoff().mode() == PlanMode.ACTIVE && barTextNow().contains("执行中"));
        await("步骤 RUNNING", () -> ok(runtime.plans().get(query(), plan1)).ordered().getFirst().state() == StepState.RUNNING);
        check(saveMenuEnabled(), "开始后工作台保存应启用");
        check(fx(() -> paneButton("保存") != null && !paneButton("保存").isDisabled()),
                "开始后脏面板保存应启用");
        shot("active");
        workbenchSave();
        await("步骤 DONE", () -> {
            var step = ok(runtime.plans().get(query(), plan1)).ordered().getFirst();
            return step.state() == StepState.DONE && step.result() != null;
        });
        var doneStep = ok(runtime.plans().get(query(), plan1)).ordered().getFirst();
        var savedRef = doneStep.result();
        await("当前版指向步骤结果", () -> ok(runtime.queries().summary(query(), delivery.asset()))
                .current().equals(savedRef));
        var savedDetail = ok(runtime.queries().detail(query(), savedRef));
        check("计划内修改：雨夜投递".equals(((TextContent) savedDetail.content()).text()), "保存后的分镜描述不符");
        until(() -> barTextNow().contains("步骤已完成") || barTextNow().contains("已提交"));
        until(() -> !saveMenuEnabledNow());
        check(fx(() -> barButton("退出计划编辑") != null), "步骤完成后仍可退出计划编辑");
        shot("saved");

        selectTab(planTab);
        until(() -> active(project) == planTab);
        until(() -> stepsTable().getItems().stream().anyMatch(s -> stepSpec.id().equals(s.spec().id())
                && s.state() == StepState.DONE && savedRef.equals(s.result())));
        change(() -> stepsTable().getItems().stream().filter(s -> stepSpec.id().equals(s.spec().id()))
                .findFirst().ifPresent(stepsTable().getSelectionModel()::select));
        until(() -> contentButton("查看正式结果") != null && !contentButton("查看正式结果").isDisabled());
        System.out.println("PASS 1 真实控件：前往编辑 → 开始执行 → 修改 → 工作台保存 → 返回计划 DONE 且结果关联新版");

        // ---------- 2. Exit plan editing: independent save has Write.step == null ----------
        Ref far = shotNamed("远眺");
        Ref roleUsed = ok(runtime.queries().detail(query(), far)).effective().stream()
                .filter(link -> link.use() == Use.CHARACTER).findFirst().orElseThrow().input();
        Ref role = ok(runtime.queries().summary(query(), roleUsed.asset())).current();
        var step2a = new StepSpec(UUID.randomUUID(), role, Work.MANUAL, List.of(), inputsFor(role));
        var step2b = new StepSpec(UUID.randomUUID(), far, Work.MANUAL, List.of(),
                inputsWithPredecessor(far, role.asset(), step2a.id()));
        UUID plan2 = createPlan(step2a, step2b);
        // 2a. The predecessor is executable, but its downstream must wait for a formal result.
        var plan2Tab = openPlanTab(plan2, step2a.id());
        var valid = ok(runtime.plans().get(query(), plan2));
        check(step(valid, step2a.id()).state() == StepState.READY
                && step(valid, step2b.id()).state() == StepState.WAITING
                && valid.ordered().stream().allMatch(s -> s.result() == null), "前置可执行时下游应等待");
        assertDownstreamGuard(plan2Tab, valid, step2b);
        selectProjectedStep(plan2Tab, valid, step2a.id());
        pressContentButton("前往编辑");
        until(() -> active(project) instanceof EditTab e && e.handoff() != null && e.ready()
                && e.handoff().mode() == PlanMode.LOCATED && e != planEdit);
        var exitEdit = edit();
        pressBar("开始执行");
        until(() -> exitEdit.handoff().mode() == PlanMode.ACTIVE);
        editDescription("退出后独立保存内容");
        until(exitEdit::dirty);
        selectTab(plan2Tab);
        until(() -> active(project) == plan2Tab);
        var running = ok(runtime.plans().get(query(), plan2));
        check(step(running, step2a.id()).state() == StepState.RUNNING
                && step(running, step2b.id()).state() == StepState.WAITING, "开始前置不会解除下游等待");
        assertDownstreamGuard(plan2Tab, running, step2b);
        System.out.println("PASS 2a 前置 READY → RUNNING，下游 WAITING、等待前置禁用且路由被拒");
        selectTab(exitEdit);
        until(() -> active(project) == exitEdit);
        check(fx(() -> "退出后独立保存内容".equals(descriptionNow()) && exitEdit.dirty()), "切页后未保存输入丢失");
        pressBar("退出计划编辑");
        until(() -> exitEdit.handoff().mode() == PlanMode.EXITED
                && barTextNow().contains("已退出计划编辑"));
        check(fx(() -> barButton("开始执行") == null && barButton("退出计划编辑") == null), "退出后不再显示开始/退出按钮");
        check(fx(() -> barButton("重读计划") == null), "退出后不再提供重读绑定旧步骤");
        check(fx(() -> paneButton("保存") != null && !paneButton("保存").isDisabled()),
                "退出后独立面板保存应启用");
        check(saveMenuEnabled(), "退出后工作台保存应启用");
        // 2b. Saving the character independently invalidates the predecessor's original base.
        check(running.equals(ok(runtime.plans().get(query(), plan2))), "退出计划编辑不得推进计划");
        workbenchSave();
        await("独立保存产生新当前版", () -> !ok(runtime.queries().summary(query(), role.asset()))
                .current().equals(role));
        var independentSaved = ok(runtime.queries().summary(query(), role.asset())).current();
        check(independentSaved.asset().equals(role.asset()) && !independentSaved.equals(role)
                && !independentSaved.equals(savedRef), "独立保存应产生角色新版本");
        await("前置失效后 Core 投影为 BLOCKED / BLOCKED", () -> {
            var plan = ok(runtime.plans().get(query(), plan2));
            return step(plan, step2a.id()).state() == StepState.BLOCKED
                    && step(plan, step2b.id()).state() == StepState.BLOCKED;
        });
        var blocked = ok(runtime.plans().get(query(), plan2));
        check(blocked.revision() == running.revision() && blocked.ordered().stream()
                .allMatch(s -> s.state() == StepState.BLOCKED && s.result() == null),
                "独立保存不得推进计划修订或产生步骤结果");
        check(step(blocked, step2a.id()).spec().base().equals(role)
                && ("前置步骤受阻 " + step2a.id()).equals(step(blocked, step2b.id()).message()),
                "应为原角色基准失效导致下游受阻");
        until(() -> !saveMenuEnabledNow());
        shot("exited");
        selectTab(plan2Tab);
        assertDownstreamGuard(plan2Tab, blocked, step2b);
        System.out.println("PASS 2b 切页保留输入，退出后独立保存，BLOCKED / BLOCKED，核对后重试不能越过前置");

        // ---------- 3. Stale plan revision blocks old context; explicit reload recovers ----------
        Ref currentDelivery = ok(runtime.queries().summary(query(), delivery.asset())).current();
        Ref currentFar = ok(runtime.queries().summary(query(), far.asset())).current();
        var step3a = new StepSpec(UUID.randomUUID(), currentDelivery, Work.MANUAL, List.of(), inputsFor(currentDelivery));
        var step3b = new StepSpec(UUID.randomUUID(), currentFar, Work.MANUAL, List.of(), inputsFor(currentFar));
        UUID plan3 = createPlan(step3a, step3b);
        var plan3Tab = openPlanTab(plan3, step3a.id());
        pressContentButton("前往编辑");
        until(() -> active(project) instanceof EditTab e && e.handoff() != null && e.ready()
                && e.handoff().planId() != null && e.handoff().planId().equals(plan3));
        var staleEdit = edit();
        pressBar("开始执行");
        until(() -> staleEdit.handoff().mode() == PlanMode.ACTIVE);
        editDescription("计划改版前的修改");
        until(staleEdit::dirty);
        long revisionBefore = ok(runtime.plans().get(query(), plan3)).revision();
        externalStart(plan3, step3b);
        long revisionAfter = ok(runtime.plans().get(query(), plan3)).revision();
        check(revisionAfter > revisionBefore, "外部计划反馈应推进修订");
        change(() -> {
            var item = saveItem();
            check(!item.isDisable(), "过期上下文提交前本地仍显示可保存");
            item.fire();
        });
        until(() -> staleEdit.handoff().mode() == PlanMode.BLOCKED
                && barTextNow().contains("计划修订已变化"));
        Ref stillCurrent = ok(runtime.queries().summary(query(), delivery.asset())).current();
        check(stillCurrent.equals(currentDelivery), "计划修订变化后旧上下文不得提交");
        until(() -> {
            var b = paneButton("保存");
            return b != null && b.isDisabled();
        });
        check(!saveMenuEnabled(), "阻断后工作台保存应禁用");
        shot("stale");
        pressBar("重读计划");
        until(() -> staleEdit.handoff().mode() == PlanMode.ACTIVE
                && staleEdit.handoff().expectedRevision() == revisionAfter
                && barTextNow().contains("执行中"));
        workbenchSave();
        await("重读后保存推进步骤 DONE", () -> {
            var step = ok(runtime.plans().get(query(), plan3)).ordered().stream()
                    .filter(s -> s.spec().id().equals(step3a.id())).findFirst().orElseThrow();
            return step.state() == StepState.DONE && step.result() != null;
        });
        var staleSaved = ok(runtime.plans().get(query(), plan3)).ordered().stream()
                .filter(s -> s.spec().id().equals(step3a.id())).findFirst().orElseThrow().result();
        check(!staleSaved.equals(currentDelivery), "重读后保存应产生新版本");
        check("计划改版前的修改".equals(((TextContent) ok(runtime.queries().detail(query(), staleSaved)).content()).text()),
                "重读后保存内容不符");
        System.out.println("PASS 3 计划改版后旧上下文不能提交；重读计划后按新修订正式保存并推进 DONE");

        // ---------- 4. Historical version stays read-only ----------
        ok(fx(() -> project.host().open(EvidenceViews.at(View.HISTORY, session, staleSaved))));
        until(() -> active(project) instanceof HistoryTab h && h.content().lookup("#history-versions") instanceof TableView<?>);
        @SuppressWarnings("unchecked")
        var versions = (TableView<VersionInfo>) fx(() -> content().lookup("#history-versions"));
        until(() -> versions.getItems().stream().anyMatch(v -> !v.ref().equals(staleSaved)));
        change(() -> versions.getItems().stream().filter(v -> !v.ref().equals(staleSaved)).findFirst()
                .ifPresent(versions.getSelectionModel()::select));
        until(() -> contentButton("打开所选版本") != null && !contentButton("打开所选版本").isDisabled());
        pressContentButton("打开所选版本");
        until(() -> active(project) instanceof EditTab e && e != staleEdit && e.ready() && e.isReadOnly());
        var historyTab = edit();
        check(fx(() -> !historyTab.enabled().contains(TabAction.SAVE)
                && content().lookupAll(".text-area").stream().map(n -> (TextArea) n)
                .noneMatch(TextArea::isEditable)), "历史版本应只读");
        check(fx(() -> content().lookup(".plan-context") == null), "历史只读版本不应带计划上下文栏");
        closeSelectedTab();
        until(() -> !project.host().tabs().getTabs().stream().anyMatch(t -> t.getUserData() == historyTab));
        System.out.println("PASS 4 历史版本只读且不带计划编辑上下文");

        check(close(windows.desktop(), project), "清理后的项目窗口无法关闭");
        windows.stop();
        System.out.println("PLAN PROBE PASS A25-01/A25-03/A33-07 正式工作台真实控件验证");
    }
}

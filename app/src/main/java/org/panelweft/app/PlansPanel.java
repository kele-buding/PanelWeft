package org.panelweft.app;

import java.util.*;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.collections.ListChangeListener;
import javafx.scene.control.Button;
import javafx.scene.control.Tab;
import javafx.scene.layout.VBox;
import org.panelweft.api.*;
import org.panelweft.core.AssetOperations.Caption;
import org.panelweft.ui.*;

/** The single unconfirmed editor lives in the list tab. Following any link here is read-only. */
final class PlansPanel extends RecordPanel {
    private final Button create = row("plans-new", "新建更新计划", Icon.PLUS, this::chooseScope);
    private final Button resume = row("plans-draft", "继续编辑未确认预案", Icon.EDIT, this::openList);
    private final Button list = row("plans-all", "全部更新计划", Icon.PLAN, this::openList);
    private final Button more = Ui.button("加载更多计划", Icon.DOWN, () -> load(false));
    private final VBox current = new VBox();
    private final VBox finished = new VBox();
    private final EvidencePages<PlanReview> pages;
    private final ListChangeListener<Tab> tabs = change -> observeDraft();
    private final ChangeListener<PlanEditor> draft = (p, before, after) -> showDraft(after != null);
    private PlanTab owner;

    PlansPanel(ProjectRuntime runtime, FxWorkbench host, Session session) {
        super(runtime, host, session, "计划", Set.of(Topic.STEP_CHANGED, Topic.TASK_CHANGED,
                Topic.CANDIDATE_CHANGED, Topic.ORDER_CHANGED, Topic.ISSUES_CHANGED,
                Topic.VERSION_CREATED, Topic.CURRENT_CHANGED, Topic.ASSET_STATE_CHANGED, Topic.LINKS_CHANGED));
        pages = new EvidencePages<>(session, runtime::session, Platform::runLater, runtime.display()::captions,
                more::setDisable);
        more.getStyleClass().add("side-row");
        more.setVisible(false);
        for (var b : List.of(list, resume, more)) b.managedProperty().bind(b.visibleProperty());
        body.getChildren().addAll(create, resume, list, group("正式更新计划", current),
                group("已完成计划", finished), more);
        host.tabs().getTabs().addListener(tabs);
        observeDraft();
    }

    private void observeDraft() {
        var next = host.tabs().getTabs().stream().map(Tab::getUserData)
                .filter(PlanTab.class::isInstance).map(PlanTab.class::cast)
                .filter(tab -> session.equals(tab.session) && tab.location().plan() == null)
                .findFirst().orElse(null);
        if (owner != next) {
            if (owner != null) owner.editorProperty().removeListener(draft);
            owner = next;
            if (owner != null) owner.editorProperty().addListener(draft);
        }
        showDraft(owner != null && owner.editor() != null);
    }

    private void showDraft(boolean pending) {
        resume.setVisible(pending);
        list.setVisible(!pending);
        create.setDisable(pending);
        Ui.describe(create, pending ? "已有未确认预案，请先继续编辑或取消原预案" : "从影响清单勾选变更原因");
    }

    private void chooseScope() {
        route(EvidenceViews.at(View.IMPACT, session, null), tab -> {
            if (tab instanceof ImpactTab impact) impact.guidePlan();
        });
    }

    private void openList() { route(EvidenceViews.plan(session, null, null), tab -> {}); }

    @Override void read() { load(true); }

    private void load(boolean reset) {
        pages.read(reset, host.planReviews()::list, plans -> plans.stream().flatMap(row -> row.plan().ordered().stream())
                .map(step -> step.spec().base()).collect(Collectors.toSet()), (batch, names) -> {
            if (reset) {
                current.getChildren().clear();
                finished.getChildren().clear();
            }
            for (var plan : batch.items()) {
                var rows = completed(plan.plan()) ? finished : current;
                rows.getChildren().add(link(plan, names));
            }
            more.setVisible(pages.more());
            if (!pages.more()) {
                if (current.getChildren().isEmpty()) current.getChildren().add(note("暂无未完成计划"));
                if (finished.getChildren().isEmpty()) finished.getChildren().add(note("暂无已完成计划"));
            }
        }, this::failed);
    }

    static boolean completed(Plan plan) {
        return !plan.ordered().isEmpty() && plan.ordered().stream().allMatch(step -> step.state() == StepState.DONE);
    }

    static Location destination(Session session, Plan plan) {
        return EvidenceViews.plan(session, plan.id(), null);
    }

    private Button link(PlanReview review, Map<Ref, Caption> names) {
        var plan = review.plan();
        var targets = plan.ordered().stream().map(step -> names.get(step.spec().base()))
                .map(c -> c == null ? "版本缺失" : c.name() + " V" + c.number()).toList();
        String title = targets.getFirst() + "   " + PlanTab.progress(plan) + "\n" + review.badge();
        var button = row("plans-" + plan.id(), title, completed(plan) ? Icon.CHECK : Icon.PLAN,
                () -> route(destination(session, plan), tab -> {}));
        return Ui.describe(button, String.join("、", targets) + "\n" + review.summary() + "\n" + plan.id());
    }

    @Override public void close() {
        host.tabs().getTabs().removeListener(tabs);
        if (owner != null) owner.editorProperty().removeListener(draft);
        owner = null;
        pages.clear();
        super.close();
    }
}

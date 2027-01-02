package org.panelweft.app;

import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.generation.api.TaskView;
import org.panelweft.ui.*;

/** PLAN owns only focus and an unconfirmed draft. Persisted steps always come from UpdatePlanService. */
final class PlanTab extends EvidenceTab {
    private final UUID id;
    private final EvidenceRead read = reader();
    private final EvidenceRead detail = reader();
    private final EvidenceRead captions = reader();
    private final Button more = flat("加载更多", Icon.DOWN, () -> list(false));
    private final EvidencePages<Plan> pages = new EvidencePages<>(this, more::setDisable);
    private final TableView<Plan> plans = new TableView<>();
    private final TableView<Step> steps = new TableView<>();
    private final Map<UUID, String> times = new HashMap<>();
    private final VBox inspector = new VBox(9);
    private final ThumbnailView thumbnail = new ThumbnailView(host.thumbnails(), Icon.IMAGE.node());
    private final Subscription notices;
    private final Map<UUID, Step> index = new LinkedHashMap<>();
    private final ReadOnlyObjectWrapper<PlanEditor> editor = new ReadOnlyObjectWrapper<>();
    PlanEditor editor() { return editor.get(); }
    ReadOnlyObjectProperty<PlanEditor> editorProperty() { return editor.getReadOnlyProperty(); }
    private Plan plan;
    private UUID focus;
    private boolean visible;
    private long leaving;
    private long routing;

    Location resumeAt() { return EvidenceViews.plan(session, id, focus); }

    PlanTab(ProjectRuntime runtime, FxWorkbench host, Location target) {
        super(runtime, host, target);
        id = target.plan();
        notices = runtime.events().subscribe(Optional.of(session), Set.of(Topic.STEP_CHANGED, Topic.TASK_CHANGED,
                Topic.CURRENT_CHANGED, Topic.VERSION_CREATED, Topic.ASSET_STATE_CHANGED,
                Topic.LINKS_CHANGED, Topic.ISSUES_CHANGED, Topic.ORDER_CHANGED), event -> Platform.runLater(() -> {
            if (visible && alive() && !deliveryBusy()) refresh();
        }));
        heading.setMinWidth(0);
        for (var table : List.of(plans, steps)) {
            table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
            table.getStyleClass().add("evidence-table");
            table.setMinHeight(95);
        }
        if (id == null) setupList();
        else setupSteps();
    }

    EvidenceRead reader() { return new EvidenceRead(session, runtime::session, Platform::runLater); }

    static String progress(Plan plan) {
        return plan.ordered().stream().filter(s -> s.state() == StepState.DONE).count() + " / " + plan.ordered().size();
    }

    static String summary(Plan plan) {
        var groups = plan.ordered().stream().collect(Collectors.groupingBy(Step::state, Collectors.counting()));
        if (groups.getOrDefault(StepState.DONE, 0L) == plan.ordered().size()) return "全部完成";
        return List.of(StepState.READY, StepState.RUNNING, StepState.AWAITING_ACCEPTANCE,
                StepState.BLOCKED, StepState.WAITING).stream().filter(groups::containsKey)
                .map(key -> state(key) + " " + groups.get(key)).collect(Collectors.joining("  ·  "));
    }

    static String work(Work work) {
        return switch (work) {
            case GENERATE -> "重新生成";
            case MANUAL -> "手动修改";
            case REPLACE -> "页面换图";
        };
    }

    static String state(StepState state) {
        return switch (state) {
            case WAITING -> "等待前置";
            case READY -> "可执行";
            case RUNNING -> "执行中";
            case AWAITING_ACCEPTANCE -> "待采纳";
            case BLOCKED -> "受阻";
            case DONE -> "已完成";
        };
    }

    private String targets(Plan item) {
        return item.ordered().stream().map(s -> name(s.spec().base())).collect(Collectors.joining("、"));
    }

    private void setupList() {
        plans.setId("plans");
        plans.getColumns().add(column("更新范围", 320, 96, p -> text(targets(p)), this::targets));
        var date = column("创建时间", 154, 132, (Plan p) -> text(times.getOrDefault(p.id(), "读取中…"), "muted"),
                p -> p.id().toString());
        date.visibleProperty().bind(root.widthProperty().greaterThan(630));
        plans.getColumns().add(date);
        plans.getColumns().add(column("完成", 78, 58, p -> text(progress(p)), PlanTab::progress));
        plans.getColumns().add(column("下一步", 242, 94, p -> text(summary(p), "issue-change"), PlanTab::summary));
        plans.setPlaceholder(text("从影响清单勾选需要更新的成稿，再创建预案", "muted"));
        plans.setOnMouseClicked(e -> { if (e.getClickCount() == 2) openSelected(); });
        plans.setOnKeyPressed(e -> { if (e.getCode() == javafx.scene.input.KeyCode.ENTER) openSelected(); });
    }

    private void openSelected() {
        var selected = plans.getSelectionModel().getSelectedItem();
        if (selected != null) showPlan(selected.id(), null);
    }

    private void showPlan(UUID plan, UUID step) {
        host.open(EvidenceViews.plan(session, plan, step)).thenAccept(result -> {
            if (result.status() != Status.OK) host.notifyUser("无法定位该计划或步骤", Optional.of(result.problem()));
        });
    }

    private void list(boolean reset) {
        if (reset) {
            heading.setText("更新计划");
            var select = flat("选择影响项", Icon.EDIT, () -> open(View.IMPACT, null));
            var show = flat("查看步骤", Icon.ARROW, this::openSelected);
            show.disableProperty().bind(plans.getSelectionModel().selectedItemProperty().isNull());
            compact(600, select, show, more);
            root.setTop(Ui.toolbar(heading, Ui.spacer(), select, more, show, Ui.icon(Icon.REFRESH, "刷新计划", this::refresh)));
            root.setCenter(plans);
            more.setVisible(false);
            more.managedProperty().bind(more.visibleProperty());
        }
        status.setText("正在读取计划…");
        var selected = plans.getSelectionModel().getSelectedItem();
        pages.read(reset, runtime.plans()::list, batch -> batch.stream().flatMap(p -> p.ordered().stream())
                .map(s -> s.spec().base()).collect(Collectors.toSet()), (batch, names) -> {
            if (reset) plans.getItems().clear();
            labels.putAll(names);
            plans.getItems().addAll(batch.items());
            more.setVisible(pages.more());
            for (var item : batch.items()) {
                if (times.containsKey(item.id())) continue;
                runtime.plans().created(query(), item.id()).thenAcceptAsync(at -> {
                    if (!alive()) return;
                    times.put(item.id(), at.status() == Status.OK ? VersionTab.TIME.format(at.value()) : "时间不可用");
                    plans.refresh();
                }, Platform::runLater);
            }
            if (selected != null) plans.getItems().stream().filter(p -> p.id().equals(selected.id()))
                    .findFirst().ifPresent(plans.getSelectionModel()::select);
            if (plans.getSelectionModel().isEmpty()) plans.getSelectionModel().selectFirst();
            status.setText("已加载 " + plans.getItems().size() + " 项计划    ·    仅正式结果计入完成数");
        }, this::failed);
    }

    private void setupSteps() {
        steps.setId("plan-steps");
        steps.getColumns().add(column("目标原稿", 240, 85, s -> asset(s.spec().base()), s -> name(s.spec().base())));
        steps.getColumns().add(column("操作", 126, 78, s -> text(work(s.spec().work())), s -> work(s.spec().work())));
        steps.getColumns().add(column("状态", 132, 86, s -> text(state(s.state()), switch (s.state()) {
            case BLOCKED -> "issue-danger";
            case DONE -> "issue-done";
            case WAITING -> "muted";
            default -> "issue-change";
        }), s -> state(s.state())));
        var result = column("正式结果 / 前置", 260, 110, (Step s) -> text(outcome(s)), this::outcome);
        result.visibleProperty().bind(root.widthProperty().greaterThan(495));
        steps.getColumns().add(result);
        steps.getSelectionModel().selectedItemProperty().addListener((p, before, item) -> inspect(item));
        inspector.setPadding(new Insets(12));
        var scroll = new ScrollPane(inspector);
        scroll.setFitToWidth(true);
        scroll.setMinHeight(125);
        var split = new SplitPane(steps, scroll);
        split.setOrientation(Orientation.VERTICAL);
        split.setDividerPositions(.48);
        root.setCenter(split);
        var back = flat("全部计划", Icon.LEFT, () -> open(View.PLAN, null));
        compact(560, back);
        root.setTop(Ui.toolbar(back, heading, Ui.spacer(), Ui.icon(Icon.REFRESH, "重新核对", this::refresh)));
    }

    private String outcome(Step item) {
        if (item.result() != null) return name(item.result());
        if (item.message() != null) {
            for (var input : item.spec().inputs()) {
                var parent = index.get(input.predecessor());
                if (parent != null && item.message().equals("前置步骤受阻 " + input.predecessor())) {
                    return "前置受阻 · " + name(parent.spec().base());
                }
            }
            return item.message();
        }
        if (item.state() == StepState.AWAITING_ACCEPTANCE) return "请核对后正式采用";
        return item.spec().inputs().stream().map(Requirement::predecessor).filter(Objects::nonNull).distinct()
                .map(index::get).map(s -> name(s.result() == null ? s.spec().base() : s.result()))
                .collect(Collectors.joining("、"));
    }

    @Override void refresh() {
        if (editor() != null) { editor().recheckPreview(); return; }
        if (id == null) { list(true); return; }
        status.setText("正在核对计划…");
        read.start(q -> runtime.plans().get(q, id), item -> {
            Set<Ref> refs = new LinkedHashSet<>();
            for (var step : item.ordered()) {
                refs.add(step.spec().base());
                if (step.result() != null) refs.add(step.result());
                for (var input : step.spec().inputs()) if (input.existing() != null) refs.add(input.existing());
            }
            captions.start(q -> runtime.display().captions(q, refs), names -> {
                labels.putAll(names);
                plan = item;
                index.clear();
                for (var step : plan.ordered()) index.put(step.spec().id(), step);
                heading.setText("已完成 " + progress(plan) + "    ·    " + summary(plan));
                host.title(this, "计划 · " + name(item.ordered().getFirst().spec().base()));
                var chosen = focus == null ? null : index.get(focus);
                if (chosen == null) chosen = plan.ordered().stream().filter(s -> s.state() == StepState.READY)
                        .findFirst().orElse(plan.ordered().getFirst());
                steps.getItems().setAll(plan.ordered());
                steps.getSelectionModel().select(chosen);
                steps.scrollTo(chosen);
                status.setText("计划修订 " + plan.revision() + "    ·    已完成的步骤不会再次执行");
            }, this::failed);
        }, this::failed);
    }

    private Ref resolve(Requirement req) {
        return req.existing() != null ? req.existing() : index.get(req.predecessor()).result();
    }

    private void inspect(Step step) {
        routing++;
        detail.invalidate();
        thumbnail.clear();
        inspector.getChildren().clear();
        if (step == null) return;
        focus = step.spec().id();
        var target = step.result() == null ? step.spec().base() : step.result();
        var history = flat("查看版本", Icon.HISTORY, () -> open(View.HISTORY, target));
        var graph = flat("查看依赖图", Icon.GRAPH, () -> host.graph(target, null, id));
        var change = flat("影响记录", Icon.CLOCK, () -> open(View.IMPACT, step.spec().base()));
        var action = Ui.button(next(step), Icon.ARROW, () -> handoff(step));
        action.getStyleClass().add("primary");
        action.setDisable(step.state() == StepState.WAITING || deferredGeneration(step));
        compact(690, history, graph, change);
        inspector.getChildren().add(line(asset(target), Ui.spacer(), history, graph, change, action));
        if (step.message() != null) {
            var reason = text(outcome(step), step.state() == StepState.BLOCKED ? "issue-danger" : "muted");
            reason.setWrapText(true);
            inspector.getChildren().add(reason);
        }
        var refs = new VBox(6);
        for (var req : step.spec().inputs()) {
            var ref = resolve(req);
            if (req.predecessor() == null) refs.getChildren().add(line(text("沿用", "muted"), assetLink(ref)));
            else {
                var parent = index.get(req.predecessor());
                var jump = flat(name(parent.spec().base()), Icon.UP, () -> steps.getSelectionModel().select(parent));
                refs.getChildren().add(line(text("前置", "muted"), jump, text(state(parent.state())),
                        ref == null ? text("等待正式版本", "muted") : assetLink(ref)));
            }
        }
        var kind = labels.get(target);
        if (kind != null && (kind.kind() == Kind.FRAME || kind.kind() == Kind.PAGE || kind.kind() == Kind.IMAGE)) {
            thumbnail.show(session, target);
            thumbnail.setMaxSize(176, 108);
            inspector.getChildren().add(line(thumbnail, refs));
        } else inspector.getChildren().add(refs);
        if (step.task() != null && step.state() != StepState.DONE) {
            var verify = flat("核对原任务", Icon.REFRESH, () -> reconcile(step));
            inspector.getChildren().add(line(text("第 " + step.attempt() + " 次尝试", "muted"), verify));
        }
    }

    // Installing the ordinary generation provider must not enable new plan dispatches.
    // A bound task still has its original inspection and recovery routes.
    private boolean deferredGeneration(Step step) {
        return host.generationPlans() != null && step.spec().work() == Work.GENERATE
                && step.task() == null && step.state() == StepState.READY;
    }

    private String next(Step step) {
        if (deferredGeneration(step)) return "计划生成暂未开放";
        if (step.state() == StepState.DONE) return "查看正式结果";
        if (step.state() == StepState.WAITING) return "等待前置";
        if (step.task() == null && step.state() == StepState.BLOCKED && step.spec().work() == Work.GENERATE) {
            return "核对原因";
        }
        if (step.task() != null) return step.state() == StepState.AWAITING_ACCEPTANCE ? "查看候选" : "打开原任务";
        return switch (step.spec().work()) {
            case GENERATE -> "前往生成";
            case REPLACE -> switch (step.state()) {
                case READY -> "开始换图";
                case BLOCKED -> "核对中断";
                default -> "核对换图";
            };
            case MANUAL -> step.state() == StepState.BLOCKED ? "核对后重试" : "前往编辑";
        };
    }

    private void handoff(Step step) {
        if (deliveryBusy() || deferredGeneration(step)) return;
        if (step.result() != null) { open(View.HISTORY, step.result()); return; }
        if (step.spec().work() == Work.REPLACE) {
            // Only the page owner persists V5 origin evidence before an existing swap step.
            if (host.generationPlans() != null) route(View.PAGE, step, step.spec().base());
            else replace(step);
            return;
        }
        if (step.task() != null) { route(View.TASK, step, null); return; }
        if (step.spec().work() == Work.GENERATE && step.state() == StepState.BLOCKED) {
            open(View.IMPACT, step.spec().base());
            return;
        }
        if (step.spec().work() == Work.MANUAL) { route(View.EDIT, step, step.spec().base()); return; }
        var seen = plan;
        detail.start(q -> runtime.plans().handoff(q, id, step.spec().id(), seen.revision(), Work.GENERATE, null, null),
                shot -> {
                    if (visible && plan == seen && step.spec().id().equals(focus)) route(View.GENERATE, step, shot);
                }, this::failed);
    }

    private void route(View view, Step step, Ref ref) {
        if (!host.registered(view)) {
            status.setText((view == View.EDIT ? "编辑器" : "生成与候选工作区") + "尚未接入。计划已保留，未发起任务。");
            return;
        }
        var seen = plan;
        long token = ++routing;
        BooleanSupplier current = () -> visible && alive() && routing == token && plan == seen
                && step.spec().id().equals(focus);
        host.open(new Location(view, session, ref == null ? null : ref.asset(), ref, null, null,
                null, null, step.task(), null, id, step.spec().id()), seen.revision(), current).thenAccept(result -> {
            if (current.getAsBoolean() && result.status() != Status.OK) failed(result.problem().code());
        });
    }

    private record Reconfirm(Swap swap, DraftMark mark, Problem check) {}
    private final Map<UUID, Reconfirm> pending = new HashMap<>();

    private void replace(Step step) {
        var seen = plan;
        var key = step.spec().id();
        if (step.state() == StepState.READY) {
            feedback(step, Fact.STARTED, "请核对格位，确认后另存新页");
            return;
        }
        if (step.state() == StepState.BLOCKED) {
            detail.start(q -> runtime.plans().resumeReplacement(q, id, key, seen.revision()), fact ->
                host.confirm("继续原步骤", "已核对本地回执，保存尚未完成。恢复后仍需确认格位，是否继续？")
                        .thenAccept(answer -> {
                            if (answer.status() == Status.OK && answer.value() && visible && alive() && plan == seen
                                    && key.equals(focus) && !deliveryBusy()) {
                                feedback(step, fact, "请重新核对格位");
                            }
                        }), code -> status.setText("请先处理前置或失效原因，核对原操作后再试。" + Feedback.describe(code)));
            return;
        }
        detail.start(q -> runtime.queries().detail(q, step.spec().base()), data -> {
            if (plan != seen || !(data.content() instanceof PageLayout)
                    || data.effective().size() != step.spec().inputs().size()) {
                failed(Code.VERSION_CONFLICT);
                return;
            }
            var changes = new ArrayList<SlotChange>();
            var refs = new LinkedHashSet<Ref>();
            for (int i = 0; i < data.effective().size(); i++) {
                var input = data.effective().get(i);
                var target = resolve(step.spec().inputs().get(i));
                if (target == null) { failed(Code.STATE_CONFLICT); return; }
                if (target.equals(input.input())) continue;
                changes.add(new SlotChange(Position.valueOf(input.position()), input.input(), target));
                refs.add(input.input());
                refs.add(target);
            }
            if (changes.isEmpty()) { status.setText("没有选中格位变化，请在预案中指定要替换的版本。"); return; }
            var swap = new Swap(step.spec().base(), data.linkRevision(), changes, List.of(), null, "按更新计划换图");
            var prior = pending.get(key);
            if (prior != null && !prior.swap().equals(swap)) { failed(Code.VERSION_CONFLICT); return; }
            if (prior != null) refs.addAll(prior.check().matches());
            detail.start(q -> runtime.display().captions(q, refs), names -> {
                if (plan != seen || !visible || !key.equals(focus)) return;
                if (!names.keySet().containsAll(refs)) { failed(Code.VERSION_MISSING); return; }
                labels.putAll(names);
                var lines = new ArrayList<String>();
                if (prior != null) {
                    lines.add("另有同名页面，请核对后再决定是否继续");
                    prior.check().matches().forEach(ref -> lines.add(name(ref) + " · " + ref.asset().value()));
                }
                for (var change : changes) {
                    lines.add(EvidenceViews.position(change.position().name()) + "    "
                            + name(change.original()) + " → " + name(change.replacement()));
                }
                host.confirm("另存新页，保留原页", String.join("\n", lines) + "\n仅替换以上格位，确认继续？")
                        .thenAccept(answer -> {
                    if (answer.status() != Status.OK || !answer.value() || !visible || !alive() || plan != seen
                            || !key.equals(focus) || deliveryBusy()) return;
                    var mark = prior == null ? new DraftMark(new DraftId(UUID.randomUUID()), 0) : prior.mark();
                    var evidence = prior == null ? null : prior.check().evidence();
                    commit(Action.REPLACE_SLOTS, w -> runtime.commands().replaceSlots(
                            new Write(session, w.id(), evidence, mark, key), swap), result -> {
                        if (result.status() == Status.CHECK && result.problem().code() == Code.DUPLICATE_NAME) {
                            pending.put(key, new Reconfirm(swap, mark, result.problem()));
                            status.setText("存在同名页面，请再次点击核对换图并核对匹配项。");
                        } else {
                            pending.remove(key);
                            applied(result);
                        }
                    });
                });
            }, this::failed);
        }, this::failed);
    }

    private void reconcile(Step step) {
        var service = runtime.generation().orElse(null);
        if (service == null) { status.setText("生成服务尚未接入，保留原任务，请勿重复生成。"); return; }
        var seen = plan;
        detail.start(q -> runtime.plans().handoff(q, id, step.spec().id(), seen.revision(), Work.GENERATE,
                step.task(), step.attempt()), shot -> {
            if (!visible || plan != seen || !step.spec().id().equals(focus)) return;
            detail.start(q -> service.reconcile(session, step.task(), step.attempt()),
                    task -> reconciled(seen, step, shot, task), this::failed);
        }, this::failed);
    }

    private void reconciled(Plan seen, Step step, Ref shot, TaskView task) {
        if (plan != seen || !step.spec().id().equals(focus) || !step.task().equals(task.task())
                || !shot.equals(task.shot()) || step.attempt() != task.attempt()) {
            failed(Code.STATE_CONFLICT);
            return;
        }
        var workflow = host.generationPlans();
        if (workflow != null) {
            var recovery = switch (task.state()) {
                case SUCCEEDED -> task.available() > 0 ? workflow.ready(task.task()) : null;
                case FAILED, CANCELLED -> workflow.reconcileFailed(task.task());
                default -> null;
            };
            if (recovery != null) {
                // B owns the durable original FEEDBACK identity. A lost reply is not a new fact.
                recovery.whenCompleteAsync((answer, error) -> {
                    if (!visible || !alive() || plan != seen || !step.spec().id().equals(focus)) return;
                    if (error != null || answer == null) failed(Code.PERSISTENCE_ERROR);
                    else if (answer.status() != Status.OK) status.setText(answer.problem().message());
                    else refresh();
                }, Platform::runLater);
                return;
            }
        }
        switch (task.state()) {
            case SUCCEEDED -> {
                if (step.state() == StepState.AWAITING_ACCEPTANCE) status.setText("候选已就绪，请在原任务中核实后采纳。");
                else if (task.available() > 0) feedback(step, Fact.READY_TO_ACCEPT, "候选已就绪，请核对后采纳");
                else status.setText("任务已返回，仍需核实候选原件。");
            }
            case FAILED -> feedback(step, Fact.FAILED, "原任务已确认失败");
            case CANCELLED -> feedback(step, Fact.CANCELLED, "原任务已取消");
            case UNCERTAIN, RUNNING, QUEUED, CANCELLING -> {
                var call = task.state() == org.panelweft.generation.api.TaskState.UNCERTAIN
                        ? runtime.plans().uncertain(session, id, focus, task.task(), task.attempt(), seen.revision())
                        : runtime.plans().resumeTracking(session, id, focus, task.task(), task.attempt(), seen.revision());
                call.thenAcceptAsync(answer -> {
                    if (visible && alive() && plan == seen && step.spec().id().equals(focus)) {
                        if (answer.status() == Status.OK) refresh();
                        else failed(answer.problem().code());
                    }
                }, Platform::runLater);
            }
        }
    }

    private void feedback(Step step, Fact fact, String reason) {
        var item = new org.panelweft.api.Feedback(id, step.spec().id(), plan.revision(), fact,
                step.task(), step.attempt(), null, reason);
        commit(Action.FEEDBACK, w -> runtime.plans().feedback(new Write(session, w.id(), null, null,
                step.spec().id()), item), this::applied);
    }

    private void applied(Result<Receipt> answer) {
        if (answer.status() == Status.OK) refresh();
        else failed(answer.problem().code());
    }

    void choose(List<Issue> scope) {
        if (dirty()) { status.setText("已有未确认的预案，请继续修改或先取消原预案。"); return; }
        pages.clear();
        editor.set(new PlanEditor(this, scope));
        editor().start();
        host.updateDirty();
    }

    void created(UUID newId) {
        clearEditor();
        list(true);
        showPlan(newId, null);
    }

    private void clearEditor() {
        if (editor() != null) editor().close();
        editor.set(null);
        host.updateDirty();
    }

    void cancel() {
        var prior = editor();
        host.confirm("取消预案", "放弃本次范围与前置选择？已保存的计划不受影响。").thenAccept(answer -> {
            if (alive() && answer.status() == Status.OK && answer.value() && editor() == prior && !deliveryBusy()) {
                clearEditor();
                list(true);
            }
        });
    }

    void back() {
        var prior = editor();
        host.confirm("修改更新范围", "返回清单后将保留勾选项。再次进入预案时需重新选择前置和处理方式。")
                .thenAccept(answer -> {
                    if (alive() && answer.status() == Status.OK && answer.value() && editor() == prior && !deliveryBusy()) {
                        clearEditor();
                        list(true);
                        open(View.IMPACT, null);
                    }
                });
    }

    private void failed(Code code) {
        status.setText(switch (code) {
            case STATE_CONFLICT, STALE_QUERY -> "请刷新计划，核对步骤、原任务和输入版本后再继续。";
            default -> Feedback.describe(code);
        });
    }
    @Override public boolean dirty() { return super.dirty() || editor() != null; }
    @Override public CompletionStage<Result<Leave>> requestLeave() {
        if (deliveryBusy() || editor() == null) return super.requestLeave();
        leaving = editor().revision();
        return FxWorkbench.success(Leave.DISCARD);
    }
    @Override public CompletionStage<Result<Unit>> discardConfirmed() {
        if (deliveryBusy() || editor() == null || leaving != editor().revision()) {
            return FxWorkbench.failure(Code.STATE_CONFLICT, "请重新核对预案");
        }
        clearEditor();
        return super.discardConfirmed();
    }
    @Override public void activate(Location target) {
        visible = true;
        if (target.step() != null) focus = target.step();
        super.activate(target);
    }
    @Override public void deactivate() {
        routing++;
        visible = false;
        detail.invalidate();
        thumbnail.clear();
    }
    @Override public void close() {
        notices.close();
        pages.clear();
        read.invalidate();
        detail.invalidate();
        captions.invalidate();
        if (editor() != null) editor().close();
        thumbnail.close();
        super.close();
    }
}

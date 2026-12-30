package org.panelweft.app;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceTab.*;

/** The selection stays in this tab. Only a successful service preview can enable confirmation. */
final class PlanEditor {
    private final PlanTab owner;
    private final LinkedHashMap<Ref, List<Issue>> scopes = new LinkedHashMap<>();
    private final LinkedHashMap<UUID, StepSpec> choices = new LinkedHashMap<>();
    private final Map<Ref, Detail> bases = new HashMap<>();
    private final Map<AssetId, Ref> current = new HashMap<>();
    private final TableView<StepSpec> rows = new TableView<>();
    private final VBox options = new VBox(9);
    private final Label result = text("", "issue-danger");
    private final Button confirm = Ui.button("确认创建", Icon.CHECK, this::create);
    private final Button preview = Ui.button("预览顺序", Icon.PLAY, this::preview);
    private final Label title = text("更新范围", "tool-title");
    private final BorderPane body = new BorderPane();
    private final EvidenceRead reading;
    private PlanDraft draft;
    private long revision;
    private boolean loading = true;

    PlanEditor(PlanTab owner, List<Issue> issues) {
        this.owner = owner;
        this.reading = owner.reader();
        for (var issue : issues) scopes.computeIfAbsent(issue.output(), k -> new ArrayList<>()).add(issue);
        rows.setId("plan-preview");
        rows.setPlaceholder(text("正在复核所选问题…", "muted"));
        rows.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        rows.getColumns().add(column("顺序", 60, 44, s -> text(draft == null ? "—"
                : Integer.toString(rows.getItems().indexOf(s) + 1)), s -> "确认前预览顺序"));
        rows.getColumns().add(column("目标原稿", 224, 104, s -> owner.asset(s.base()), s -> owner.name(s.base())));
        rows.getColumns().add(column("操作", 106, 78, s -> text(PlanTab.work(s.work())), s -> PlanTab.work(s.work())));
        rows.getColumns().add(column("等待正式成果", 220, 100, s -> text(waiting(s), "issue-change"), this::waiting));
        var inputs = column("使用已有版本", 250, 110, (StepSpec s) -> text(existing(s)), this::existing);
        inputs.visibleProperty().bind(body.widthProperty().greaterThan(640));
        rows.getColumns().add(inputs);
        rows.getSelectionModel().selectedItemProperty().addListener((p, old, item) -> show(item));
        rows.setMinHeight(96);
        rows.getStyleClass().add("evidence-table");
        options.setPadding(new Insets(12));
        var scroll = new ScrollPane(options);
        scroll.setFitToWidth(true);
        scroll.setMinHeight(114);
        var split = new SplitPane(rows, scroll);
        split.setOrientation(Orientation.VERTICAL);
        split.setDividerPositions(.46);
        body.setCenter(split);
        confirm.setDisable(true);
        confirm.getStyleClass().add("primary");
        preview.setDisable(true);
        var back = flat("修改范围", Icon.LEFT, owner::back);
        var reset = flat("取消预案", Icon.CLOSE, owner::cancel);
        owner.compact(640, back, reset);
        owner.compact(450, confirm, preview);
        result.setWrapText(true);
        result.visibleProperty().bind(result.textProperty().isNotEmpty());
        result.managedProperty().bind(result.visibleProperty());
        body.setTop(new VBox(Ui.toolbar(title, Ui.spacer(), back, reset, preview, confirm), result));
        body.disableProperty().bind(owner.deliveryBusyProperty());
    }

    long revision() { return revision; }
    void close() { reading.invalidate(); }
    boolean active() { return owner.alive() && owner.root.getCenter() == body; }

    void start() {
        owner.root.setTop(null);
        owner.root.setCenter(body);
        owner.status.setText("正在核对实际引用、当前版和问题修订…");
        // The worker reads original positions, never assumes that the displayed current version was used.
        reading.start(q -> CompletableFuture.supplyAsync(() -> resolve(q)), snapshot -> {
            bases.putAll(snapshot.details());
            current.putAll(snapshot.current());
            owner.labels.putAll(snapshot.labels());
            for (var entry : scopes.entrySet()) {
                var base = entry.getKey();
                var data = bases.get(base);
                var work = data.kind() == Kind.PAGE ? Work.REPLACE : Work.MANUAL;
                if (data.kind() == Kind.FRAME && entry.getValue().stream().anyMatch(i ->
                        !i.history().isEmpty() && i.history().getLast().choice() == Choice.GENERATE)) work = Work.GENERATE;
                var step = new StepSpec(UUID.randomUUID(), base, work,
                        entry.getValue().stream().map(Issue::id).toList(),
                        data.effective().stream().map(link -> new Requirement(link.input(), null)).toList());
                choices.put(step.id(), step);
            }
            loading = false;
            preview.setDisable(false);
            render(null);
        }, code -> {
            loading = false;
            rows.setPlaceholder(text("无法继续，请返回清单重新选择", "issue-danger"));
            result.setText("所选依据已变化或无法读取。" + Feedback.describe(code));
            owner.status.setText("修改范围后重新建立预案");
        });
    }

    private record Snapshot(Map<Ref, Detail> details, Map<AssetId, Ref> current,
                            Map<Ref, org.panelweft.core.AssetOperations.Caption> labels) {}

    private Result<Snapshot> resolve(Query query) {
        var runtime = owner.runtime;
        var details = new HashMap<Ref, Detail>();
        var actual = new HashMap<AssetId, Ref>();
        var refs = new HashSet<Ref>();
        for (var entry : scopes.entrySet()) {
            if (!runtime.session().equals(Optional.of(query.session()))) return Feedback.failed(Code.SESSION_INVALID);
            var ref = entry.getKey();
            var selection = runtime.dependencies().impacts(new Window(query, 0, 40, null), ref).toCompletableFuture().join();
            if (selection.status() != Status.OK) return Feedback.failed(selection.problem().code());
            var causes = selection.value().items().stream().flatMap(i -> i.causes().stream()).toList();
            if (!causes.containsAll(entry.getValue())) return Feedback.failed(Code.STALE_QUERY);
            var read = runtime.queries().detail(query, ref).toCompletableFuture().join();
            if (read.status() != Status.OK) return Feedback.failed(read.problem().code());
            if (!read.value().info().current().equals(ref)) return Feedback.failed(Code.VERSION_CONFLICT);
            details.put(ref, read.value());
            refs.add(ref);
            for (var i : entry.getValue()) {
                refs.add(i.actual());
                if (i.target() != null) refs.add(i.target());
            }
            for (var link : read.value().effective()) {
                var id = link.input().asset();
                refs.add(link.input());
                if (actual.containsKey(id)) continue;
                var summary = runtime.queries().summary(query, id).toCompletableFuture().join();
                if (summary.status() != Status.OK) return Feedback.failed(summary.problem().code());
                actual.put(id, summary.value().current());
                refs.add(summary.value().current());
            }
        }
        var names = runtime.display().captions(query, refs).toCompletableFuture().join();
        return names.status() == Status.OK ? new Result<>(Status.OK, new Snapshot(details, actual, names.value()), null)
                : Feedback.failed(names.problem().code());
    }

    private String existing(StepSpec step) {
        return step.inputs().stream().map(Requirement::existing).filter(Objects::nonNull)
                .map(owner::name).collect(Collectors.joining("、"));
    }

    private String target(UUID id) {
        var step = choices.get(id);
        return step == null ? "未选前置 " + id.toString().substring(0, 6) : owner.name(step.base());
    }

    private String waiting(StepSpec step) {
        var values = step.inputs().stream().map(Requirement::predecessor).filter(Objects::nonNull)
                .distinct().map(this::target).toList();
        return values.isEmpty() ? "无需等待" : String.join("、", values);
    }

    private void render(UUID focus) {
        var order = draft == null ? List.copyOf(choices.values()) : draft.selected();
        title.setText((draft == null ? "更新预案" : "已排序") + "  ·  " + order.size() + " 步");
        rows.getItems().setAll(order);
        rows.getSelectionModel().select(focus == null ? order.getFirst() : choices.get(focus));
        rows.refresh();
        confirm.setDisable(draft == null);
        owner.status.setText(draft == null ? "按实际位置指定输入。预览不会提交生成任务。"
                : "请核对顺序和引用版本。创建后仍需逐步确认正式写入。");
    }

    private void change(StepSpec next) {
        if (loading) return;
        reading.invalidate();
        revision++;
        choices.put(next.id(), next);
        draft = null;
        result.setText("");
        render(next.id());
    }

    private void show(StepSpec step) {
        options.getChildren().clear();
        if (step == null) return;
        var data = bases.get(step.base());
        var work = new ComboBox<String>();
        work.setAccessibleText("处理方式");
        work.getItems().add(PlanTab.work(data.kind() == Kind.PAGE ? Work.REPLACE : Work.MANUAL));
        if (data.kind() == Kind.FRAME) work.getItems().add(PlanTab.work(Work.GENERATE));
        work.setValue(PlanTab.work(step.work()));
        work.setDisable(work.getItems().size() == 1);
        work.valueProperty().addListener((p, oldValue, value) -> change(new StepSpec(step.id(), step.base(),
                PlanTab.work(Work.GENERATE).equals(value) ? Work.GENERATE : Work.MANUAL, step.issues(), step.inputs())));
        options.getChildren().add(line(owner.asset(step.base()), Ui.spacer(), work));
        for (var issue : scopes.get(step.base())) {
            var reason = text(ImpactTab.kind(issue.kind()) + "    " + owner.name(issue.actual())
                    + (issue.target() == null ? "" : "  →  " + owner.name(issue.target()))
                    + "    ·    " + issue.positions().stream().map(EvidenceViews::position).collect(Collectors.joining("、")), "muted");
            reason.setWrapText(true);
            reason.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(reason, Priority.ALWAYS);
            var graph = Ui.icon(Icon.GRAPH, "查看影响路径 · " + reason.getText(),
                    () -> owner.host.graph(issue.output(), issue));
            graph.setMinWidth(Region.USE_PREF_SIZE);
            graph.setId("plan-path-" + issue.id());
            options.getChildren().add(line(graph, reason));
        }
        options.getChildren().add(new Separator());
        for (int i = 0; i < data.effective().size(); i++) {
            var link = data.effective().get(i);
            var old = link.input();
            var latest = current.get(old.asset());
            var menu = new LinkedHashMap<Requirement, String>();
            menu.put(new Requirement(old, null), "沿用  " + owner.name(old));
            if (!old.equals(latest)) menu.put(new Requirement(latest, null), "改用当前  " + owner.name(latest));
            for (var item : choices.values()) {
                if (item.base().asset().equals(old.asset())) menu.put(new Requirement(null, item.id()),
                        "等待  " + owner.name(item.base()) + " 的新稿");
            }
            var pick = new ComboBox<String>();
            pick.getItems().setAll(menu.values());
            pick.setAccessibleText("前置 " + link.position());
            pick.setMaxWidth(Double.MAX_VALUE);
            pick.setMinWidth(100);
            HBox.setHgrow(pick, Priority.ALWAYS);
            pick.setValue(menu.get(step.inputs().get(i)));
            int index = i;
            pick.valueProperty().addListener((p, oldValue, value) -> {
                var updated = new ArrayList<>(step.inputs());
                updated.set(index, List.copyOf(menu.keySet()).get(pick.getItems().indexOf(value)));
                change(new StepSpec(step.id(), step.base(), step.work(), step.issues(), updated));
            });
            var caption = text(EvidenceViews.position(link.position()) + "    " + owner.name(old)
                    + (old.equals(latest) ? "" : "  ·  当前 V" + owner.labels.get(latest).number()));
            caption.setPrefWidth(285);
            caption.setTooltip(new Tooltip(caption.getText()));
            options.getChildren().add(line(caption, pick));
        }
    }

    // Returning from the graph must not rebuild choices or silently issue a new preview.
    void recheckPreview() {
        var seen = draft;
        if (seen == null || owner.deliveryBusy()) return;
        confirm.setDisable(true);
        reading.start(q -> owner.runtime.dependencies().impacts(new Window(q, 0, 1, null),
                seen.selected().getFirst().base()), batch -> {
            if (!active() || draft != seen) return;
            if (batch.revision() == seen.revision()) confirm.setDisable(false);
            else dropPreview(Code.STALE_QUERY);
        }, code -> { if (active() && draft == seen) dropPreview(code); });
    }

    private void dropPreview(Code code) {
        draft = null;
        var selected = rows.getSelectionModel().getSelectedItem();
        render(selected == null ? null : selected.id());
        result.setText("预览依据已变化或无法核实，请重新预览。" + Feedback.describe(code));
    }

    private void preview() { preview(List.copyOf(choices.values())); }

    void preview(List<StepSpec> selection) {
        draft = null;
        confirm.setDisable(true);
        result.setText("");
        owner.status.setText("正在核实顺序…");
        long token = ++revision;
        owner.runtime.plans().preview(owner.query(), selection).whenCompleteAsync((answer, error) -> {
            if (!active() || token != revision) return;
            if (error != null) { result.setText("读取失败，请重新预览"); return; }
            if (answer.status() != Status.OK) { reject(answer.problem()); return; }
            // The user may have left the form open across another review or reference correction.
            // Only enable confirmation when what was displayed still matches the issued draft.
            reading.start(q -> CompletableFuture.supplyAsync(() -> resolve(q)), live -> {
                if (!active() || token != revision) return;
                if (!bases.equals(live.details()) || !current.equals(live.current())) {
                    stale(Code.STALE_QUERY);
                    return;
                }
                draft = answer.value();
                render(null);
            }, code -> { if (active() && token == revision) stale(code); });
        }, Platform::runLater);
    }

    private void stale(Code code) {
        result.setText("请返回清单重新核对问题和引用。" + Feedback.describe(code));
        owner.status.setText("尚未创建计划，原有范围未扩充");
    }

    void reject(Problem problem) {
        var cycle = problem.waiting();
        if (!cycle.isEmpty()) {
            result.setText("步骤互相等待    " + cycle.stream().map(this::target).collect(Collectors.joining(" → "))
                    + "。请将其中一处改用已有版本。");
            rows.getSelectionModel().select(choices.get(cycle.getFirst()));
        } else {
            var found = choices.keySet().stream().filter(id -> Objects.toString(problem.location(), "")
                    .startsWith(id.toString())).findFirst();
            found.ifPresent(id -> rows.getSelectionModel().select(choices.get(id)));
            String tip = Feedback.describe(problem.code());
            if (problem.code() == Code.INVALID_ARGUMENT) {
                tip = Objects.toString(problem.location(), "").endsWith("/slots")
                        ? "请至少选择一格改用其他版本或等待新稿。没有新版时，请补选需要改稿的画格。"
                        : "请核对操作、前置、输入和原件状态，补选目标或改用已有版本。";
            }
            result.setText(found.map(id -> target(id) + "    ").orElse("") + tip);
        }
        owner.status.setText("尚未创建计划，请修改后重新预览");
    }

    private void create() {
        var frozen = draft;
        if (frozen == null) return;
        owner.commit(Action.CREATE_PLAN, write -> owner.runtime.plans().create(write, frozen), answer -> {
            if (answer.status() == Status.OK) owner.created(answer.value().objects().getFirst());
            else {
                draft = null;
                confirm.setDisable(true);
                reject(answer.problem());
            }
        });
    }
}

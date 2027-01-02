package org.panelweft.generation.workspace;

import java.util.List;
import java.util.concurrent.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.generation.candidate.CandidateAdoption.*;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.ui.*;

final class CandidateTab extends StudioTab {
    private final TextField name = new TextField();
    private final TextField note = new TextField();
    private final VBox evidence = new VBox(6);
    private final Button reload = Ui.button("重新核对", Icon.REFRESH, this::load);
    private boolean edited;
    private boolean active;
    private int read;
    private int refresh;
    private final Runnable unsubscribe;
    private final Runnable releaseSources;
    private final Label basis = wrap("");
    private boolean planReady;
    private int basisRead;
    private Review review;
    private Delivery check;

    CandidateTab(GenerationWorkspace studio, Location at) {
        super(studio, at);
        unsubscribe = studio.listen(this::refreshReview);
        releaseSources = studio.onSources(this::refreshReview);
        basis.setId("candidate-plan-basis");
        name.setId("candidate-name");
        name.setPromptText("正式画格名称");
        note.setPromptText("变更说明（选填）");
        name.textProperty().addListener((o, old, text) -> edit());
        note.textProperty().addListener((o, old, text) -> edit());
        if (at.candidate() == null) message.setText("请先选择生成任务中的候选");
        else load();
    }

    private void edit() {
        edited = true;
        if (check != null) {
            check = null;
            controls();
            message.setText("采用内容已修改，需要重新核对");
        }
    }

    private void load() {
        int version = ++read;
        review = null;
        check = null;
        actions.getItems().setAll(reload);
        message.setText("核对候选修订、原图和来源…");
        show(studio.adoption.review(at.candidate()), () -> read == version, current -> {
            if (!matches(current)) {
                message.setText("候选与指定任务或计划不匹配");
                return;
            }
            review = current;
            render();
            if (review.row().retainedAt() != null) studio.received(review.row()).thenAcceptAsync(ack -> {
                if (!closed && read == version && !ack)
                    studio.host.notifyUser("候选登记回执尚未核实，请到待核对操作查看", java.util.Optional.empty());
            }, studio::runLater);
        });
    }

    private boolean matches(Review current) {
        return at.candidate().equals(current.row().candidateId()) && at.task().equals(current.row().taskId())
                && (at.plan() == null || at.plan().equals(current.plan())
                        && java.util.Objects.equals(at.step(), current.step()));
    }

    // Reopening from the inbox may target an already visible candidate whose ADOPT reply
    // was lost. Only rebind a changed owner or state. Keep edits and any untouched CHECK.
    private void refreshReview() {
        if (closed || busy || !active || review == null) return;
        int token = ++refresh;
        var before = review;
        show(studio.adoption.review(at.candidate()), () -> token == refresh && active && !busy && before == review,
                current -> {
                    if (!matches(current)) return;
                    if (before.equals(current)) {
                        inspectPlan();
                        return;
                    }
                    check = null;
                    review = current;
                    render();
                });
    }

    @Override public void activate(Location target) {
        super.activate(target);
        active = true;
        refreshReview();
    }

    @Override public void deactivate() { active = false; }

    @Override void busy(boolean value) {
        if (value) refresh++;
        super.busy(value);
    }

    @Override public void close() {
        unsubscribe.run();
        releaseSources.run();
        super.close();
    }

    private void render() {
        var row = review.row();
        var source = review.view().source();
        var pictures = new HBox(12);
        if (source.originalFrame() != null)
            pictures.getChildren().add(new Picture(this, "重绘原稿").from(source.originalFrame()));
        pictures.getChildren().add(new Picture(this, "候选 · " + state(row)).load(review.view().image()));
        pictures.getChildren().forEach(child -> {
            HBox.setHgrow(child, Priority.ALWAYS);
            ((Region) child).setPrefWidth(300);
        });
        body.getChildren().setAll(wrap(service(source.endpoint()) + "    " + date(row.createdAt())),
                pictures, evidence, more("生成来源与实际提示词", new VBox(8,
                        wrap(output(source.sent()) + " · 无参考图片外发"), read(source.prompt(), 5),
                        read(source.inputs().stream().map(link -> inputPosition(link.use(), link.position())
                                + (link.note() == null ? "" : " · " + link.note()))
                                .collect(java.util.stream.Collectors.joining("\n")), 3),
                        read("任务 " + at.task().value() + "\n候选 " + at.candidate().value()
                                + "\n尝试 " + source.attempt() + " · 修订 " + row.revision(), 3))));
        compare(review.comparisons());
        if (review.plan() != null) {
            planHeader(review.plan(), review.step(), "任务 " + shortId(at.task().value()));
            body.getChildren().add(2, basis);
            planReady = false;
            inspectPlan();
        }
        if (row.state() == CandidateRecord.State.AVAILABLE) {
            if (!edited) {
                var target = review.comparisons().stream().filter(Comparison::target).findFirst();
                name.setText(target.map(item -> item.name().replaceFirst("^目标画格 · ", "")).orElse("新画格"));
                edited = false;
            }
            body.getChildren().addAll(Ui.label(source.originalFrame() == null ? "新建正式画格" : "追加画格版本", "section"),
                    name, note);
        } else edited = false;
        message.setText(review.blocked() == null ? "请核对实际用版。采用会保留历史引用" : review.blocked());
        controls();
    }

    private void inspectPlan() {
        if (review.plan() == null) return;
        int ticket = ++basisRead;
        if (review.pending() != null || review.row().state() != CandidateRecord.State.AVAILABLE) {
            basis.setManaged(false);
            basis.setVisible(false);
            return;
        }
        var selected = review;
        basis.setVisible(true);
        basis.setManaged(true);
        if (basis.getText().isBlank()) basis.setText("核对原输入和步骤…");
        studio.plans.inspectCandidate(at.task(), at.candidate()).whenCompleteAsync((reply, error) -> {
            if (closed || ticket != basisRead || selected != review || busy) return;
            planReady = error == null && reply != null && reply.status() == Status.OK
                    && selected.plan().equals(reply.value().plan().id())
                    && selected.step().equals(reply.value().step().spec().id());
            if (!planReady) {
                basis.setText(reply == null || reply.problem() == null
                        ? "无法核实计划，请返回原步骤重读" : reply.problem().message());
            } else {
                var context = reply.value();
                var origins = new java.util.ArrayList<String>();
                for (int i = 0; i < context.inputs().size(); i++) {
                    var input = context.inputs().get(i);
                    var prior = context.target().effective().get(i);
                    var predecessor = context.step().spec().inputs().get(i).predecessor();
                    var origin = predecessor != null ? "前置成果 " + shortId(predecessor)
                            : prior.input().equals(input.input()) ? "沿用" : "更新";
                    origins.add(inputPosition(input.use(), input.position()) + " · " + origin);
                }
                var pending = context.step().state() != StepState.AWAITING_ACCEPTANCE;
                basis.setText((pending ? "原候选已生成，计划状态尚未同步。确认采用时将先核对并尝试恢复，不会重新调用模型。\n" : "")
                        + String.join("　", origins));
            }
            controls();
        }, studio::runLater);
    }

    /** Core preparation allocates a resource id before the RETAIN transaction has committed. */
    static boolean registered(CandidateRecord row) {
        return row != null && row.resourceId() != null && switch (row.state()) {
            case AVAILABLE, REJECTED, ADOPTED -> true;
            default -> false;
        };
    }

    static String state(CandidateRecord row) {
        return switch (row.state()) {
            case AVAILABLE -> "待采用";
            case REJECTED -> "不采用";
            case ADOPTED -> "已采用";
            case RETAIN_PENDING -> "登记待核对";
            case UNREADABLE, RETAIN_FAILED -> "登记失败";
            case CLEANED -> "已清理";
            default -> "待交付";
        };
    }

    private void compare(List<Comparison> rows) {
        var grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(6);
        grid.addRow(0, Ui.label("对象", "section"), Ui.label("生成时", "section"),
                Ui.label("当前", "section"), Ui.label("核对结果", "section"));
        int index = 0;
        for (var item : rows) {
            var link = go(item.name(), Icon.HISTORY, studio.at(View.HISTORY, item.original()));
            link.setWrapText(true);
            link.setMinWidth(0);
            link.getStyleClass().add("flat");
            link.setTooltip(new Tooltip(item.name()));
            grid.addRow(++index, link, new Label(item.before()), new Label(item.now()), wrap(item.state()));
        }
        evidence.getChildren().setAll(grid);
    }

    private void saved(Ref ref) {
        actions.getItems().setAll(go("打开正式画格", Icon.IMAGE, studio.at(View.FRAME, ref)),
                go("历史", Icon.HISTORY, studio.at(View.HISTORY, ref)),
                go("依赖", Icon.GRAPH, studio.at(View.TRACE, ref)));
        actions.getItems().getFirst().setId("candidate-open");
    }

    private void controls() {
        actions.getItems().clear();
        if (review.pending() != null) {
            actions.getItems().add(Ui.button("核对原操作", Icon.REVIEW,
                    () -> deliver(studio.adoption.reconcile(review))));
        } else if (review.adopted() != null) {
            saved(review.adopted());
        } else if (review.row().state() == CandidateRecord.State.AVAILABLE) {
            var accept = Ui.button(check == null ? "采用候选" : "确认差异并采用", Icon.CHECK, this::adopt);
            accept.setId("candidate-adopt");
            accept.getStyleClass().add("primary");
            accept.setDisable(review.blocked() != null || review.step() != null && !planReady);
            actions.getItems().addAll(accept, Ui.button("不采用", Icon.CLOSE, () ->
                    confirm("标记不采用", review.step() == null ? "保留原图与生成记录，此候选将不能再采用。" :
                            "这是本步骤唯一候选。标记后保留原图和记录，后续页面继续等待。需要重绘时请从变更清单重新规划。", this::reject)));
        } else if (review.plan() != null && review.row().state() == CandidateRecord.State.REJECTED) {
            var replan = go("重新规划", Icon.PLAN, studio.at(View.IMPACT, review.view().source().originalFrame()));
            replan.setId("candidate-replan");
            actions.getItems().add(replan);
            message.setText("唯一候选已拒绝，不能继续采用。原计划和历史已保留。如需重绘，请从影响清单重新规划。");
        }
        actions.getItems().addAll(reload, go("所属任务", Icon.CLOCK, studio.task(at.task(), null)));
    }

    private void reject() {
        busy(true);
        studio.reject(review).whenCompleteAsync((result, error) -> {
            if (closed) return;
            busy(false);
            if (error != null || result == null) message.setText("状态待核对，请重新读取");
            else if (result.status() != Status.OK) message.setText(result.problem().message());
            else { studio.jobs.reload(at.task()); studio.refresh(); load(); }
        }, studio::runLater);
    }

    private void adopt() {
        var original = review.view().source().originalFrame();
        String title = original == null ? "新建正式画格" : "追加正式版本";
        if (name.getText().isBlank()) { message.setText("请填写画格名称"); name.requestFocus(); return; }
        var previous = check;
        var selected = review;
        var target = name.getText().strip();
        var changes = note.getText();
        var sync = selected.step() == null ? "" : "\n将先核对原候选和计划，必要时恢复就绪反馈，不会重新调用模型。";
        confirm(title, target + "\n" + changes + sync + (previous == null ? "" :
                "\n已核实上方差异，继续使用生成时的实际输入版本。") + "\n确认采用并写入？", () -> {
            if (previous != check || selected != review || !target.equals(name.getText().strip())
                    || !changes.equals(note.getText())) return;
            Runnable submit = () -> deliver(previous == null ? studio.adoption.adopt(selected, target, changes)
                    : studio.adoption.reconfirm(previous));
            if (review.step() == null) submit.run();
            else {
                busy(true);
                studio.plans.restoreReady(at.task(), at.candidate()).whenCompleteAsync((reply, error) -> {
                    if (closed) return;
                    busy(false);
                    if (error != null || reply == null) message.setText("无法核实计划步骤，请核对原任务");
                    else if (reply.status() != Status.OK) message.setText(reply.problem().message());
                    else submit.run();
                }, studio::runLater);
            }
        });
    }

    private void deliver(CompletionStage<Delivery> call) {
        busy(true);
        message.setText("正在核对正式写入…");
        call.whenCompleteAsync((delivery, error) -> {
            if (closed) return;
            check = null;
            if (error != null || delivery == null || delivery.outcome().status() == Status.UNKNOWN) {
                pending();
                return;
            }
            var outcome = delivery.outcome();
            if (outcome.status() == Status.OK) {
                edited = false;
                var version = outcome.value().versions().getFirst();
                saved(version.saved());
                message.setText("已采用 · 正式画格 V" + version.versionNumber());
                name.setEditable(false);
                note.setEditable(false);
            } else {
                message.setText(outcome.problem().message());
                if (!delivery.comparisons().isEmpty()) compare(delivery.comparisons());
                evidence.requestFocus();
            }
            CompletionStage<Boolean> acknowledgement;
            if (review.step() != null && delivery.key() != null && outcome.status() == Status.FAILED) {
                acknowledgement = studio.plans.failed(at.task(), delivery.key()).thenCompose(feedback ->
                        feedback.status() == Status.OK ? studio.adoption.acknowledge(delivery)
                                : CompletableFuture.completedFuture(false));
            } else acknowledgement = studio.adoption.acknowledge(delivery);
            acknowledgement.whenCompleteAsync((done, failure) -> {
                if (closed) return;
                if (failure != null || !Boolean.TRUE.equals(done)) { pending(); return; }
                busy(false);
                studio.jobs.reload(at.task());
                studio.refresh();
                if (review.pending() != null) { load(); return; }
                if (delivery.canReconfirm()) {
                    check = delivery;
                    controls();
                    body.applyCss();
                    body.layout();
                    scroll.setVvalue(1);
                } else if (outcome.status() == Status.OK) load();
                else actions.getItems().setAll(reload);
            }, studio::runLater);
        }, studio::runLater);
    }

    private void pending() {
        busy(false);
        if (review.pending() != null) controls();
        else {
            actions.getItems().setAll(reload);
            refreshReview();
        }
        message.setText("结果或交付待核对，请重新核对原操作，勿再次生成");
    }

    @Override public boolean dirty() { return edited; }
    @Override public CompletionStage<Result<Unit>> discardConfirmed() {
        edited = false;
        return super.discardConfirmed();
    }
}

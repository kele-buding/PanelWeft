package org.panelweft.generation.workspace;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.generation.plan.PlanContext;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.task.*;
import org.panelweft.ui.*;

final class GenerationTab extends StudioTab {
    private final TextArea addition = new TextArea();
    private final TextArea base = read("", 4);
    private GenerationInputs inputs;
    private Link source;
    private SourcePicker shotPicker;
    private final List<SourcePicker> pickers = new ArrayList<>();
    private Ref requestedShot;
    private long redrawTicket;
    private final VBox previewBox = new VBox(8);
    private final VBox resultBox = new VBox(8);
    private final ComboBox<String> size = new ComboBox<>();
    private List<Parameters> sizes = List.of();
    private boolean applyingSetting;
    private boolean previewing;
    private GenerationProgress progress;
    private final Button send = Ui.button("确认生成", Icon.PLAY, this::confirmGeneration);
    private final Button preview = Ui.button("预览发送内容", Icon.EYE, this::preview);
    private GenerationPreview frozen;
    private Detail shot;
    private Ref frame;
    private String frameTitle;
    private Location entry;
    private boolean edited;
    private long revision;
    private boolean planSubmitted;
    private TaskId submittedTask;
    private CandidateRecord delivered;
    private Label deliverySummary;
    private long submissionRevision;
    private boolean waiting;
    private Runnable releaseTask = () -> {};
    private boolean planChanged;
    private int planRequest;
    private Runnable releasePlan = () -> {};
    private Runnable releaseSources = () -> {};
    private ServiceSetting setting;
    private PlanContext plan;
    private final Label model = wrap("");
    private Runnable unsubscribe = () -> {};

    GenerationTab(GenerationWorkspace studio, Location at) {
        super(studio, at);
        // A fresh preview must stay in view even if an earlier result arrives underneath it.
        resultBox.managedProperty().bind(resultBox.visibleProperty());
        resultBox.visibleProperty().bind(javafx.beans.binding.Bindings.isEmpty(previewBox.getChildren()));
        setting = studio.selected();
        unsubscribe = studio.onSettings(() -> {
            var next = studio.selected();
            boolean changed = !setting.equals(next);
            setting = next;
            if (shot == null || planSubmitted) return;
            applySetting(changed);
            invalidate();
            if (!busy) message.setText(changed ? "已载入当前服务的默认尺寸，请核对模型与参数后重新预览"
                    : "配置或连接验证已变化，请重新预览");
        });
        if (at.plan() != null) {
            releasePlan = studio.listen(() -> readPlan(false));
            releaseSources = studio.onSources(() -> readPlan(false));
            planTools("核对中");
            readPlan(true);
            return;
        }
        if (at.exact() == null) {
            message.setText("请从已保存的具体分镜或画格版本进入");
            shotPicker = new SourcePicker(studio, Kind.SHOT, "选择分镜",
                    info -> studio.host.open(studio.at(View.GENERATE, info.ref())));
            body.getChildren().add(shotPicker);
            return;
        }
        message.setText("正在读取来源…");
        show(studio.assets.detail(studio.query(), at.exact()), detail -> {
            if (!detail.info().ref().equals(at.exact())) { message.setText("来源版本不匹配"); return; }
            if (at.view() == View.FRAME && detail.kind() == Kind.FRAME) frame(detail);
            else if (at.view() == View.GENERATE && detail.kind() == Kind.SHOT) open(detail, List.of());
            else message.setText("入口版本类型不匹配");
        });
    }

    @Override public void activate(Location target) {
        super.activate(target);
        if (submittedTask != null) studio.jobs.reload(submittedTask);
    }

    private void planTools(String title) {
        var refresh = Ui.button("重读计划", Icon.REFRESH, () -> readPlan(true));
        refresh.setId("generation-reread");
        planHeader(at.plan(), at.step(), title, refresh);
    }

    /** New invalidations can only revoke a preview. The user's prompt and options stay in place. */
    private void readPlan(boolean requested) {
        if (closed || busy || planSubmitted || !requested && plan == null) return;
        int ticket = ++planRequest;
        if (requested) {
            invalidate();
            message.setText("核对计划及前置步骤…");
        }
        studio.plans.read(at).whenCompleteAsync((reply, error) -> {
            if (closed || busy || planSubmitted || ticket != planRequest) return;
            if (error != null || reply == null || reply.status() != Status.OK) {
                invalidate();
                planChanged = true;
                preview.setDisable(true);
                message.setText(reply == null ? "无法核实原依据，请重读计划" : reply.problem().message());
                planTools("请核对原依据");
                return;
            }
            var current = reply.value();
            if (!requested && !planChanged && current.equals(plan)) return;
            invalidate();
            if (shot != null && (!current.inputs().equals(plan.inputs())
                    || !current.originalFrame().equals(frame))) {
                planChanged = true;
                preview.setDisable(true);
                message.setText("原目标或输入已改变，请返回计划确认，原补充文字已保留");
                return;
            }
            planChanged = false;
            planned(current);
        }, studio::runLater);
    }

    private void planned(PlanContext context) {
        plan = context;
        planTools("修订 " + plan.plan().revision() + " · " + state(plan.step().state()));
        if (!plan.canGenerate()) {
            planChanged = true;
            preview.setDisable(true);
            message.setText(Objects.requireNonNullElse(plan.step().message(), "请核对原任务与前置成果"));
            if (plan.task() != null) {
                var bound = go("核对已绑定任务", Icon.CLOCK, studio.task(plan.task(), null));
                bound.setId("plan-existing-task");
                resultBox.getChildren().setAll(bound);
                if (shot == null) body.getChildren().setAll(resultBox);
            }
            return;
        }
        if (shot != null) {
            preview.setDisable(inputs.blocked());
            message.setText("已重读计划，请重新预览并核对后确认");
            return;
        }
        frame = plan.originalFrame();
        frameTitle = caption(plan.target());
        show(studio.assets.detail(studio.query(), context.shot()), () -> plan == context && !planChanged, item -> {
            if (item.info().ref().equals(context.shot())) open(item, context.inputs());
            else message.setText("计划分镜版本不匹配");
        });
    }

    /** Show the origin at this exact use and position, even if another position uses the same asset. */
    Label inputLabel(Link link, String title) {
        var label = wrap(title);
        if (plan == null) return label;
        int index = plan.inputs().indexOf(link);
        if (index < 0) return label;
        var requirement = plan.step().spec().inputs().get(index);
        var old = plan.target().effective().get(index).input();
        if (old.equals(link.input())) {
            label.setText("沿用 · " + title);
            return label;
        }
        String prefix = requirement.predecessor() == null ? "更新" : "前置成果 " + shortId(requirement.predecessor());
        label.setText(prefix + " · " + title);
        studio.assets.detail(studio.query(), old).thenAcceptAsync(reply -> {
            if (!closed && reply.status() == Status.OK && reply.value().info().ref().equals(old)) {
                label.setText(prefix + " · 原 V" + reply.value().info().versionNumber() + " → " + title);
            }
        }, studio::runLater);
        return label;
    }

    private void framePlan(GenerationSource source, Ref version) {
        studio.transactions.read(at.session(), () -> {
            var row = studio.repository.findCandidate(at.session(), source.candidate());
            if (row == null || !row.taskId().equals(source.task())
                    || !version.asset().equals(row.adoptedAssetId())
                    || !version.version().equals(row.adoptedVersionId())) return null;
            return studio.repository.findTask(at.session(), source.task());
        }).thenAcceptAsync(task -> {
            if (!closed && task != null && task.planId() != null) {
                planHeader(task.planId(), task.planStepId(), "正式成果");
            }
        }, studio::runLater);
    }

    private void frame(Detail detail) {
        frame = detail.info().ref();
        frameTitle = caption(detail);
        body.getChildren().addAll(Ui.label(caption(detail), "headline"),
                new Picture(this, "正式画格").from(frame), links(frame));
        var original = detail.generation();
        var inputs = original == null ? detail.effective() : original.inputs();
        var source = original == null ? inputs.stream().filter(link -> link.use() == Use.SOURCE)
                .map(Link::input).findFirst().orElse(null) : original.shot();
        var provenance = new FlowPane(8, 4);
        if (source != null) provenance.getChildren().add(go("来源分镜", Icon.SHOT, studio.at(View.HISTORY, source)));
        if (original != null) {
            framePlan(original, frame);
            provenance.getChildren().addAll(
                    go("生成任务", Icon.CLOCK, studio.task(original.task(), null)),
                    go("原候选", Icon.REVIEW, studio.task(original.task(), original.candidate())));
            body.getChildren().add(wrap(service(original.endpoint()) + " · "
                    + output(original.sent()) + " · " + date(original.confirmedAt())));
        } else {
            var note = detail.info().sourceNote();
            var origin = switch (detail.info().origin()) {
                case IMPORTED -> "外部导入";
                case MANUAL -> "手动创建";
                case GENERATED -> "生成记录不可用";
            };
            body.getChildren().add(wrap(origin + (note == null || note.isBlank() ? "" : " · " + note)));
        }
        var manage = go("在资产管理中查看", Icon.FOLDER, studio.at(View.LIBRARY, frame));
        manage.setId("frame-library");
        provenance.getChildren().add(manage);
        body.getChildren().add(provenance);
        if (original != null) body.getChildren().add(more("原生成提示词", read(original.prompt(), 4)));
        if (source == null) {
            message.setText("没有关联分镜，请为重绘选择具体版本");
            shotPicker = new SourcePicker(studio, Kind.SHOT, "使用此分镜重绘",
                    version -> redraw(version.ref(), inputs));
            body.getChildren().add(shotPicker);
        } else {
            message.setText("重新生成会保留原稿，采用后才追加版本");
            var redraw = Ui.button("重新生成", Icon.GENERATE, () -> redraw(source, inputs));
            redraw.setId("frame-redraw");
            actions.getItems().add(redraw);
        }
        actions.getItems().add(go("漫画排版", Icon.PAGE, studio.at(View.PAGE, null)));
    }

    private void redraw(Ref ref, List<Link> inputs) {
        if (closed || shot != null || edited) return;
        long request = ++redrawTicket;
        var target = frame;
        requestedShot = ref;
        message.setText("正在读取所选分镜…");
        show(CompletableFuture.completedFuture(ref).thenCompose(r -> studio.assets.detail(studio.query(), r)),
                () -> request == redrawTicket && shot == null && !edited && target.equals(frame)
                        && ref.equals(requestedShot), detail -> {
                    if (!detail.info().ref().equals(ref)) message.setText("读取的分镜版本不匹配，请重新选择");
                    else open(detail, inputs);
                });
    }

    private FlowPane links(Ref ref) {
        return new FlowPane(8, 4, go("版本历史", Icon.HISTORY, studio.at(View.HISTORY, ref)),
                go("依赖关系", Icon.GRAPH, studio.at(View.TRACE, ref)));
    }

    private void open(Detail detail, List<Link> inputs) {
        if (shot != null || detail.kind() != Kind.SHOT || !usable(detail)) {
            message.setText("分镜已停用、资源缺失或版本不可用，请核对后再试");
            return;
        }
        var originals = inputs.stream().filter(link -> link.use() == Use.SOURCE).toList();
        if (originals.size() > 1 || !originals.isEmpty() && !originals.getFirst().input().equals(detail.info().ref())) {
            message.setText("原稿分镜来源不唯一或版本不匹配，无法恢复单分镜请求");
            return;
        }
        if (shotPicker != null) shotPicker.close();
        shot = detail;
        source = originals.isEmpty() ? defaultSource(inputs) : originals.getFirst();
        entry = plan == null ? studio.at(View.GENERATE, detail.info().ref()) : at;
        body.getChildren().clear();
        if (plan != null) {
            var original = new Picture(this, "原画格").from(frame);
            original.compact();
            var identity = new VBox(6, Ui.label("重绘目标", "section"), wrap(frameTitle), links(frame),
                    Ui.label("来源分镜", "section"), inputLabel(source, caption(shot)), links(shot.info().ref()));
            HBox.setHgrow(identity, Priority.ALWAYS);
            body.getChildren().add(new HBox(16, original, identity));
        } else {
            body.getChildren().addAll(wrap(caption(shot)), links(shot.info().ref()));
            if (frame != null) body.getChildren().add(more("重绘原稿 · " + frameTitle,
                    new VBox(8, new Picture(this, frameTitle).from(frame), links(frame))));
        }
        if (plan == null) releaseSources = studio.onInputChange(asset -> {
            if (closed || frozen == null && !previewing) return;
            if (!source.input().asset().equals(asset) && (frame == null || !frame.asset().equals(asset))
                    && this.inputs.selected().stream().noneMatch(link -> link.input().asset().equals(asset))) return;
            invalidate();
            message.setText("资产记录已变化。请确认实际输入版本并重新预览。");
        });
        this.inputs = new GenerationInputs(this, plan != null);
        var context = new VBox(8, this.inputs);
        for (var input : inputs) {
            if (input.use() != Use.SOURCE) this.inputs.add(input, textKind(input.use()) != null);
        }
        for (var input : shot.effective()) {
            if (plan == null || input.use() == Use.PROP || input.use() == Use.REFERENCE_IMAGE) {
                this.inputs.add(input, false);
            }
        }
        if (plan == null) for (var use : List.of(Use.CHARACTER, Use.SCENE, Use.PROP)) {
            var picker = new SourcePicker(studio, textKind(use), "加入提示词", version -> this.inputs.pick(version.ref(), use));
            pickers.add(picker);
            context.getChildren().add(more(use == Use.CHARACTER ? "添加角色文字"
                    : use == Use.SCENE ? "添加场景文字" : "添加道具文字", picker));
        }
        if (frame != null && plan == null)
            context.getChildren().addFirst(wrap("取消勾选或移除的内容不会用于本次生成，也不会写入新画格的引用。"));
        var section = Ui.section(plan == null ? "关联资产 · 仅发送勾选的设定文字"
                : "计划输入已锁定 · 仅发送勾选的设定文字", context);
        base.setId("generation-base");
        addition.setId("generation-addition");
        addition.setPromptText("补充构图、光线、画风或其他要求");
        addition.setWrapText(true);
        addition.setPrefRowCount(3);
        addition.textProperty().addListener((o, old, value) -> changed());
        var rebuild = Ui.button("重新构建", Icon.REFRESH, () -> { invalidate(); compose(); });
        size.setId("generation-size");
        size.setAccessibleText("本次图片尺寸");
        size.valueProperty().addListener((o, old, value) -> { if (!applyingSetting) changed(); });
        applySetting(true);
        body.getChildren().addAll(section, Ui.row(8, Ui.label("基础提示词", "section"), Ui.spacer(), rebuild),
                base, Ui.label("我的补充", "section"), addition, options(), previewBox, resultBox);
        preview.setId("generation-preview");
        send.setId("generation-send");
        send.getStyleClass().add("primary");
        send.setDisable(true);
        actions.getItems().setAll(preview, send, go("任务记录", Icon.CLOCK, studio.task(null, null)));
        compose();
        message.setText("请预览完整请求后再确认。参考图仅供查看");
    }

    private Link defaultSource(List<Link> frameLinks) {
        var positions = frameLinks.stream().map(Link::position).collect(Collectors.toSet());
        shot.effective().forEach(link -> positions.add(link.position()));
        String position = "shot";
        for (int i = 2; positions.contains(position); i++) position = "shot-" + i;
        return new Link(shot.info().ref(), Use.SOURCE, position, null, null, null);
    }

    private void applySetting(boolean resetSize) {
        var endpoint = setting.endpoint();
        boolean real = endpoint.mode() == Mode.REAL;
        model.setId("generation-model");
        model.setText(service(endpoint) + (!real ? " · 离线演示" :
                studio.connections().cached(setting).isEmpty() ? " · 请先测试连接"
                        : studio.verified(setting) ? " · 已成功生成" : " · 真实生成尚未验证"));
        send.setText(real ? "确认真实生成" : "确认生成");
        if (!resetSize) return;
        applyingSetting = true;
        var defaults = real ? studio.config().defaults(setting) : OutputSizes.AUTOMATIC;
        sizes = OutputSizes.choices(real ? endpoint.model() : null, defaults);
        size.getItems().setAll(sizes.stream().map(OutputSizes::label).toList());
        size.getSelectionModel().select(Math.max(0, sizes.indexOf(defaults)));
        applyingSetting = false;
    }

    private VBox options() {
        var settings = Ui.button("服务与模型", Icon.SETTINGS, () -> studio.settings(root.getScene().getWindow()));
        settings.setId("generation-settings");
        return new VBox(6, model, new FlowPane(8, 6, new Label("图片尺寸"), size, settings));
    }

    static boolean usable(Detail detail) {
        return detail.info().ability().selectable() && detail.info().ability().readable()
                && detail.info().content() == Access.AVAILABLE;
    }

    static Kind textKind(Use use) {
        return switch (use) {
            case CHARACTER -> Kind.CHARACTER;
            case SCENE -> Kind.SCENE;
            case PROP -> Kind.PROP;
            default -> null;
        };
    }

    void inputChanged(boolean userEdit) {
        if (userEdit) edited = true;
        invalidate();
        compose();
        preview.setDisable(planSubmitted || planChanged || inputs.blocked());
    }

    private void compose() {
        var links = inputs.selected();
        var draft = new PromptComposer().compose(shot, source, links, links.stream().map(inputs::detail).toList(), "");
        base.setText(draft.value() == null ? draft.problem().message() : draft.value().prompt());
    }

    private void changed() {
        edited = true;
        invalidate();
    }

    private void invalidate() {
        revision++;
        previewing = false;
        if (frozen != null || submittedTask != null && !planSubmitted && !busy)
            message.setText("输入已变化，请重新预览");
        frozen = null;
        previewBox.getChildren().clear();
        send.setDisable(true);
    }

    private Parameters parameters() {
        return sizes.get(size.getSelectionModel().getSelectedIndex());
    }

    private void preview() {
        if (inputs.blocked() || planSubmitted || planChanged || busy) return;
        if (plan != null && !inputs.selected().equals(plan.selectedLinks())) {
            message.setText("无法完整读取计划指定输入，请在计划内核对");
            return;
        }
        invalidate();
        long ticket = revision;
        previewing = true;
        var draft = new GenerationDraft(new TaskId(UUID.randomUUID()), inputs.selected(), frame,
                addition.getText(), parameters(), setting.endpoint().id(), plan, source);
        message.setText("正在核对版本和模型能力…");
        var request = plan == null ? studio.local.preview(entry, draft)
                : studio.plans.preview(studio.local, entry, draft);
        request.whenCompleteAsync((reply, error) -> {
            if (closed || ticket != revision) return;
            previewing = false;
            if (error != null || reply == null || reply.status() != Status.OK) {
                message.setText(reply == null ? "未能取得预览，请重新核对" : reply.problem().message());
                return;
            }
            var value = reply.value();
            var endpoint = value.endpoint();
            if (!setting.endpoint().equals(endpoint) || setting.revision() != value.settingRevision()) {
                message.setText("预览期间服务已变化，请重新选择并核实当前服务。");
                return;
            }
            frozen = value;
            String network = endpoint.mode() == Mode.REAL
                    ? "接收地址　" + endpoint.address() + "\n" + COST_NOTICE
                            + (value.capability().catalogVerified() ? "" : "\n该地址暂不支持模型查询，服务授权尚未核实。")
                    : "本地模拟 · 不联网，不产生真实费用。演示图为 8 × 8 色块";
            var summary = value.promptSegments().stream()
                    .map(item -> item.title() + " V" + item.versionNumber() + " · " + inputPosition(item.use(), item.position()))
                    .collect(Collectors.joining("、"));
            var full = read(value.prompt(), 6);
            full.setId("generation-final");
            previewBox.getChildren().setAll(Ui.label("发送前核对", "headline"),
                    wrap(service(endpoint) + " · " + output(value.parameters())), wrap(network),
                    wrap("提示词与依赖　" + summary + "\n参考图片　无，仅发送文字"
                            + (frame == null ? "" : "\n重绘目标　" + frameTitle + "（不上传原图）")), full);
            send.setDisable(false);
            message.setText("请核对上方最终提示词、版本与费用");
            scrollToEnd();
        }, studio::runLater);
    }

    private void confirmGeneration() {
        var value = frozen;
        if (value == null || closed || busy || planSubmitted) return;
        if (studio.jobs.running()) {
            invalidate();
            message.setText("已有生成任务正在执行，请在生成记录中查看进度。完成后请重新预览。");
            return;
        }
        boolean real = value.endpoint().mode() == Mode.REAL;
        String notice = !real ? "\n仅运行本地模拟。" : "\n接收地址　" + value.endpoint().address()
                + "\n只发送预览中的提示词，不上传图片。"
                + (value.capability().catalogVerified() ? "" : "\n此地址暂不支持模型查询，调用权限尚未核实。");
        confirm(real ? "确认调用外部 AI 服务" : "确认生成一张候选",
                (real ? COST_NOTICE + "\n" : "") + service(value.endpoint())
                + (real ? "\n" : " · ") + output(value.parameters()) + notice, () -> {
            if (frozen != value) { message.setText("预览已失效，请重新核对"); return; }
            generate(value);
        });
    }

    private void generate(GenerationPreview value) {
        invalidate();
        if (studio.jobs.running()) {
            message.setText("已有生成任务正在执行，请在生成记录中查看进度。完成后请重新预览。");
            return;
        }
        ++planRequest;
        waiting = true;
        busy(true);
        submissionRevision = revision;
        releaseTask.run();
        submittedTask = value.taskId();
        delivered = null;
        releaseTask = studio.jobs.watch(submittedTask, this::updateTask);
        resultBox.getChildren().clear();
        planSubmitted = value.plan() != null;
        if (planSubmitted) {
            preview.setDisable(true);
            planHeader(at.plan(), at.step(), "任务 " + shortId(submittedTask.value()) + " · 正在处理");
        }
        message.setText("正在受理 · 正在准备生成请求…");
        if (value.endpoint().mode() == Mode.REAL) progress = new GenerationProgress(this, submittedTask);
        var operation = new OperationId(UUID.randomUUID());
        var workspace = studio;
        workspace.jobs.execute(submittedTask, shot.name(), () -> value.plan() == null
                ? workspace.local.generate(value, operation)
                : workspace.plans.generate(workspace.local, value, operation));
    }

    void background(TaskId task) {
        if (closed || !waiting || progress == null || !task.equals(submittedTask)) return;
        studio.jobs.background(task);
        endWait();
        if (revision == submissionRevision) edited = false;
        message.setText("生成任务已转入后台，可在后台任务或生成记录中查看进度。远端可能已执行或计费，请勿重复提交。");
        resultBox.getChildren().setAll(go("查看原任务", Icon.CLOCK, studio.task(task, null)));
        scrollToEnd();
    }

    private void endWait() {
        waiting = false;
        if (progress != null) { progress.close(); progress = null; }
        busy(false);
    }

    /** Only the latest task is subscribed. Results belong to their own panel and never
     * consume an edited draft, a second preview, or a different confirmation's busy flag. */
    private void updateTask(GenerationJobs.Update update) {
        if (closed) return;
        var status = update.status();
        if (update.active()) {
            if (waiting) {
                if (progress != null) progress.admitted();
                message.setText(status.message());
            }
            else if (status.candidate() == null) {
                if (!busy && revision == submissionRevision) message.setText(status.message());
                displayDelivery(status);
            }
            return;
        }
        boolean foreground = waiting;
        if (foreground) endWait();
        if (!status.task().equals(submittedTask) || update.missing()) {
            // An equal wire request can belong to another plan or to an ordinary redraw.
            // Offer navigation, but never borrow that task's candidate or step identity.
            releaseTask.run();
            submittedTask = null;
            delivered = null;
            String text = update.missing() ? status.message() : "相同请求仍待核对，请查看原任务";
            resultBox.getChildren().setAll(wrap(text));
            if (!update.missing()) resultBox.getChildren().add(go("查看原任务", Icon.CLOCK, studio.task(status.task(), null)));
            if (!busy && revision == submissionRevision) message.setText(text);
            if (plan != null) {
                planSubmitted = false;
                planChanged = true;
                readPlan(false);
            }
            return;
        }
        boolean unchanged = !busy && submissionRevision == revision;
        if (unchanged || foreground) {
            applySetting(false);
            message.setText(status.message());
            if (foreground && unchanged && status.candidate() != null) edited = false;
        }
        if (plan != null) {
            planHeader(at.plan(), at.step(), "任务 " + shortId(submittedTask.value()) + " · " + status.message());
            // A failed download still owns the step. Only a terminal result without a
            // candidate can require a fresh read to decide if the step is executable.
            if (status.candidate() != null || status.state() == JobState.QUEUED) {
                ++planRequest;
                planSubmitted = true;
                preview.setDisable(true);
            } else if (planSubmitted) {
                planSubmitted = false;
                planChanged = true;
                readPlan(false);
            }
        }
        displayDelivery(status);
        if (foreground && unchanged) scrollToEnd();
    }

    private void displayDelivery(GenerationStatus status) {
        var row = status.candidate();
        var task = go("查看原任务", Icon.CLOCK, studio.task(status.task(), null));
        if (row == null) {
            delivered = null;
            resultBox.getChildren().setAll(wrap(status.message()), task);
            return;
        }
        if (row.equals(delivered)) {
            if (row.state() != CandidateRecord.State.ADOPTED) deliverySummary.setText(status.message());
            return;
        }
        delivered = row;
        String action = switch (row.state()) {
            case ADOPTED -> "查看采用记录";
            case REJECTED -> "查看拒绝记录";
            default -> "核对并采用";
        };
        var review = go(action, Icon.REVIEW, studio.task(row.taskId(), row.candidateId()));
        review.setId("generation-review");
        if (row.state() == CandidateRecord.State.AVAILABLE) review.getStyleClass().add("primary");
        var links = new FlowPane(8, 6, review, task);
        var summary = wrap(status.message());
        deliverySummary = summary;
        if (row.state() == CandidateRecord.State.REJECTED && plan != null && frame != null)
            links.getChildren().add(go("重新规划", Icon.PLAN, studio.at(View.IMPACT, frame)));
        if (row.state() == CandidateRecord.State.ADOPTED && row.adoptedAssetId() != null) {
            var ref = new Ref(row.adoptedAssetId(), row.adoptedVersionId());
            links.getChildren().addFirst(go("查看正式画格", Icon.IMAGE, studio.at(View.FRAME, ref)));
            studio.assets.detail(studio.query(), ref).thenAcceptAsync(reply -> {
                if (!closed && delivered == row && reply.status() == Status.OK
                        && ref.equals(reply.value().info().ref())) summary.setText("已采用 · " + caption(reply.value()));
            }, studio::runLater);
        }
        resultBox.getChildren().setAll(summary, new Picture(this, "候选 · " + CandidateTab.state(row))
                .load(row.resourceId()), links);
    }

    private void scrollToEnd() {
        long stamp = revision;
        studio.runLater(() -> {
            if (closed || stamp != revision) return;
            root.applyCss();
            root.layout();
            scroll.setVvalue(scroll.getVmax());
        });
    }

    @Override public void close() {
        if (shotPicker != null) shotPicker.close();
        pickers.forEach(SourcePicker::close);
        if (progress != null) progress.close();
        releaseTask.run();
        unsubscribe.run();
        releasePlan.run();
        releaseSources.run();
        super.close();
    }

    @Override public boolean dirty() { return edited; }
    @Override public CompletionStage<Result<Unit>> discardConfirmed() {
        edited = false;
        return super.discardConfirmed();
    }
}

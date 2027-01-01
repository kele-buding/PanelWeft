package org.panelweft.generation.workspace;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.generation.plan.PlanContext;
import org.panelweft.generation.task.*;
import org.panelweft.ui.*;

final class GenerationTab extends StudioTab {
    private final TextArea addition = new TextArea();
    private final TextArea base = read("", 4);
    private final VBox sources = new VBox(6);
    private final VBox previewBox = new VBox(8);
    private final VBox resultBox = new VBox(8);
    private final Map<Link, Detail> selected = new LinkedHashMap<>();
    private final Set<Ref> shown = new HashSet<>();
    private final ComboBox<String> size = new ComboBox<>();
    private final Button send = Ui.button("确认生成", Icon.PLAY, this::confirmGeneration);
    private final Button preview = Ui.button("预览发送内容", Icon.EYE, this::preview);
    private GenerationPreview frozen;
    private Detail shot;
    private Ref frame;
    private String frameTitle;
    private Location entry;
    private boolean edited;
    private long revision;
    private int required;
    private ServiceSetting setting;
    private PlanContext plan;
    private final Label model = wrap("");
    private Runnable unsubscribe = () -> {};

    GenerationTab(GenerationWorkspace studio, Location at) {
        super(studio, at);
        setting = studio.selected();
        unsubscribe = studio.onSettings(() -> {
            setting = studio.selected();
            model.setText(service(setting.endpoint()));
            invalidate();
            message.setText("生成设置或探测结果已变化，请重新预览");
        });
        if (at.plan() != null) {
            message.setText("核对计划及前置步骤…");
            show(studio.plans.read(at), this::planned);
            return;
        }
        if (at.exact() == null) {
            message.setText("请从已保存的具体分镜或画格版本进入");
            body.getChildren().add(new SourcePicker(studio, Kind.SHOT, "选择分镜",
                    info -> studio.host.open(studio.at(View.GENERATE, info.ref()))));
            return;
        }
        message.setText("正在读取来源…");
        show(studio.assets.detail(studio.query(), at.exact()), detail -> {
            if (at.view() == View.FRAME && detail.kind() == Kind.FRAME) frame(detail);
            else if (at.view() == View.GENERATE && detail.kind() == Kind.SHOT) open(detail, List.of());
            else message.setText("入口版本类型不匹配");
        });
    }

    private void planned(PlanContext context) {
        plan = context;
        if (!plan.canGenerate()) {
            message.setText("步骤 " + plan.step().state() + " · "
                    + Objects.requireNonNullElse(plan.step().message(), "请核对原任务与前置成果"));
            if (plan.task() != null) {
                var bound = go("核对已绑定任务", Icon.CLOCK, studio.task(plan.task(), null));
                bound.setId("plan-existing-task");
                body.getChildren().add(bound);
            }
            return;
        }
        frame = plan.originalFrame();
        frameTitle = caption(plan.target());
        show(studio.assets.detail(studio.query(), plan.shot()), item -> open(item, plan.selectedLinks()));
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
        if (original != null) body.getChildren().add(more("原生成提示词", read(original.prompt(), 4)));
        if (source == null) {
            message.setText("没有关联分镜，请为重绘选择具体版本");
            body.getChildren().add(new SourcePicker(studio, Kind.SHOT, "使用此分镜重绘",
                    version -> redraw(version.ref(), inputs)));
        } else {
            message.setText("重新生成会保留原稿，采用后才追加版本");
            var redraw = Ui.button("重新生成", Icon.GENERATE, () -> redraw(source, inputs));
            redraw.setId("frame-redraw");
            actions.getItems().add(redraw);
        }
        actions.getItems().add(go("漫画排版", Icon.PAGE, studio.at(View.PAGE, null)));
    }

    private void redraw(Ref ref, List<Link> inputs) {
        show(studio.assets.detail(studio.query(), ref), detail -> open(detail, inputs));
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
        shot = detail;
        entry = plan == null ? studio.at(View.GENERATE, detail.info().ref()) : at;
        body.getChildren().clear();
        body.getChildren().addAll(wrap(caption(shot)), links(shot.info().ref()));
        if (frame != null) body.getChildren().add(more("重绘原稿 · " + frameTitle, new Picture(this, frameTitle).from(frame)));
        var context = new VBox(8, sources);
        for (var input : inputs) {
            if (input.use() != Use.SOURCE) add(input, allowed(input));
        }
        for (var input : shot.effective()) add(input, false);
        if (plan != null) body.getChildren().add(wrap("计划输入已锁定 · 确认生成后才启动步骤"));
        if (plan == null) for (var kind : List.of(Kind.CHARACTER, Kind.SCENE)) {
            var use = kind == Kind.CHARACTER ? Use.CHARACTER : Use.SCENE;
            context.getChildren().add(more(kind == Kind.CHARACTER ? "添加角色文字" : "添加场景文字",
                    new SourcePicker(studio, kind, "加入提示词", version -> add(
                            new Link(version.ref(), use, "text-" + UUID.randomUUID(), null, null, null), true))));
        }
        var section = Ui.section("关联资产 · 仅发送勾选的设定文字", context);
        base.setId("generation-base");
        addition.setId("generation-addition");
        addition.setPromptText("补充构图、光线、画风或其他要求");
        addition.setWrapText(true);
        addition.setPrefRowCount(3);
        addition.textProperty().addListener((o, old, value) -> changed());
        var rebuild = Ui.button("重新构建", Icon.REFRESH, () -> { invalidate(); compose(); });
        size.getItems().setAll("默认尺寸", "1024 × 1024", "1280 × 960", "960 × 1280");
        size.getSelectionModel().selectFirst();
        size.setId("generation-size");
        size.valueProperty().addListener((o, old, value) -> changed());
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

    private FlowPane options() {
        model.setText(service(setting.endpoint()));
        var settings = Ui.button("服务与模型", Icon.SETTINGS, () -> studio.settings(root.getScene().getWindow()));
        settings.setId("generation-settings");
        return new FlowPane(8, 6, model, size, settings);
    }

    private static boolean usable(Detail detail) {
        return detail.info().ability().selectable() && detail.info().ability().readable()
                && detail.info().content() == Access.AVAILABLE;
    }

    private static boolean allowed(Link link) {
        return link.use() == Use.CHARACTER || link.use() == Use.SCENE;
    }

    private void add(Link input, boolean include) {
        if (!shown.add(input.input()) && !(plan != null && include)) {
            message.setText("此版本已在来源列表，请直接勾选");
            return;
        }
        var row = new VBox(4);
        var label = wrap("读取关联版本…");
        row.getChildren().add(label);
        sources.getChildren().add(row);
        if (include) { required++; invalidate(); }
        studio.assets.detail(studio.query(), input.input()).whenCompleteAsync((reply, error) -> {
            if (closed) return;
            if (include) required--;
            if (error != null || reply.value() == null) {
                label.setText("引用失效 · 无法读取，未加入请求");
                row.getChildren().add(links(input.input()));
                if (include) invalidate();
                return;
            }
            var detail = reply.value();
            var ref = input.input();
            String role = switch (detail.kind()) {
                case SCENE -> "场景";
                case CHARACTER -> "角色";
                case PROP -> "道具";
                case SCRIPT -> "脚本";
                case IMAGE -> "参考图";
                default -> "关联资产";
            };
            var line = new FlowPane(8, 4);
            row.getChildren().setAll(line);
            String title = role + " · " + caption(detail);
            if (allowed(input) && usable(detail)) {
                var choose = new CheckBox(title);
                choose.setWrapText(true);
                choose.setSelected(include);
                choose.setDisable(plan != null);
                choose.setOnAction(event -> {
                    if (choose.isSelected()) selected.put(input, detail);
                    else selected.remove(input);
                    changed();
                    compose();
                });
                line.getChildren().add(choose);
                if (include) { selected.put(input, detail); invalidate(); compose(); }

            } else {
                line.getChildren().add(wrap(title + " · 不外发"));
            }
            detail.effective().stream().filter(link -> link.use() == Use.REFERENCE_IMAGE
                    || link.use() == Use.PROP).forEach(link -> add(link, false));
            line.getChildren().addAll(go("查看", Icon.HISTORY, studio.at(View.HISTORY, ref)),
                    go("依赖", Icon.GRAPH, studio.at(View.TRACE, ref)));
            if (detail.content() instanceof ImageContent image)
                row.getChildren().add(more("本地参考", new Picture(this, caption(detail)).load(image.resource())));
        }, Platform::runLater);
    }

    private List<Link> ordered() {
        if (plan != null) return plan.selectedLinks().stream().filter(selected::containsKey).toList();
        return selected.keySet().stream().sorted(Comparator.comparing(Link::use)).toList();
    }

    private void compose() {
        var links = ordered();
        var draft = new PromptComposer().compose(shot, links, links.stream().map(selected::get).toList(), "");
        base.setText(draft.value() == null ? draft.problem().message() : draft.value().prompt());
    }

    private void changed() {
        edited = true;
        invalidate();
    }

    private void invalidate() {
        revision++;
        if (frozen != null) message.setText("输入已变化，请重新预览");
        frozen = null;
        previewBox.getChildren().clear();
        send.setDisable(true);
    }

    private Parameters parameters() {
        return switch (size.getSelectionModel().getSelectedIndex()) {
            case 1 -> new Parameters(1, 1024, 1024, null);
            case 2 -> new Parameters(1, 1280, 960, null);
            case 3 -> new Parameters(1, 960, 1280, null);
            default -> new Parameters(1, null, null, null);
        };
    }

    private void preview() {
        if (required != 0) { message.setText("正在读取选中的输入，请稍后再预览"); return; }
        if (plan != null && !ordered().equals(plan.selectedLinks())) {
            message.setText("无法完整读取计划指定输入，请在计划内核对");
            return;
        }
        invalidate();
        resultBox.getChildren().clear();
        long ticket = revision;
        var draft = new GenerationDraft(new TaskId(UUID.randomUUID()), ordered(), frame,
                addition.getText(), parameters(), setting.endpoint().id());
        message.setText("正在核对版本和模型能力…");
        var request = plan == null ? studio.local.preview(entry, draft)
                : studio.plans.preview(studio.local, entry, draft);
        request.whenCompleteAsync((reply, error) -> {
            if (closed || ticket != revision) return;
            if (error != null || reply == null || reply.status() != Status.OK) {
                message.setText(reply == null ? "未能取得预览，请重新核对" : reply.problem().message());
                return;
            }
            var value = reply.value();
            frozen = value;
            var endpoint = value.endpoint();
            String network = endpoint.mode() == Mode.REAL
                    ? "真实网络调用 · " + endpoint.address() + "\n" + value.costNotice()
                    : "本地模拟 · 不联网，不产生真实费用。演示图为 8 × 8 色块";
            var summary = value.promptSegments().stream()
                    .map(item -> item.title() + " V" + item.versionNumber()).collect(Collectors.joining("、"));
            var full = read(value.prompt(), 6);
            full.setId("generation-final");
            previewBox.getChildren().setAll(Ui.label("发送前核对", "headline"),
                    wrap(service(endpoint) + " · " + output(value.parameters())), wrap(network),
                    wrap("输入文字　" + summary + "\n参考图片　无" + (frame == null ? "" : "\n重绘原稿　" + frameTitle)), full);
            send.setDisable(false);
            message.setText("请核对上方最终提示词、版本与费用");
            scrollToEnd();
        }, Platform::runLater);
    }

    private void confirmGeneration() {
        var value = frozen;
        if (value == null) return;
        confirm("确认生成一张候选", service(value.endpoint()) + " · " + output(value.parameters())
                + (value.endpoint().mode() == Mode.REAL ? "\n将外发预览中的文字，可能产生费用。确认发送？" : "\n仅运行本地模拟。"), () -> {
            if (frozen != value) { message.setText("预览已失效，请重新核对"); return; }
            generate(value);
        });
    }

    private void generate(GenerationPreview value) {
        busy(true);
        frozen = null;
        send.setDisable(true);
        var job = value.taskId();
        var operation = new OperationId(UUID.randomUUID());
        message.setText("正在受理并生成候选…");
        report(job, JobState.RUNNING, message.getText());
        var submitted = plan == null ? studio.local.generate(value, operation)
                : studio.plans.generate(studio.local, value, operation);
        submitted.whenCompleteAsync((result, failure) -> {
            if (closed) return;
            busy(false);
            studio.refresh();
            var original = job;
            if (result != null && result.problem() != null && result.problem().code() == Code.STATE_CONFLICT) {
                String id = result.problem().location();
                if (id != null && id.length() == 36) {
                    try { original = new TaskId(UUID.fromString(id)); }
                    catch (IllegalArgumentException invalid) { /* A field location is not a task id. */ }
                }
            }
            var taskLink = go("查看原任务", Icon.CLOCK, studio.task(original, null));
            if (failure != null || result == null || result.status() != Status.OK) {
                String reason = failure != null || result == null ? "结果待核对，请查询原任务"
                        : result.problem().message();
                if (result != null && result.status() == Status.UNKNOWN) reason = "结果待核对 · " + reason;
                message.setText(reason);
                resultBox.getChildren().setAll(taskLink);
                report(job, JobState.FAILED, reason);
            } else {
                edited = false;
                if (plan != null) preview.setDisable(true);
                previewBox.getChildren().clear();
                var candidate = result.value();
                message.setText("已获得候选，采用后才写入正式画格");
                var open = go("核对并采用", Icon.REVIEW, studio.task(job, candidate.source().candidate()));
                open.setId("generation-review");
                open.getStyleClass().add("primary");
                resultBox.getChildren().setAll(new Picture(this, "候选 · 待审核").load(candidate.image()),
                        new FlowPane(8, 6, open, taskLink));
                report(job, JobState.COMPLETED, "已登记候选");
            }
            scrollToEnd();
        }, Platform::runLater);
    }

    private void scrollToEnd() {
        Platform.runLater(() -> {
            if (closed) return;
            root.applyCss();
            root.layout();
            scroll.setVvalue(scroll.getVmax());
        });
    }

    private void report(TaskId job, JobState state, String message) {
        studio.host.showJob(new JobView(job.value(), at.session(), "生成 · " + shot.name(), state,
                new Progress(message, 0, null), false, message));
    }

    @Override public void close() {
        unsubscribe.run();
        super.close();
    }

    @Override public boolean dirty() { return edited; }
    @Override public CompletionStage<Result<Unit>> discardConfirmed() {
        edited = false;
        return super.discardConfirmed();
    }
}

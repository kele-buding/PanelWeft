package org.panelweft.generation.page;

import java.io.ByteArrayInputStream;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.generation.plan.PlanContext;
import org.panelweft.generation.plan.PlanPageWrites.FailureReview;
import org.panelweft.generation.plan.PlanWorkflow;
import org.panelweft.ui.*;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.api.StepState.*;

/** A fixed plan selection never borrows an independent editor's draft or mutable frame choices. */
final class PlanPageTab implements WorkspaceTab {
    private final Location entry;
    private Location active;
    private final PlanWorkflow plans;
    private final PageTools tools;
    private final PagePreviewLoader loader;
    private final AssetQueryService queries;
    private final Workbench host;
    private final VBox previews = new VBox(14);
    private final ScrollPane scroll = new ScrollPane(previews);
    private final Map<Position, Label> headings = new EnumMap<>(Position.class);
    private final Label title = Ui.label("计划换图", "section");
    private final Label status = new Label();
    private final Button action = new Button();
    private final Button refresh = Ui.button("重新核对", Icon.REFRESH, this::load);
    private final BorderPane root = new BorderPane();
    private final PageCommandDelivery delivery;
    private boolean busy;
    private boolean closed;
    private PageDraftCoordinator draft;
    private ReplacementDraft frozen;
    private PlanContext shown;
    private Evidence evidence;
    private FailureReview history;
    private boolean retryHistory;
    private String summary;

    PlanPageTab(Location entry, PlanWorkflow plans, PageTools tools, AssetQueryService queries,
                ResourceService resources, Workbench host) {
        this.entry = entry;
        this.active = entry;
        this.plans = plans;
        this.tools = tools;
        this.queries = queries;
        this.loader = new PagePreviewLoader(queries, resources);
        this.host = host;
        delivery = new PageCommandDelivery(entry.session(), tools, plans.pageWrites(), entry);
        refresh.setId("plan-page-refresh");
        status.setId("plan-page-status");
        title.setWrapText(true);
        status.setWrapText(true);
        action.setId("plan-page-action");
        action.getStyleClass().add("primary");
        action.setOnAction(event -> act());
        var back = Ui.button("返回计划", Icon.PLAN, () -> host.open(new Location(View.PLAN, entry.session(),
                null, null, null, null, null, null, null, null, entry.plan(), entry.step())));
        back.setId("plan-page-back");
        var controls = new FlowPane(8, 6, action, refresh, back);
        var header = new VBox(8, title, controls, status);
        header.setPadding(new Insets(14));
        previews.setPadding(new Insets(6, 14, 14, 14));
        scroll.setFitToWidth(true);
        root.setTop(header);
        root.setCenter(scroll);
        load();
    }

    private void load() {
        if (closed || busy || delivery.pending()) return;
        frozen = null;
        shown = null;
        evidence = null;
        headings.clear();
        previews.getChildren().clear();
        if (entry.exact() == null || entry.step() == null) {
            message("请从计划打开指定的页面版本与步骤");
            refresh.setDisable(true);
            return;
        }
        run("正在读取原页面和步骤…", delivery.discover(entry.exact().asset()), original -> {
            if (original.isPresent()) {
                message(delivery.restore(original.get()) ? "已有换图提交，请先核对其结果" : "另一页签正在核对换图");
                return;
            }
            run("正在核对前置画格…", plans.read(entry), context -> {
                title.setText(context.target().name() + " · V" + context.target().info().versionNumber()
                        + "    ·    计划 " + entry.plan().toString().substring(0, 8)
                        + "    ·    步骤 " + (context.plan().ordered().indexOf(context.step()) + 1) + "  逐格换图");
                if (context.step().state() == DONE) {
                    message("此步骤已完成，返回计划可查看正式成果");
                } else {
                    run("正在读取指定版本…", tools.replacements().loadHints(entry.session(), entry.exact()),
                            hints -> preview(context, hints));
                }
            });
        });
    }

    private void preview(PlanContext context, ReplacementHints hints) {
        if (hints.linkRevision() != context.target().linkRevision()) {
            message("引用已变化，请重新核对");
            return;
        }
        draft = new PageDraftCoordinator(tools.drafts(), new DraftId(UUID.randomUUID()), entry.session(), Swap.class, false);
        var selection = tools.replacements().freeze(draft, hints, context.changes(), List.of(), null, "按更新计划换图");
        if (selection.status() != Status.OK) {
            message(selection.problem().message());
            return;
        }
        var after = hints.layout();
        for (var change : context.changes()) {
            after = PageLayoutModel.selectFrame(after, change.position(), change.replacement());
        }
        var layout = after;
        run("正在读取画格名称…", names(hints.layout(), layout), labels ->
                showPair(context, selection.value(), hints, layout, labels));
    }

    private CompletionStage<Result<Map<Ref, String>>> names(PageLayout before, PageLayout after) {
        var refs = new LinkedHashSet<Ref>();
        for (var layout : List.of(before, after)) layout.slots().forEach(slot -> refs.add(slot.frame()));
        var names = new HashMap<Ref, String>();
        CompletionStage<Result<Map<Ref, String>>> stage = completedFuture(PageResults.ok(names));
        for (var ref : refs) {
            stage = stage.thenCompose(previous -> {
                if (previous.status() != Status.OK) return completedFuture(previous);
                return queries.detail(new Query(entry.session(), UUID.randomUUID()), ref).thenApply(read -> {
                    if (read.status() != Status.OK) return PageResults.copyFailure(read);
                    var frame = read.value();
                    if (frame.kind() != Kind.FRAME || !ref.equals(frame.info().ref())) {
                        return PageResults.failed(Code.STATE_CONFLICT, "画格版本不符，请重新核对");
                    }
                    var source = frame.generation();
                    names.put(ref, frame.name() + " V" + frame.info().versionNumber() + (source != null
                            && source.endpoint().mode() == Mode.MOCK ? "（模拟生成）" : ""));
                    return PageResults.ok(names);
                });
            });
        }
        return stage;
    }

    private static String source(PlanContext context, Position position) {
        for (int i = 0; i < context.inputs().size(); i++) {
            if (!position.name().equals(context.inputs().get(i).position())) continue;
            var predecessor = context.step().spec().inputs().get(i).predecessor();
            if (predecessor == null) break;
            var steps = context.plan().ordered();
            for (int j = 0; j < steps.size(); j++) {
                if (predecessor.equals(steps.get(j).spec().id())) return "前置步骤 " + (j + 1) + " 的正式成果";
            }
        }
        return "计划指定版本";
    }

    private void showPair(PlanContext context, ReplacementDraft selection, ReplacementHints hints,
                          PageLayout layout, Map<Ref, String> names) {
        run("正在预览原稿…", pictures(hints.layout()), originals ->
                run("正在预览换图结果…", pictures(layout), replacements -> {
                    var lines = new ArrayList<String>();
                    for (Slot slot : layout.slots()) {
                        var position = slot.position();
                        var old = hints.at(position).orElseThrow().actual();
                        boolean keep = old.equals(slot.frame());
                        String label = switch (position) {
                            case FULL -> "整页";
                            case TOP -> "上格";
                            case BOTTOM -> "下格";
                        };
                        String change = keep ? "保留原图" : "按计划替换    ·    " + source(context, position);
                        lines.add(label + "    " + names.get(old) + (keep ? "  ·  保留原图" : "  →  " + names.get(slot.frame())));
                        var id = "plan-page-" + position.name().toLowerCase(Locale.ROOT);
                        var heading = Ui.label(label + "    ·    " + change, "section");
                        heading.setId(id);
                        heading.setWrapText(true);
                        headings.put(position, heading);
                        var pair = new HBox(14, picture(id + "-before", "原稿    " + names.get(old), originals.get(position)),
                                picture(id + "-after", "换图后    " + names.get(slot.frame()), replacements.get(position)));
                        previews.getChildren().add(new VBox(6, heading, pair));
                    }
                    summary = String.join("\n", lines);
                    shown = context;
                    frozen = selection;
                    locateSlot();
                    message(switch (shown.step().state()) {
                        case READY -> "上游画格已就绪，开始后仍需单独确认页面保存";
                        case RUNNING, AWAITING_ACCEPTANCE -> "请核对格位与版本，保存将新增页面版本";
                        default -> Objects.requireNonNullElse(shown.step().message(), "请先核对未决操作和前置成果");
                    });
                }));
    }

    // A second route to this exact page only moves the user's focus. Keep the frozen swap and delivery identity.
    private void locateSlot() {
        Position target = active.position();
        headings.forEach((position, heading) -> heading.setStyle(position == target
                ? "-fx-background-color: -pw-selected; -fx-border-color: -pw-accent; -fx-border-width: 0 0 0 3; -fx-padding: 4 4 4 8;"
                : ""));
        if (target != null && headings.containsKey(target)) {
            Platform.runLater(() -> {
                if (!closed && active.position() == target && headings.containsKey(target)) {
                    scroll.setVvalue(target == Position.BOTTOM ? scroll.getVmax() : scroll.getVmin());
                }
            });
        }
    }

    private static Node picture(String id, String caption, Image image) {
        var view = new ImageView(image);
        view.setId(id);
        var slot = new StackPane(view);
        slot.setMinSize(0, 152);
        slot.setPrefSize(320, 152);
        view.fitWidthProperty().bind(Bindings.min(320, slot.widthProperty()));
        view.setFitHeight(152);
        view.setPreserveRatio(true);
        var text = Ui.label(caption, "muted");
        text.setWrapText(true);
        var column = new VBox(4, text, slot);
        column.setMinWidth(0);
        column.setPrefWidth(320);
        HBox.setHgrow(column, Priority.ALWAYS);
        return column;
    }

    private CompletionStage<Result<Map<Position, Image>>> pictures(PageLayout layout) {
        var profile = new PageRenderProfile(1200, 1700, 60, 20, 70, "#ffffff", 32, 150);
        return loader.load(entry.session(), layout, profile).thenApplyAsync(read -> {
            if (read.status() != Status.OK) return PageResults.copyFailure(read);
            var images = new EnumMap<Position, Image>(Position.class);
            for (var picture : read.value().images().entrySet()) {
                var bytes = new ByteArrayInputStream(picture.getValue().bytes());
                var image = new Image(bytes, 640, 360, true, true);
                if (image.isError()) return PageResults.failed(Code.RESOURCE_UNREADABLE, "画格图片损坏");
                images.put(picture.getKey(), image);
            }
            return PageResults.ok(Map.copyOf(images));
        });
    }

    private void act() {
        if (busy || closed) return;
        if (delivery.pending()) {
            if (history != null) confirmHistory();
            else if (delivery.displayed()) acknowledge();
            else if (delivery.terminal() != null && delivery.terminal().status() == Status.FAILED) reviewFailure();
            else receive(delivery.lookup(), true);
            return;
        }
        if (frozen == null) return;
        var state = shown.step().state();
        if (state == READY || state == BLOCKED || state == RUNNING) {
            run("正在核对页面步骤…", plans.startPage(entry), this::stage);
        } else {
            run("正在复验格位…", plans.read(entry), current -> {
                if (!matches(current) || !current.equals(shown) || current.step().state() != AWAITING_ACCEPTANCE) {
                    frozen = null;
                    message("步骤或原稿有变化，请重新核对");
                    return;
                }
                String warning = evidence == null ? "" : "已有同名页面。确认仍保留原名称并另存版本？\n";
                run("请确认页面新版本", host.confirm("保存换图结果", warning + summary + "\n保留页面历史与原有页序。"),
                        confirmed -> {
                            if (!confirmed) { message("已取消，未保存页面"); return; }
                            var write = new Write(entry.session(), new OperationId(UUID.randomUUID()), evidence,
                                    frozen.submitted(), entry.step());
                            run("正在记录原稿和步骤…", plans.pageWrites().record(current, write, frozen.swap()),
                                    ignored -> receive(tools.replacements().commit(entry.session(), draft, frozen,
                                            write.id(), write.step(), delivery, write.confirmed()), false));
                        });
            });
        }
    }

    private boolean matches(PlanContext current) {
        return entry.equals(current.entry()) && current.changes().equals(frozen.swap().selected())
                && current.target().linkRevision() == frozen.swap().linkRevision();
    }

    private void stage(PlanContext current) {
        if (!matches(current)) {
            frozen = null;
            message("格位或原稿已变化，请重新读取");
            return;
        }
        run("正在登记已预览的格位…", plans.pageReady(current), ready -> {
            if (ready.step().state() != AWAITING_ACCEPTANCE || !matches(ready)) {
                frozen = null;
                message("步骤已变化，请核对计划");
                return;
            }
            shown = ready;
            message("已开始，核对格位后可保存为新版本");
        });
    }

    private void receive(CompletionStage<Result<Receipt>> call, boolean lookup) {
        busy = true;
        message(lookup ? "正在核对原换图…" : "正在保存新页面版本…");
        call.whenCompleteAsync((reply, error) -> {
            if (closed) return;
            busy = false;
            if (error != null || reply == null || !delivery.pending()) {
                message(reply == null || reply.problem() == null ? "无法核实结果，请核对原操作" : reply.problem().message());
                return;
            }
            var result = delivery.accept(reply, lookup);
            if (result.status() == Status.UNKNOWN) { message(result.problem().message()); return; }
            if (result.status() == Status.FAILED) {
                frozen = null;
                reviewFailure();
                return;
            }
            if (result.status() == Status.OK) {
                frozen = null;
                message("已保存页面 V" + result.value().versions().getFirst().versionNumber() + "，可返回计划查看成果");
            } else {
                var problem = result.problem();
                boolean duplicate = result.status() == Status.CHECK && problem.code() == Code.DUPLICATE_NAME
                        && problem.evidence() != null && frozen != null;
                if (duplicate) evidence = problem.evidence();
                else frozen = null;
                message(problem.message());
            }
            acknowledge();
        }, Platform::runLater);
    }

    private void reviewFailure() {
        run("换图未保存，正在核对原操作和计划反馈…", delivery.reviewFailure(), review -> {
            var page = review.current().target();
            String name = page.name() + " · V" + page.info().versionNumber();
            if (!review.historical()) {
                message(name + " 换图未保存，计划步骤已受阻。请重新核对后续存。" + review.terminal().problem().message());
                acknowledge();
                return;
            }
            history = review;
            retryHistory = false;
            title.setText(name + "  /  原换图失败");
            var explanation = new Label(failureDescription(review));
            explanation.setId("plan-page-failure");
            explanation.setWrapText(true);
            headings.clear();
            previews.getChildren().setAll(explanation);
            message("请核对原换图的失败结果。" + review.terminal().problem().message());
        });
    }

    static String failureDescription(FailureReview review) {
        var page = review.current().target();
        return page.name() + " · V" + page.info().versionNumber() + " 的原换图未保存，未生成新的正式版本。\n"
                + "原计划已变化。确认后，这次失败将不再显示为待核对，不会修改当前计划或重新换图。\n"
                + "可返回计划查看当前步骤，或确认后重新核对页面。";
    }

    private void confirmHistory() {
        busy = true;
        message("正在复核原换图与计划记录…");
        plans.pageWrites().confirmHistory(history).whenCompleteAsync((ack, error) -> {
            if (closed) return;
            busy = false;
            if (error != null || ack == null || ack.status() != Status.OK) {
                retryHistory = true;
                message("尚未确认交付，请重试确认。" + (ack == null ? "" : ack.problem().message()));
                return;
            }
            delivery.clear();
            history = null;
            previews.getChildren().clear();
            message("原换图失败结果已确认，当前计划未修改。请重新核对页面。");
        }, Platform::runLater);
    }

    private void acknowledge() {
        busy = true;
        message(status.getText());
        delivery.acknowledge().whenCompleteAsync((ack, error) -> {
            if (closed) return;
            busy = false;
            if (!Boolean.TRUE.equals(ack)) { message("结果已显示，交付确认失败，请重试确认"); return; }
            delivery.clear();
            message(status.getText());
        }, Platform::runLater);
    }

    private <T> void run(String text, CompletionStage<Result<T>> call, Consumer<T> next) {
        busy = true;
        message(text);
        call.whenCompleteAsync((reply, error) -> {
            if (closed) return;
            busy = false;
            if (error != null || reply == null || reply.status() != Status.OK) {
                message(reply == null ? "暂时无法核对，请重新读取" : reply.problem().message());
            } else next.accept(reply.value());
        }, Platform::runLater);
    }

    private void message(String text) {
        status.setText(text);
        refresh.setDisable(busy || delivery.pending());
        action.setDisable(busy || !delivery.pending() && frozen == null);
        action.setText(history != null ? retryHistory ? "重试确认" : "确认失败结果"
                : delivery.pending() ? delivery.displayed() ? "重试确认" : "核对原换图"
                : frozen == null || shown.step().state() == READY ? "开始换图"
                : shown.step().state() == BLOCKED ? "核对后续存"
                : shown.step().state() == RUNNING ? "核对格位" : "保存新版本");
    }

    @Override public Location location() { return active; }
    @Override public Node content() { return root; }
    @Override public void activate(Location target) {
        if (closed || target.view() != View.PAGE || !entry.session().equals(target.session())
                || !Objects.equals(entry.exact(), target.exact()) || !Objects.equals(entry.plan(), target.plan())
                || !Objects.equals(entry.step(), target.step())) return;
        active = target;
        if (target.position() != null) locateSlot();
        else if (!busy && shown != null && evidence == null) load();
    }
    @Override public void deactivate() {}
    @Override public Set<TabAction> enabled() { return Set.of(); }
    // The selection is fixed by the plan. An unacknowledged write is checked by requestLeave.
    @Override public boolean dirty() { return false; }
    @Override public CompletionStage<Result<Unit>> execute(TabAction action) {
        return completedFuture(PageResults.failed(Code.INVALID_ARGUMENT, "请在计划换图页核对格位"));
    }
    @Override public CompletionStage<Result<Unit>> discardConfirmed() {
        return completedFuture(PageResults.failed(Code.STATE_CONFLICT, "原提交尚需核对"));
    }
    @Override public CompletionStage<Result<Leave>> requestLeave() {
        if (busy) return completedFuture(PageResults.ok(Leave.CANCEL));
        // A verified historical result is durable even if another tab has already confirmed it.
        if (!delivery.pending() || history != null) return completedFuture(PageResults.ok(Leave.CLEAN));
        busy = true;
        message(status.getText());
        return delivery.recorded().handleAsync((recorded, error) -> {
            busy = false;
            boolean safe = error == null && Boolean.TRUE.equals(recorded);
            if (!closed) message(safe ? status.getText() : "换图未决操作尚未落盘，请先核对");
            return PageResults.ok(safe ? Leave.CLEAN : Leave.CANCEL);
        }, Platform::runLater);
    }
    @Override public void close() {
        closed = true;
        delivery.detach();
        headings.clear();
        previews.getChildren().clear();
    }
}

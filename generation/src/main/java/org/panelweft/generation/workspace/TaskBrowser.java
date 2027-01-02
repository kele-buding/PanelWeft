package org.panelweft.generation.workspace;

import java.util.*;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.image.ImageView;
import org.panelweft.api.*;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.store.*;
import org.panelweft.ui.*;

final class TaskBrowser extends VBox {
    private record Row(GenerationStatus.Evidence evidence, String title, boolean pending) {
        TaskRecord task() { return evidence.task(); }
        CandidateRecord candidate() { return evidence.image(); }

        String summary(boolean live) {
            if (evidence.needsPlan()) return "候选已登记 · 核对计划步骤";
            return evidence.describe(live, null).message();
        }
    }
    private final GenerationWorkspace studio;
    private final TextField filter = new TextField();
    private final CheckBox showImages = new CheckBox("候选图库");
    private CompletionStage<Void> thumbnails = CompletableFuture.completedFuture(null);
    private boolean closed;
    private final ListView<Row> list = new ListView<>();
    private final Label status = StudioTab.wrap("");
    private List<Row> all = List.of();
    private int ticket;
    private final Runnable unsubscribe;

    TaskBrowser(GenerationWorkspace studio) {
        super(8);
        this.studio = studio;
        showImages.setId("candidate-gallery");
        showImages.selectedProperty().addListener((o, old, value) -> { apply(); list.refresh(); });
        filter.setId("task-filter");
        list.setId("task-rows");
        filter.setPromptText("分镜、目标、状态或任务号");
        filter.textProperty().addListener((o, old, text) -> apply());
        list.setPlaceholder(StudioTab.wrap("暂无匹配的生成记录"));
        list.setCellFactory(view -> new ListCell<>() {
            private int revision;

            @Override protected void updateItem(Row item, boolean empty) {
                int current = ++revision;
                super.updateItem(item, empty);
                setGraphic(null);
                if (empty || item == null) return;
                var task = item.task();
                var candidate = item.candidate();
                var title = StudioTab.wrap(item.title());
                title.getStyleClass().add("section");
                var text = new VBox(4, title, StudioTab.wrap(StudioTab.service(task.endpoint())),
                        StudioTab.wrap(item.summary(studio.jobs.running(task.taskId())) + " · 候选 " + task.availableCount()
                                + (item.pending() ? " · 有待核对事项" : "")),
                        StudioTab.wrap("创建 " + StudioTab.date(task.createdAt()) + "\n更新 " + StudioTab.date(task.updatedAt())));
                var buttons = new FlowPane(6, 4, Ui.button("详情", Icon.FILE, () ->
                        studio.host.open(studio.task(task.taskId(), null))));
                if (CandidateTab.registered(candidate)) {
                    buttons.getChildren().add(Ui.button("候选", Icon.IMAGE, () ->
                            studio.host.open(studio.task(task.taskId(), candidate.candidateId()))));
                }
                if (showImages.isSelected() && CandidateTab.registered(candidate)) {
                    var picture = new ImageView();
                    picture.setFitWidth(144);
                    picture.setFitHeight(100);
                    picture.setPreserveRatio(true);
                    var surface = new StackPane(StudioTab.wrap("读取中…"));
                    surface.setPrefSize(144, 100);
                    surface.getStyleClass().add("thumbnail-view");
                    buttons.getChildren().addFirst(surface);
                    // Candidates have no formal Ref. Use a sequential resource lease for visible cells only.
                    thumbnails = thumbnails.thenComposeAsync(ignored -> {
                        if (closed || revision != current) return CompletableFuture.completedFuture(null);
                        return Picture.read(studio, candidate.resourceId(), 288).thenAccept(image -> studio.runLater(() -> {
                            if (closed || revision != current) return;
                            if (image == null) surface.getChildren().setAll(StudioTab.wrap("缩略图暂不可用"));
                            else {
                                picture.setImage(image);
                                picture.getStyleClass().add("candidate-thumbnail");
                                surface.getChildren().setAll(picture);
                            }
                        }));
                    }, Platform::runLater).exceptionally(failure -> null);
                }
                text.getChildren().add(buttons);
                text.prefWidthProperty().bind(list.widthProperty().subtract(38));
                setGraphic(text);
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);
        getChildren().addAll(filter, showImages, list, status);
        unsubscribe = studio.listen(this::refresh);
        refresh();
    }

    static String state(TaskState state) {
        return switch (state) {
            case QUEUED -> "已排队";
            case RUNNING -> "处理中";
            case CANCELLING -> "正在取消";
            case CANCELLED -> "已取消";
            case SUCCEEDED -> "已生成";
            case FAILED -> "失败";
            case UNCERTAIN -> "待核对";
        };
    }

    void refresh() {
        if (closed) return;
        int stamp = ++ticket;
        status.setText("正在读取…");
        var repository = studio.repository;
        var session = studio.session;
        studio.transactions.read(session, () -> repository.listTasks(session).stream()
                .map(task -> new Row(new GenerationStatus.Evidence(task,
                        repository.findAttempt(session, task.taskId(), task.currentAttemptNo()),
                        repository.findCandidate(session, task.taskId(), task.currentAttemptNo(), 1)), "", false)).toList())
                .thenCompose(rows -> studio.projects.pending(Optional.of(session)).thenCompose(operations -> {
                    if (operations.status() != Status.OK)
                        return CompletableFuture.failedFuture(new IllegalStateException("待核对记录不可读"));
                    var pending = new HashSet<CandidateId>();
                    for (var item : operations.value()) if (item.candidate() != null) pending.add(item.candidate());
                    return captions(rows, pending);
                })).whenCompleteAsync((rows, error) -> {
                    if (closed || stamp != ticket) return;
                    if (error != null) { status.setText("读取失败，保留原列表，请刷新"); return; }
                    all = rows;
                    apply();
                }, studio::runLater);
    }

    private CompletionStage<List<Row>> captions(List<Row> rows, Set<CandidateId> pending) {
        var titles = new HashMap<Ref, String>();
        CompletionStage<Void> loading = CompletableFuture.completedFuture(null);
        var refs = new LinkedHashSet<Ref>();
        for (var row : rows) {
            refs.add(row.task().shot());
            if (row.task().originalFrame() != null) refs.add(row.task().originalFrame());
        }
        for (var ref : refs) {
            loading = loading.thenCompose(ignored -> studio.assets.detail(studio.query(), ref)
                    .thenAccept(result -> titles.put(ref, result.value() == null ? "版本不可用" : StudioTab.caption(result.value()))));
        }
        return loading.thenApply(ignored -> rows.stream().map(row -> new Row(row.evidence(),
                titles.get(row.task().shot()) + (row.task().originalFrame() == null ? "" :
                        " → " + titles.get(row.task().originalFrame())),
                row.task().state() == TaskState.UNCERTAIN || row.candidate() != null
                        && pending.contains(row.candidate().candidateId()))).toList());
    }

    private void apply() {
        var selected = list.getSelectionModel().getSelectedItem();
        var fragment = filter.getText().strip().toLowerCase(Locale.ROOT);
        list.getItems().setAll(all.stream()
                .filter(row -> !showImages.isSelected() || CandidateTab.registered(row.candidate()))
                .filter(row -> (row.title() + " " + state(row.task().state())
                + " " + row.task().state() + " " + row.task().taskId().value() + " "
                + row.summary(studio.jobs.running(row.task().taskId())) + " "
                + (row.pending() ? "待核对 " : "") + (row.candidate() == null ? "" : CandidateTab.state(row.candidate())))
                .toLowerCase(Locale.ROOT).contains(fragment)).toList());
        if (selected != null) list.getItems().stream().filter(row -> row.task().taskId().equals(selected.task().taskId()))
                .findFirst().ifPresentOrElse(list.getSelectionModel()::select, list.getSelectionModel()::clearSelection);
        status.setText(list.getItems().size() + " 条记录");
    }

    void close() { closed = true; ticket++; unsubscribe.run(); }
}

package org.panelweft.app;

import java.util.*;
import java.util.function.Consumer;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.JobView;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;

/** Window-local task progress and notices. The optional image strip belongs to its graph. */
final class BottomPanel extends BorderPane {
    private final ListView<JobView> jobs = new ListView<>();
    private final ListView<String> notices = new ListView<>();
    private final ToggleButton tasks = new ToggleButton("后台任务", Icon.CLOCK.node());
    private final ToggleButton log = new ToggleButton("通知", Icon.REVIEW.node());
    private final ToggleButton images = new ToggleButton("图片预览", Icon.IMAGE.node());
    private Node strip;
    private boolean records;

    BottomPanel(Consumer<JobView> cancel, java.util.function.Function<JobView, Runnable> details, Runnable hide) {
        tasks.setId("bottom-jobs");
        images.setId("bottom-images");
        log.setId("bottom-notices");
        var group = new ToggleGroup();
        group.getToggles().addAll(tasks, log, images);
        tasks.setOnAction(e -> tasks());
        log.setOnAction(e -> display(log, notices));
        images.setOnAction(e -> display(images, strip));
        images.managedProperty().bind(images.visibleProperty());
        images.setVisible(false);
        jobs.setId("bottom-job-list");
        jobs.setPlaceholder(Ui.label("当前没有后台任务", "muted"));
        notices.setPlaceholder(Ui.label("暂无通知", "muted"));
        jobs.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(JobView job, boolean empty) {
                super.updateItem(job, empty);
                setText(null);
                setGraphic(null);
                setTooltip(null);
                if (empty || job == null) return;
                var detail = describe(job);
                setText(detail);
                setTooltip(new Tooltip(detail));
                var open = details.apply(job);
                if (open != null) setGraphic(Ui.button("查看任务", Icon.CLOCK, open));
                else if (job.cancellable() && switch (job.state()) {
                    case QUEUED, RUNNING -> true;
                    default -> false;
                }) setGraphic(Ui.button("取消", Icon.CLOSE, () -> cancel.accept(job)));
            }
        });
        var bar = Ui.row(4, tasks, log, images, Ui.spacer(), Ui.icon(Icon.DOWN, "收起底部面板", hide));
        bar.getStyleClass().add("bottom-header");
        setTop(bar);
        setMinSize(0, 0);
        tasks();
        records = false;
    }

    void tasks() { display(tasks, jobs); }

    private void display(ToggleButton tab, Node content) {
        records = tab != images;
        tab.setSelected(true);
        setCenter(content);
    }

    void preview(Node strip) {
        this.strip = strip;
        images.setVisible(strip != null);
        if (!records && strip != null) display(images, strip);
        else if (images.isSelected() && strip == null) {
            tasks();
            records = false;
        }
    }

    void notice(String message) {
        if (message == null || message.isBlank()) return;
        var items = notices.getItems();
        items.addFirst(message);
        if (items.size() > 100) items.removeLast();
    }

    void update(JobView job) {
        var rows = jobs.getItems();
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).session().equals(job.session()) && rows.get(i).job().equals(job.job())) {
                rows.set(i, job);
                return;
            }
        }
        rows.add(job);
    }

    static String describe(JobView job) {
        var p = job.progress();
        return job.label() + " · " + switch (job.state()) {
            case QUEUED, RUNNING -> p.stage() + (p.total() == null ? "" : " " + p.completed() + "/" + p.total());
            case CANCELLING -> "正在取消";
            case CANCELLED -> "已取消";
            case COMPLETED -> Objects.requireNonNullElse(job.message(), "已完成");
            case FAILED -> job.message() == null ? "未完成，请核对" : job.message();
        };
    }

    void clear() {
        notices.getItems().clear();
        jobs.getItems().clear();
        tasks();
        records = false;
        preview(null);
    }
}

package org.panelweft.generation.workspace;

import javafx.scene.control.ProgressIndicator;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;
import org.panelweft.api.TaskId;
import org.panelweft.ui.*;

/** The task owns the response. Leaving this wait never cancels the original delivery. */
final class GenerationProgress implements AutoCloseable {
    private final GenerationTab owner;
    private final TaskId task;
    private final FlowPane row = new FlowPane(8, 4);
    private final Runnable unsubscribe;
    private int revision;
    private boolean stopped;

    GenerationProgress(GenerationTab owner, TaskId task) {
        this.owner = owner;
        this.task = task;
        var spinner = new ProgressIndicator();
        spinner.setMaxSize(18, 18);
        var track = owner.go("查看任务", Icon.CLOCK, owner.studio.task(task, null));
        track.setId("generation-track");
        var stop = Ui.button("停止等待", Icon.CLOSE, () -> {
            stopped = true;
            owner.message.setText("已停止等待。原任务仍在后台处理，远端可能已执行或计费，请勿重复提交。");
            row.getChildren().setAll(track);
        });
        stop.setId("generation-cancel");
        row.getChildren().setAll(spinner, StudioTab.wrap("任务 " + StudioTab.shortId(task.value())), track, stop);
        ((VBox) owner.root.getBottom()).getChildren().addFirst(row);
        unsubscribe = owner.studio.listen(this::refresh);
    }

    private void refresh() {
        if (stopped) return;
        int token = ++revision;
        var studio = owner.studio;
        studio.transactions.read(owner.at.session(),
                () -> studio.repository.findAttempt(owner.at.session(), task, 1)).thenAcceptAsync(attempt -> {
            if (token != revision || stopped || owner.closed || attempt == null) return;
            owner.message.setText(TaskHistory.outcome(attempt));
        }, studio::runLater);
    }

    @Override public void close() {
        stopped = true;
        unsubscribe.run();
        ((VBox) owner.root.getBottom()).getChildren().remove(row);
    }
}

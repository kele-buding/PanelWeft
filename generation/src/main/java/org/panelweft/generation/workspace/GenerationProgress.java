package org.panelweft.generation.workspace;

import javafx.scene.control.ProgressIndicator;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;
import org.panelweft.api.TaskId;
import org.panelweft.ui.*;

/** Only the foreground wait. Neither this control nor the tab owns the command. */
final class GenerationProgress implements AutoCloseable {
    private final VBox footer;
    private final FlowPane row = new FlowPane(8, 4);

    GenerationProgress(GenerationTab owner, TaskId task) {
        var spinner = new ProgressIndicator();
        spinner.setMaxSize(18, 18);
        var track = owner.go("查看任务", Icon.CLOCK, owner.studio.task(task, null));
        track.setId("generation-track");
        var background = Ui.button("转入后台", Icon.CLOCK, () -> owner.background(task));
        background.setId("generation-cancel");
        row.getChildren().setAll(spinner, StudioTab.wrap("任务 " + StudioTab.shortId(task.value())), track, background);
        row.setDisable(true); // No background handoff until a durable task actually exists.
        footer = (VBox) owner.root.getBottom();
        footer.getChildren().addFirst(row);
    }

    void admitted() { row.setDisable(false); }

    @Override public void close() { footer.getChildren().remove(row); }
}

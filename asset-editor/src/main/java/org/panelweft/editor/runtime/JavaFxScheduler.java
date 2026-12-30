package org.panelweft.editor.runtime;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.util.Duration;

/** Production scheduler. Only invoked on the JavaFX application thread. */
public final class JavaFxScheduler implements UiScheduler {
    @Override
    public void run(Runnable action) {
        Platform.runLater(action);
    }

    @Override
    public ScheduledHandle schedule(Runnable action, long delayMillis) {
        var timeline = new Timeline(new KeyFrame(Duration.millis(Math.max(0, delayMillis)), event -> action.run()));
        timeline.setCycleCount(1);
        timeline.play();
        return timeline::stop;
    }
}

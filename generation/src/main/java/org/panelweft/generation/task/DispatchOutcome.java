package org.panelweft.generation.task;

import java.util.List;
import java.util.Objects;

import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.provider.RawImage;
import org.panelweft.generation.provider.RemoteImage;

/**
 * Result of one dispatch. Images are only transported in memory to the next local-response
 * task; they do not make a candidate available and do not make the task SUCCEEDED.
 */
public record DispatchOutcome(TaskView view, List<RawImage> images,
                              List<RemoteImage> remoteImages) {
    public DispatchOutcome(TaskView view, List<RawImage> images) {
        this(view, images, List.of());
    }

    public DispatchOutcome {
        Objects.requireNonNull(view, "view");
        images = List.copyOf(images);
        remoteImages = List.copyOf(remoteImages);
    }

    @Override
    public String toString() {
        return "DispatchOutcome[redacted]";
    }
}

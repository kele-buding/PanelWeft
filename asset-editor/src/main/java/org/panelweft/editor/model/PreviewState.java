package org.panelweft.editor.model;

import java.util.Objects;
import org.panelweft.api.ImageInfo;

/**
 * One preview request state. {@code image} is produced by the configured decoder on the
 * background completion path (never on the FX thread); a failed preview never falls back
 * to a cached image.
 */
public record PreviewState(Phase phase, ImageInfo info, Object image, String message,
                           boolean retryable, boolean damaged) {
    public enum Phase { LOADING, READY, FAILED, BUSY }

    public PreviewState {
        Objects.requireNonNull(phase, "phase");
        message = message == null ? "" : message;
    }

    public static PreviewState loading() {
        return new PreviewState(Phase.LOADING, null, null, "正在读取图片…", false, false);
    }

    public static PreviewState ready(ImageInfo info, Object image) {
        return new PreviewState(Phase.READY, info, image, "", false, false);
    }

    public static PreviewState failed(ImageInfo info, String message, boolean retryable, boolean damaged) {
        return new PreviewState(Phase.FAILED, info, null, message, retryable, damaged);
    }

    public static PreviewState busy(String message) {
        return new PreviewState(Phase.BUSY, null, null, message, true, false);
    }

    public boolean isReady() { return phase == Phase.READY; }
    public boolean isLoading() { return phase == Phase.LOADING; }
    public boolean isRetryable() { return retryable; }
    public boolean isDamaged() { return damaged; }
}

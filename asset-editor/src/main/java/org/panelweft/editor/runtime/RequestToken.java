package org.panelweft.editor.runtime;

/** Monotonic generation for a single view/selection; stale callbacks are dropped. */
public final class RequestToken {
    private long generation;

    public long next() {
        return ++generation;
    }

    public long current() {
        return generation;
    }

    public boolean accepts(long token) {
        return token == generation;
    }

    public void invalidate() {
        generation++;
    }
}

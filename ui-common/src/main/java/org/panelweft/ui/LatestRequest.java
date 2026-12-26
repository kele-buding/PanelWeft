package org.panelweft.ui;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.panelweft.api.Query;
import org.panelweft.api.Session;

/**
 * Per-view, per-operation request guard. The session supplier must be thread-safe.
 * Start/invalidate on the UI thread. The discard callback releases stale handles
 * and must be safe to call on either thread.
 */
public final class LatestRequest {
    private final Supplier<Optional<Session>> current;
    private final Executor ui;
    private volatile UUID latest;

    public LatestRequest(Supplier<Optional<Session>> current, Executor ui) {
        this.current = current;
        this.ui = ui;
    }

    public Query start(Session session) {
        latest = UUID.randomUUID();
        return new Query(session, latest);
    }

    public void invalidate() {
        latest = null;
    }

    public boolean accepts(Query request) {
        return request.request().equals(latest) && current.get().filter(request.session()::equals).isPresent();
    }

    public <T> void deliver(Query request, T value, Consumer<T> render, Consumer<T> discard) {
        if (!accepts(request)) {
            discard.accept(value);
            return;
        }
        ui.execute(() -> (accepts(request) ? render : discard).accept(value));
    }
}

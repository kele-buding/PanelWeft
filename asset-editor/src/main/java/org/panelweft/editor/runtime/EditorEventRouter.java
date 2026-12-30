package org.panelweft.editor.runtime;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.panelweft.api.Event;
import org.panelweft.api.EventBus;
import org.panelweft.api.Session;
import org.panelweft.api.Subscription;
import org.panelweft.api.Topic;

/**
 * Session-scoped event subscription for one tab. Events are de-duplicated by id,
 * dropped for other sessions or after close, and delivered on the UI thread.
 * The router only triggers re-reads; it never publishes or redoes writes.
 */
public final class EditorEventRouter implements AutoCloseable {
    private static final int SEEN_LIMIT = 256;
    private final EventBus events;
    private final UiScheduler ui;
    private final Set<UUID> seen = new LinkedHashSet<>();
    private Subscription subscription;
    private Session session;
    private Consumer<Event> handler;
    private volatile boolean closed;

    public EditorEventRouter(EventBus events, UiScheduler ui) {
        this.events = Objects.requireNonNull(events, "events");
        this.ui = Objects.requireNonNull(ui, "ui");
    }

    public void bind(Session session, Set<Topic> topics, Consumer<Event> handler) {
        if (closed) throw new IllegalStateException("事件路由已关闭");
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(handler, "handler");
        if (topics == null || topics.isEmpty()) throw new IllegalArgumentException("missing topics");
        closeSubscription();
        this.session = session;
        this.handler = handler;
        this.subscription = events.subscribe(Optional.of(session), Set.copyOf(topics), this::onEvent);
    }

    private void onEvent(Event event) {
        if (closed || event == null || session == null || !session.equals(event.session())) return;
        ui.run(() -> {
            if (closed || !session.equals(event.session())) return;
            synchronized (seen) {
                if (!seen.add(event.id())) return;
                while (seen.size() > SEEN_LIMIT) seen.remove(seen.iterator().next());
            }
            handler.accept(event);
        });
    }

    private void closeSubscription() {
        if (subscription != null) {
            subscription.close();
            subscription = null;
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        closeSubscription();
        synchronized (seen) {
            seen.clear();
        }
    }
}

package org.panelweft.app;

import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.panelweft.api.*;

/** The runtime alone changes the event scope. No callbacks run under its lock. */
final class SessionEventBus implements EventBus, AutoCloseable {
    private static final Set<Topic> LIFECYCLE = Set.of(Topic.PROJECT_OPENED, Topic.PROJECT_CLOSED);
    private final ExecutorService dispatcher = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("panelweft-events").factory());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Set<UUID> seen = new HashSet<>();
    private volatile Session active;
    private boolean closed;

    private final class Listener implements Subscription {
        private final Optional<Session> scope;
        private final Set<Topic> topics;
        private final Consumer<Event> consumer;
        private volatile boolean removed;

        Listener(Optional<Session> scope, Set<Topic> topics, Consumer<Event> consumer) {
            this.scope = scope;
            this.topics = topics;
            this.consumer = consumer;
        }

        void deliver(Event event) {
            if (removed || scope.isPresent() && !scope.get().equals(active)) return;
            try {
                consumer.accept(event);
            } catch (RuntimeException ignored) {
                // An observer's exception may carry user content. Never log it or fail a write.
            }
        }

        @Override public void close() {
            removed = true;
            listeners.remove(this);
        }
    }

    @Override public synchronized Subscription subscribe(Optional<Session> scope, Set<Topic> topics,
                                                          Consumer<Event> consumer) {
        if (closed || topics.isEmpty() || scope.isEmpty() && !LIFECYCLE.containsAll(topics)
                || scope.isPresent() && !scope.get().equals(active)) {
            throw new IllegalArgumentException("Invalid subscription scope");
        }
        var listener = new Listener(scope, Set.copyOf(topics), consumer);
        listeners.add(listener);
        return listener;
    }

    synchronized void change(Session next) {
        if (active != null) {
            listeners.stream().filter(l -> l.scope.isPresent()).forEach(Listener::close);
            lifecycle(Topic.PROJECT_CLOSED);
        }
        seen.clear();
        active = next;
        if (next != null) lifecycle(Topic.PROJECT_OPENED);
    }

    private void lifecycle(Topic topic) {
        publish(new Event(UUID.randomUUID(), active, topic, Instant.now(), null, null, null, null, null));
    }

    @Override public synchronized void publish(Event event) {
        if (closed || !event.session().equals(active) || !seen.add(event.id())) return;
        for (var listener : listeners) {
            if (listener.topics.contains(event.topic())) dispatcher.execute(() -> listener.deliver(event));
        }
    }

    @Override public synchronized void close() {
        closed = true;
        listeners.forEach(Listener::close);
        dispatcher.shutdown();
        active = null;
        seen.clear();
    }
}

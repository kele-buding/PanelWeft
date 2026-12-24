package org.panelweft.api;

import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

public interface EventBus {
    Subscription subscribe(Optional<Session> session, Set<Topic> topics, Consumer<Event> consumer);
    void publish(Event fact);
}

package org.panelweft.app;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.panelweft.api.*;
import org.panelweft.ui.LatestRequest;

/** One independent read on the application thread. Replacement invalidates even already queued callbacks. */
final class EvidenceRead {
    private final Session session;
    private final LatestRequest latest;
    private Future<?> pending;

    EvidenceRead(Session session, Supplier<Optional<Session>> current, Executor ui) {
        this.session = session;
        this.latest = new LatestRequest(current, ui);
    }

    void invalidate() {
        latest.invalidate();
        if (pending != null) pending.cancel(false);
        pending = null;
    }

    <T> void start(Function<Query, CompletionStage<Result<T>>> fetch, Consumer<T> accept, Consumer<Code> fail) {
        invalidate();
        var token = latest.start(session);
        CompletionStage<Result<T>> source;
        try {
            source = fetch.apply(token);
        } catch (RuntimeException error) {
            fail.accept(Code.PERSISTENCE_ERROR);
            return;
        }
        // A minimal CompletionStage can implement Future while rejecting cancel(). Cancel only its view.
        pending = source.toCompletableFuture();
        source.whenComplete((result, error) -> latest.deliver(token, result, answer -> {
            pending = null;
            if (error instanceof CancellationException) fail.accept(Code.CANCELLED);
            else if (error != null || answer == null) fail.accept(Code.PERSISTENCE_ERROR);
            else if (answer.status() != Status.OK) fail.accept(answer.problem().code());
            else accept.accept(answer.value());
        }, ignored -> {}));
    }
}

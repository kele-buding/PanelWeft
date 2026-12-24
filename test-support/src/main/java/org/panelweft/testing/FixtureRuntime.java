package org.panelweft.testing;

import org.panelweft.api.*;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.panelweft.testing.FixtureState.*;

/** Serial event dispatch and cooperative jobs. A test can hold work with its own future. */
final class FixtureRuntime implements EventBus, TaskManager {
    private static final System.Logger LOG = System.getLogger(FixtureRuntime.class.getName());

    private final FixtureState state;
    private final Map<UUID, Event> events = new LinkedHashMap<>();
    private final Map<UUID, Consumer<Event>> listeners = new LinkedHashMap<>();
    private final Map<UUID, LocalJob<?>> jobs = new LinkedHashMap<>();

    FixtureRuntime(FixtureState state) {
        this.state = state;
    }

    void clear() {
        events.clear();
        listeners.clear();
        jobs.values().forEach(job -> job.finish(fail(Code.SESSION_INVALID)));
        jobs.clear();
    }

    List<Event> events(Session session) {
        return events.values().stream().filter(event -> event.session().equals(session)).toList();
    }

    @Override
    public Subscription subscribe(Optional<Session> session, Set<Topic> topics, Consumer<Event> consumer) {
        Set<Topic> selected = Set.copyOf(topics);
        if (selected.isEmpty() || session.isEmpty()
                && !Set.of(Topic.PROJECT_OPENED, Topic.PROJECT_CLOSED).containsAll(selected)) {
            throw new IllegalArgumentException("Select session-scoped topics or project lifecycle events");
        }
        UUID id = UUID.randomUUID();
        listeners.put(id, event -> {
            if (selected.contains(event.topic()) && session.map(event.session()::equals).orElse(true)) {
                consumer.accept(event);
            }
        });
        return () -> listeners.remove(id);
    }

    @Override
    public void publish(Event fact) {
        if (!state.session.equals(fact.session()) || events.putIfAbsent(fact.id(), fact) != null) return;
        AssertionError assertion = null;
        for (UUID id : List.copyOf(listeners.keySet())) {
            Consumer<Event> listener = listeners.get(id);
            if (listener == null) continue; // An earlier callback closed this subscription.
            try {
                listener.accept(fact);
            } catch (RuntimeException failure) {
                // Callback messages and stacks may contain private data.
                LOG.log(System.Logger.Level.WARNING, "Subscriber {0} failed for event {1}", id, fact.id());
            } catch (AssertionError failure) {
                // Finish delivering this event, then fail the test.
                if (assertion == null) assertion = failure;
                else if (assertion != failure) assertion.addSuppressed(failure);
            }
        }
        if (assertion != null) throw assertion;
    }

    @Override
    public <T> Job<T> submit(Session session, String label, boolean cancellable,
                              Function<JobControl, CompletionStage<Result<T>>> work) {
        LocalJob<T> job = new LocalJob<>(session, label, cancellable);
        if (!state.session.equals(session)) {
            job.finish(fail(Code.SESSION_INVALID));
            return job;
        }
        jobs.put(job.id(), job);
        try {
            work.apply(job).whenComplete((value, failure) ->
                    job.finish(failure == null && value != null ? value : fail(Code.INTERNAL)));
        } catch (RuntimeException failure) {
            job.finish(fail(Code.INTERNAL));
        }
        return job;
    }

    @Override
    public CompletionStage<Result<List<JobView>>> jobs(Query query) {
        if (!state.session.equals(query.session())) return done(fail(Code.SESSION_INVALID));
        return done(ok(jobs.values().stream().map(LocalJob::view).toList()));
    }

    @Override
    public CompletionStage<Result<JobView>> cancel(Session session, UUID job) {
        if (!state.session.equals(session)) return done(fail(Code.SESSION_INVALID));
        LocalJob<?> running = jobs.get(job);
        return done(running == null ? fail(Code.STATE_CONFLICT) : running.cancel());
    }

    private static final class LocalJob<T> implements Job<T>, JobControl {
        private final UUID id = UUID.randomUUID();
        private final Session session;
        private final String label;
        private final boolean cancellable;
        private final CompletableFuture<Result<T>> result = new CompletableFuture<>();
        private Progress progress = new Progress("running", 0, null);
        private JobState status = JobState.RUNNING;

        LocalJob(Session session, String label, boolean cancellable) {
            if (label.isBlank()) throw new IllegalArgumentException("Missing job label");
            this.session = session;
            this.label = label;
            this.cancellable = cancellable;
        }

        @Override public UUID id() { return id; }
        @Override public CompletionStage<Result<T>> completion() { return result.minimalCompletionStage(); }
        @Override public synchronized boolean cancellationRequested() { return status == JobState.CANCELLING; }

        @Override
        public synchronized void report(Progress update) {
            if (!result.isDone()) progress = Objects.requireNonNull(update);
        }

        synchronized Result<JobView> cancel() {
            if (!result.isDone()) {
                if (!cancellable) return fail(Code.STATE_CONFLICT);
                status = JobState.CANCELLING;
            }
            return ok(view());
        }

        synchronized JobView view() {
            return new JobView(id, session, label, status, progress, cancellable && !result.isDone(), null);
        }

        synchronized void finish(Result<T> outcome) {
            if (result.isDone()) return;
            if (outcome.status() == Status.OK) status = JobState.COMPLETED;
            else status = outcome.problem().code() == Code.CANCELLED ? JobState.CANCELLED : JobState.FAILED;
            result.complete(outcome);
        }
    }
}

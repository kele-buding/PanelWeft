package org.panelweft.app;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.panelweft.api.Code;
import org.panelweft.api.Job;
import org.panelweft.api.JobControl;
import org.panelweft.api.JobState;
import org.panelweft.api.JobView;
import org.panelweft.api.Progress;
import org.panelweft.api.Query;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TaskManager;

/** Local work only. A cancelled job is not evidence that an external request was cancelled. */
final class LocalTaskManager implements TaskManager, AutoCloseable {
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().daemon().name("panelweft-job-", 1).factory());
    private final Map<UUID, Entry<?>> entries = new LinkedHashMap<>();
    private final Supplier<Optional<Session>> current;
    private final Executor ui;
    private final Consumer<JobView> display;
    private boolean paused;

    LocalTaskManager(Supplier<Optional<Session>> current, Executor ui, Consumer<JobView> display) {
        this.current = current;
        this.ui = ui;
        this.display = display;
    }

    @Override public synchronized <T> Job<T> submit(Session session, String label, boolean cancellable,
                                                    Function<JobControl, CompletionStage<Result<T>>> work) {
        var job = new Entry<T>(session, label, cancellable);
        if (!active(session)) job.result.complete(Feedback.failed(Code.SESSION_INVALID));
        else if (label == null || label.isBlank() || work == null) job.result.complete(Feedback.failed(Code.INVALID_ARGUMENT));
        else if (paused || pool.getQueue().remainingCapacity() == 0) job.result.complete(Feedback.failed(Code.RESOURCE_BUSY));
        else {
            entries.put(job.id, job);
            pool.execute(() -> job.run(work));
            job.changed();
        }
        return job;
    }

    private boolean active(Session session) {
        return !pool.isShutdown() && current.get().filter(s -> s.equals(session)).isPresent();
    }

    @Override public synchronized CompletionStage<Result<List<JobView>>> jobs(Query query) {
        if (!active(query.session())) return CompletableFuture.completedFuture(Feedback.failed(Code.SESSION_INVALID));
        return FxWorkbench.success(entries.values().stream().filter(e -> e.session.equals(query.session()))
                .map(Entry::view).toList());
    }

    @Override public CompletionStage<Result<JobView>> cancel(Session session, UUID id) {
        Entry<?> job;
        JobView view;
        boolean withdrawn = false;
        synchronized (this) {
            job = entries.get(id);
            if (!active(session)) return CompletableFuture.completedFuture(Feedback.failed(Code.SESSION_INVALID));
            if (job == null || !session.equals(job.session) || !job.finished() && !job.cancellable) {
                return CompletableFuture.completedFuture(Feedback.failed(Code.STATE_CONFLICT));
            }
            if (job.state == JobState.QUEUED || job.state == JobState.RUNNING) {
                job.cancel = true;
                withdrawn = job.state == JobState.QUEUED;
                job.state = withdrawn ? JobState.CANCELLED : JobState.CANCELLING;
                job.changed();
            }
            view = job.view();
        }
        if (withdrawn) job.result.complete(Feedback.failed(Code.CANCELLED));
        return FxWorkbench.success(view);
    }

    synchronized boolean idle() {
        return entries.values().stream().allMatch(e -> e.result.isDone());
    }

    synchronized boolean pauseIfIdle() {
        if (!idle()) return false;
        paused = true;
        return true;
    }

    synchronized void resume() {
        entries.values().removeIf(e -> !active(e.session));
        paused = false;
    }

    @Override public synchronized void close() {
        pool.shutdown();
        entries.clear();
    }

    private final class Entry<T> implements Job<T>, JobControl {
        private final UUID id = UUID.randomUUID();
        private final Session session;
        private final String label;
        private final boolean cancellable;
        private final CompletableFuture<Result<T>> result = new CompletableFuture<>();
        private final CompletionStage<Result<T>> completion = result.minimalCompletionStage();
        private JobState state = JobState.QUEUED;
        private Progress progress = new Progress("等待执行", 0, null);
        private volatile boolean cancel;
        private boolean queuedUpdate;
        private String message;

        Entry(Session session, String label, boolean cancellable) {
            this.session = session;
            this.label = label;
            this.cancellable = cancellable;
        }

        @Override public UUID id() { return id; }
        @Override public CompletionStage<Result<T>> completion() { return completion; }
        @Override public boolean cancellationRequested() { return cancel; }

        private boolean finished() {
            return state == JobState.COMPLETED || state == JobState.FAILED || state == JobState.CANCELLED;
        }

        private JobView view() {
            return new JobView(id, session, label, state, progress, cancellable, message);
        }

        private void run(Function<JobControl, CompletionStage<Result<T>>> work) {
            synchronized (LocalTaskManager.this) {
                if (finished()) return;
                if (!active(session)) {
                    finish(Feedback.failed(Code.SESSION_INVALID));
                    return;
                }
                state = JobState.RUNNING;
                progress = new Progress("执行中", 0, null);
                changed();
            }
            try {
                work.apply(this).whenComplete((outcome, error) ->
                        finish(error == null && outcome != null ? outcome : Feedback.failed(Code.INTERNAL)));
            } catch (RuntimeException error) {
                finish(Feedback.failed(Code.INTERNAL));
            }
        }

        private void finish(Result<T> outcome) {
            synchronized (LocalTaskManager.this) {
                if (finished()) return;
                if (outcome.status() == Status.OK) state = JobState.COMPLETED;
                else {
                    var code = outcome.problem().code();
                    state = code == Code.CANCELLED ? JobState.CANCELLED : JobState.FAILED;
                    message = Feedback.describe(code);
                }
                changed();
            }
            result.complete(outcome);
        }

        @Override public void report(Progress value) {
            synchronized (LocalTaskManager.this) {
                if (finished() || !active(session)) return;
                progress = value;
                changed();
            }
        }

        // Keep at most one UI callback in the queue per job, even during rapid progress reports.
        private void changed() {
            if (queuedUpdate || !active(session)) return;
            queuedUpdate = true;
            ui.execute(() -> {
                JobView snapshot;
                synchronized (LocalTaskManager.this) {
                    queuedUpdate = false;
                    if (!active(session)) return;
                    snapshot = view();
                }
                display.accept(snapshot);
            });
        }
    }
}

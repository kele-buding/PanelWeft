package org.panelweft.generation.workspace;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.panelweft.api.*;
import org.panelweft.ui.Workbench;

/** FX-owned, one per project session. A tab can unsubscribe without owning or cancelling
 * the command. Neither completion nor a delayed invalidation supplies business state. */
final class GenerationJobs implements AutoCloseable {
    record Update(GenerationStatus status, boolean active, boolean missing) {}
    private static final class Entry {
        long ticket;
        UUID step;
        JobView published;
        String name;
        String admissionError;
        boolean notify;
    }

    private final Session session;
    private final Workbench host;
    private final BiFunction<TaskId, Boolean, CompletionStage<GenerationStatus>> read;
    private final Executor fx;
    private final Runnable refresh;
    private final Map<TaskId, Entry> entries = new HashMap<>();
    private final Map<Consumer<Update>, TaskId> watchers = new LinkedHashMap<>();
    private volatile TaskId active;
    private boolean closed;

    GenerationJobs(Session session, Workbench host, BiFunction<TaskId, Boolean, CompletionStage<GenerationStatus>> read,
                   Executor fx, Runnable refresh) {
        this.session = session;
        this.host = host;
        this.read = read;
        this.fx = fx;
        this.refresh = refresh;
    }

    boolean running() { return active != null; }
    boolean running(TaskId task) { return task.equals(active); }
    boolean owns(JobView job) {
        return session.equals(job.session()) && entries.containsKey(new TaskId(job.job()));
    }

    Runnable watch(TaskId id, Consumer<Update> listener) {
        watchers.put(listener, id);
        return () -> watchers.remove(listener);
    }

    void background(TaskId id) {
        var entry = entries.get(id);
        if (entry != null) entry.notify = true;
    }

    <T> CompletionStage<Result<T>> execute(TaskId id, String name, Supplier<CompletionStage<Result<T>>> work) {
        if (closed || running()) {
            var problem = new Problem(Code.RESOURCE_BUSY, "已有生成任务正在执行，请在生成记录中查看进度",
                    null, UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null);
            return CompletableFuture.completedFuture(new Result<>(Status.FAILED, null, problem));
        }
        active = id;
        var entry = entries.computeIfAbsent(id, ignored -> new Entry());
        if (name != null) entry.name = name;
        ++entry.ticket;
        if (entry.published != null) reload(id);
        // The command spans plan guards, I/O, registration and feedback, including the gaps
        // between LocalGeneration operations. A cancelled waiter cannot release the slot.
        return CompletableFuture.completedFuture(id).thenCompose(ignored -> work.get())
                .whenCompleteAsync((reply, error) -> {
                    if (closed) return;
                    active = null;
                    var problem = reply == null ? null : reply.problem();
                    TaskId original = original(id, problem);
                    if (!id.equals(original)) {
                        entries.remove(id);
                        watchers.replaceAll((listener, watched) -> watched.equals(id) ? original : watched);
                        var prior = entries.computeIfAbsent(original, ignored -> new Entry());
                        prior.notify |= entry.notify;
                        if (prior.name == null) prior.name = name;
                    }
                    if (problem != null && id.equals(original) && entry.published == null)
                        entry.admissionError = problem.message();
                    reload(original);
                    refresh.run();
                }, fx).minimalCompletionStage();
    }

    private static TaskId original(TaskId submitted, Problem problem) {
        if (problem != null && problem.code() == Code.STATE_CONFLICT && problem.location() != null
                && problem.location().length() == 36) {
            try { return new TaskId(UUID.fromString(problem.location())); }
            catch (IllegalArgumentException ignored) { /* A field location is not a task. */ }
        }
        return submitted;
    }

    void changed(Event change) {
        if (closed || !session.equals(change.session())) return;
        if (change.task() != null) reload(change.task());
        else if (change.topic() == Topic.STEP_CHANGED) {
            entries.forEach((id, entry) -> {
                if (change.subject().equals(entry.step)) reload(id);
            });
        }
    }

    void reload(TaskId id) {
        if (closed) return;
        var entry = entries.computeIfAbsent(id, ignored -> new Entry());
        long ticket = ++entry.ticket;
        boolean live = running(id);
        CompletableFuture.completedFuture(id).thenCompose(task -> read.apply(task, live))
                .whenCompleteAsync((snapshot, error) -> {
                    if (closed || entries.get(id) != entry || entry.ticket != ticket) return;
                    if (snapshot == null && live && entry.published == null) return;
                    // A rejected preview has no task row. Do not invent a second job for it.
                    boolean missing = snapshot == null && error == null && entry.published == null;
                    var current = snapshot != null ? snapshot : new GenerationStatus(id, entry.step, null,
                            JobState.QUEUED, missing && entry.admissionError != null ? entry.admissionError :
                            "状态无法确认，请重新读取原任务");
                    entry.step = current.step();
                    entry.admissionError = null;
                    String label = "生成 · " + (entry.name == null ? "" : entry.name + " · ")
                            + StudioTab.shortId(id.value());
                    var view = new JobView(id.value(), session, label, current.state(),
                            new Progress(current.message(), 0, null), false, current.message());
                    if (missing) entries.remove(id);
                    else if (!view.equals(entry.published)) {
                        entry.published = view;
                        host.showJob(view);
                    }
                    if (!live && entry.notify) {
                        entry.notify = false;
                        host.notifyUser(label + " · " + current.message(), Optional.empty());
                    }
                    for (var observer : List.copyOf(watchers.keySet())) {
                        if (id.equals(watchers.get(observer))) observer.accept(new Update(current, live, missing));
                    }
                }, fx);
    }

    @Override public void close() {
        closed = true;
        entries.clear();
        watchers.clear();
    }
}

package org.panelweft.generation.workspace;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.ui.Workbench;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

/** Explicitly release reads out of order. No toolkit, timers or running network requests. */
class GenerationJobsTest {
    private final Session session = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
    private final TaskId id = new TaskId(randomUUID());
    private final List<JobView> rows = new ArrayList<>();
    private final List<String> notices = new ArrayList<>();
    private final List<GenerationJobs.Update> page = new ArrayList<>();
    private final Workbench host = (Workbench) Proxy.newProxyInstance(Workbench.class.getClassLoader(),
            new Class<?>[]{Workbench.class}, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "showJob" -> rows.add((JobView) args[0]);
                    case "notifyUser" -> notices.add((String) args[0]);
                    default -> throw new AssertionError(method);
                }
                return null;
            });

    private record Read(TaskId id, boolean live, CompletableFuture<GenerationStatus> result) {
        void finish(JobState state, String message) {
            result.complete(new GenerationStatus(id, null, null, state, message));
        }
    }
    private final List<Read> reads = new ArrayList<>();
    private final GenerationJobs jobs = new GenerationJobs(session, host, (task, live) -> {
        var next = new Read(task, live, new CompletableFuture<>());
        reads.add(next);
        return next.result();
    }, Runnable::run, () -> {});

    private Event change(Session owner) {
        return new Event(randomUUID(), owner, Topic.TASK_CHANGED, Instant.now(), null, null, null, id, null);
    }

    @Test void lateFailureReadCannotReplaceRegistrationOrReopenItsAction() {
        jobs.watch(id, page::add);
        jobs.reload(id);
        jobs.changed(change(session));
        reads.getLast().finish(JobState.COMPLETED, "候选已登记");
        reads.getFirst().finish(JobState.QUEUED, "恢复下载");
        jobs.changed(change(session));
        reads.getLast().finish(JobState.COMPLETED, "候选已登记");
        assertEquals(List.of(JobState.COMPLETED), rows.stream().map(JobView::state).toList());
        assertEquals(id.value(), rows.getFirst().job());
        assertEquals(2, page.size());
        assertTrue(page.stream().allMatch(update -> update.status().state() == JobState.COMPLETED));
    }

    @Test void backgroundFinishAfterUnsubscribeNotifiesExactlyOnceAndStillOwnsTheCommand() {
        var release = jobs.watch(id, page::add);
        var command = new CompletableFuture<Result<Unit>>();
        var waiter = jobs.execute(id, "回声", () -> command);
        jobs.changed(change(session));
        reads.getFirst().finish(JobState.RUNNING, "等待模型响应");
        jobs.background(id);
        jobs.background(id);
        release.run();
        waiter.toCompletableFuture().cancel(true);
        var other = new AtomicInteger();
        var denied = jobs.execute(new TaskId(randomUUID()), "重复", () -> {
            other.incrementAndGet();
            return command;
        }).toCompletableFuture().join();
        assertEquals(Code.RESOURCE_BUSY, denied.problem().code());
        assertEquals(0, other.get());
        assertTrue(jobs.running());
        command.complete(new Result<>(Status.OK, Unit.DONE, null));
        assertFalse(jobs.running());
        assertFalse(reads.getLast().live());
        jobs.changed(change(session));
        reads.getLast().finish(JobState.COMPLETED, "候选已登记");
        reads.get(1).finish(JobState.RUNNING, "下载中");
        assertEquals(1, notices.size());
        assertTrue(notices.getFirst().contains("候选已登记"));
        assertEquals(1, page.size());
        assertTrue(page.getFirst().active());
        assertEquals(JobState.COMPLETED, rows.getLast().state());
        assertTrue(jobs.owns(rows.getLast()));
    }

    @Test void conflictReadsOriginalOnlyAndDoesNotInventASecondRow() {
        var attempted = new TaskId(randomUUID());
        var reason = new Problem(Code.STATE_CONFLICT, "请核对原任务", id.value().toString(),
                randomUUID(), List.of(), List.of(), List.of(), List.of(), null);
        var response = new CompletableFuture<Result<Unit>>();
        jobs.watch(attempted, page::add);
        jobs.execute(attempted, "相同请求", () -> response);
        jobs.reload(attempted);
        response.complete(new Result<>(Status.FAILED, null, reason));
        assertEquals(id, reads.getLast().id());
        reads.getFirst().finish(JobState.FAILED, "已过期的尝试");
        reads.getLast().finish(JobState.QUEUED, "结果未知，请核对原任务");
        assertEquals(List.of(id.value()), rows.stream().map(JobView::job).toList());
        assertEquals(id, page.getFirst().status().task());
        assertEquals(JobState.QUEUED, rows.getFirst().state());
    }

    @Test void rejectedAdmissionSurvivesALaterInvalidationWithoutANonexistentJob() {
        var reason = new Problem(Code.STALE_QUERY, "请重新预览", null,
                randomUUID(), List.of(), List.of(), List.of(), List.of(), null);
        jobs.watch(id, page::add);
        jobs.execute(id, "回声", () -> CompletableFuture.completedFuture(new Result<Unit>(Status.FAILED, null, reason)));
        jobs.changed(change(session));
        reads.getLast().result().complete(null);
        reads.getFirst().result().complete(null);
        assertTrue(rows.isEmpty());
        assertEquals(1, page.size());
        assertTrue(page.getFirst().missing());
        assertEquals("请重新预览", page.getFirst().status().message());
    }

    @Test void sessionBoundaryAndWorkspaceReleaseDropOutstandingReads() {
        jobs.watch(id, page::add);
        jobs.changed(change(new Session(session.project(), new SessionId(randomUUID()))));
        jobs.changed(change(new Session(new ProjectId(randomUUID()), session.id())));
        assertTrue(reads.isEmpty());
        jobs.changed(change(session));
        jobs.close();
        reads.getFirst().finish(JobState.COMPLETED, "已采用");
        jobs.changed(change(session));
        assertEquals(1, reads.size());
        assertTrue(page.isEmpty() && rows.isEmpty());
    }

    @Test void unreadableRefreshRevokesReviewInsteadOfLeavingAnOldAction() {
        jobs.watch(id, page::add);
        jobs.reload(id);
        reads.getLast().finish(JobState.COMPLETED, "候选已登记");
        jobs.reload(id);
        reads.getLast().result().completeExceptionally(new IllegalStateException());
        assertEquals(JobState.QUEUED, rows.getLast().state());
        assertFalse(page.getLast().missing());
        assertNull(page.getLast().status().candidate());
        assertTrue(page.getLast().status().message().contains("重新读取原任务"));
    }
}

package org.panelweft.app;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.panelweft.api.*;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class LocalTaskManagerTest {
    private final Session session = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
    private final Query query = new Query(session, randomUUID());
    private final AtomicReference<Session> current = new AtomicReference<>(session);
    private final ConcurrentLinkedQueue<Runnable> ui = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<JobView> displayed = new ConcurrentLinkedQueue<>();

    private LocalTaskManager manager() {
        return new LocalTaskManager(() -> Optional.of(current.get()), ui::add, displayed::add);
    }

    @Test void sameLabelDifferentJobsAndCancellationNeverOverridesACompletedResult() throws Exception {
        try (var tasks = manager()) {
            var first = new CompletableFuture<Result<String>>();
            var second = new CompletableFuture<Result<String>>();
            var started = new CountDownLatch(2);
            var control = new AtomicReference<JobControl>();
            var a = tasks.submit(session, "导入", true, job -> {
                control.set(job);
                job.report(new Progress("扫描", 7, null));
                started.countDown();
                return first;
            });
            var b = tasks.submit(session, "导入", true, job -> {
                job.report(new Progress("复制", 3, 5L));
                started.countDown();
                return second;
            });
            assertTrue(started.await(3, TimeUnit.SECONDS));
            assertNotEquals(a.id(), b.id());
            var rows = tasks.jobs(query).toCompletableFuture().join().value();
            assertEquals(List.of(a.id(), b.id()), rows.stream().map(JobView::job).toList());
            assertEquals(List.of("导入", "导入"), rows.stream().map(JobView::label).toList());
            assertNull(rows.getFirst().progress().total());
            assertEquals(5L, rows.getLast().progress().total());
            assertFalse(tasks.pauseIfIdle());
            assertEquals(JobState.CANCELLING, tasks.cancel(session, a.id()).toCompletableFuture().join().value().state());
            assertTrue(control.get().cancellationRequested());
            assertEquals("导入", tasks.cancel(session, a.id()).toCompletableFuture().join().value().label());
            first.complete(Feedback.failed(Code.CANCELLED));
            second.complete(new Result<>(Status.OK, "原件", null));
            assertEquals(Code.CANCELLED, a.completion().toCompletableFuture().join().problem().code());
            assertEquals("原件", b.completion().toCompletableFuture().join().value());
            // The late report is only late once the completion handler has actually finished the job;
            // report it after both completions so this test cannot race the worker thread.
            control.get().report(new Progress("迟到", 99, 99L));
            assertEquals(JobState.COMPLETED, tasks.cancel(session, b.id()).toCompletableFuture().join().value().state());
            assertTrue(tasks.pauseIfIdle());
            assertEquals(2, ui.size());
            ui.forEach(Runnable::run);
            assertEquals(2, displayed.size());
            var cancelled = displayed.stream().filter(job -> job.job().equals(a.id())).findFirst().orElseThrow();
            assertEquals(JobState.CANCELLED, cancelled.state());
            assertEquals("扫描", cancelled.progress().stage());
        }
    }

    @Test void cancellationOfQueuedWorkSkipsExecutionAndStaleJobsCannotReachTheNewSession() throws Exception {
        try (var tasks = manager()) {
            var started = new CountDownLatch(2);
            var release = new CountDownLatch(1);
            var jobs = new java.util.ArrayList<Job<Unit>>();
            for (int i = 0; i < 2; i++) {
                jobs.add(tasks.submit(session, "后台读取", false, job -> {
                    started.countDown();
                    try {
                        if (!release.await(3, TimeUnit.SECONDS)) throw new IllegalStateException();
                    } catch (InterruptedException error) {
                        throw new IllegalStateException(error);
                    }
                    return FxWorkbench.success(Unit.DONE);
                }));
            }
            assertTrue(started.await(3, TimeUnit.SECONDS));
            assertEquals(Code.STATE_CONFLICT, tasks.cancel(session, jobs.getFirst().id())
                    .toCompletableFuture().join().problem().code());
            var queued = tasks.submit(session, "排队", true, job -> fail("cancelled job started"));
            assertEquals(JobState.CANCELLED, tasks.cancel(session, queued.id()).toCompletableFuture().join().value().state());
            release.countDown();
            jobs.forEach(job -> assertEquals(Unit.DONE, job.completion().toCompletableFuture().join().value()));
            assertTrue(tasks.pauseIfIdle());
            current.set(new Session(session.project(), new SessionId(randomUUID())));
            tasks.resume();
            ui.forEach(Runnable::run);
            assertTrue(displayed.isEmpty());
            assertEquals(Code.SESSION_INVALID, tasks.jobs(query).toCompletableFuture().join().problem().code());
            var rejected = tasks.submit(session, "过期请求", true, job -> fail("stale job started"));
            assertEquals(Code.SESSION_INVALID, rejected.completion().toCompletableFuture().join().problem().code());
        }
    }

    @Test void jobFailuresNeverExposeExceptionOrProblemText() {
        try (var tasks = manager()) {
            var job = tasks.submit(session, "导出", false, control -> {
                throw new IllegalArgumentException("AUTH_SECRET");
            });
            assertEquals(Code.INTERNAL, job.completion().toCompletableFuture().join().problem().code());
            var reason = new Problem(Code.PENDING, "AUTH_SECRET", "/raw/path", randomUUID(),
                    List.of(), List.of(), List.of(), List.of(), null);
            var unknown = tasks.submit(session, "保存", false,
                    control -> CompletableFuture.completedFuture(new Result<>(Status.UNKNOWN, null, reason)));
            assertEquals(Status.UNKNOWN, unknown.completion().toCompletableFuture().join().status());
            var rows = tasks.jobs(query).toCompletableFuture().join().value();
            assertTrue(rows.stream().noneMatch(row -> row.message().contains("AUTH_SECRET")));
            assertEquals("操作结果待核对，请勿重复提交", rows.getLast().message());
        }
    }
}

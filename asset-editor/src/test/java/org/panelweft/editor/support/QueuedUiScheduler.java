package org.panelweft.editor.support;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.panelweft.editor.runtime.UiScheduler;

/**
 * Manual UI queue: callbacks are only executed when the test drains them on the test thread,
 * proving controllers never touch state/listeners from the completing worker thread.
 */
public final class QueuedUiScheduler implements UiScheduler {
    private final Deque<Runnable> queue = new ArrayDeque<>();
    private final Deque<Runnable> timers = new ArrayDeque<>();

    @Override
    public synchronized void run(Runnable action) {
        queue.add(action);
    }

    @Override
    public synchronized ScheduledHandle schedule(Runnable action, long delayMillis) {
        timers.add(action);
        return () -> {
            synchronized (QueuedUiScheduler.this) {
                timers.remove(action);
            }
        };
    }

    public synchronized int pendingUi() {
        return queue.size();
    }

    public synchronized int pendingTimers() {
        return timers.size();
    }

    /** Runs queued UI callbacks on the calling thread until the queue is empty. */
    public int drain() {
        int count = 0;
        while (true) {
            Runnable next;
            synchronized (this) {
                next = queue.poll();
            }
            if (next == null) return count;
            next.run();
            count++;
        }
    }

    /** Runs every queued timer callback and then drains the resulting UI callbacks. */
    public int fireTimers() {
        int count = 0;
        while (true) {
            Runnable next;
            synchronized (this) {
                next = timers.poll();
            }
            if (next == null) break;
            next.run();
            count++;
        }
        drain();
        return count;
    }

    /** Completes a latch from a background thread after the given work, then waits for it. */
    public static void awaitBackground(Runnable backgroundWork) {
        var done = new CountDownLatch(1);
        Thread.ofPlatform().daemon().name("review-test-worker").start(() -> {
            try {
                backgroundWork.run();
            } finally {
                done.countDown();
            }
        });
        try {
            if (!done.await(5, TimeUnit.SECONDS)) throw new AssertionError("background work timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted");
        }
    }
}

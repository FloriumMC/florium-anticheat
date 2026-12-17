package dev.florium.anticheat.platform;

import java.util.ArrayDeque;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/** Serial work with one scheduled task per batch, including retained-buffer cleanup. */
public final class BatchingTaskQueue {
    private record Job(Runnable action, Runnable cleanup) {}
    private final ArrayDeque<Job> jobs = new ArrayDeque<>();
    private final BiPredicate<Runnable, Runnable> scheduler;
    private final Consumer<Throwable> failureHandler;
    private final int batchSize;
    private boolean scheduled;
    private boolean closed;

    public BatchingTaskQueue(int batchSize, BiPredicate<Runnable, Runnable> scheduler,
            Consumer<Throwable> failureHandler) {
        if (batchSize < 1) throw new IllegalArgumentException("Batch size must be positive");
        this.batchSize = batchSize;
        this.scheduler = scheduler;
        this.failureHandler = failureHandler;
    }

    public void submit(Runnable action, Runnable cleanup) {
        boolean start = false;
        synchronized (this) {
            if (!closed) {
                jobs.addLast(new Job(action, cleanup));
                if (!scheduled) { scheduled = true; start = true; }
            } else {
                runSafely(cleanup);
                return;
            }
        }
        if (start) schedule();
    }

    private void schedule() {
        try {
            if (!scheduler.test(this::drain, this::close)) close();
        } catch (Throwable failure) {
            close();
            failureHandler.accept(failure);
        }
    }

    private void drain() {
        for (int processed = 0; processed < batchSize; processed++) {
            Job job;
            synchronized (this) {
                if (closed) return;
                job = jobs.pollFirst();
                if (job == null) { scheduled = false; return; }
            }
            try { runSafely(job.action); }
            finally { runSafely(job.cleanup); }
        }
        synchronized (this) {
            if (closed) return;
            if (jobs.isEmpty()) { scheduled = false; return; }
        }
        schedule();
    }

    /** Called only by the same entity thread as the scheduled drain. Never waits for producers. */
    public void flushCurrent() {
        int count;
        synchronized (this) { count = jobs.size(); }
        for (int i = 0; i < count; i++) {
            Job job;
            synchronized (this) {
                if (closed || (job = jobs.pollFirst()) == null) return;
            }
            try { runSafely(job.action); }
            finally { runSafely(job.cleanup); }
        }
    }

    public void close() {
        ArrayDeque<Job> discarded;
        synchronized (this) {
            if (closed) return;
            closed = true;
            discarded = new ArrayDeque<>(jobs);
            jobs.clear();
        }
        for (Job job : discarded) runSafely(job.cleanup);
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    private void runSafely(Runnable action) {
        try { action.run(); }
        catch (Throwable failure) { failureHandler.accept(failure); }
    }
}

package dev.florium.anticheat.platform;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import lombok.extern.java.Log;

import java.lang.reflect.Field;
import java.util.concurrent.*;
import java.util.function.Function;

@Log
public final class AsyncScheduler {

    private static final char INNER_CLASS_SEPARATOR_CHAR = '$';
    public static int STOP_WATCH_TIME_MILLIS = 1500;
    @Getter
    private static volatile ScheduledExecutorService scheduler;

    private AsyncScheduler() {

    }

    public static synchronized void init() {
        if (scheduler == null || scheduler.isShutdown() || scheduler.isTerminated()) {
            ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors())),
                    new ThreadFactoryBuilder()
                            .setNameFormat("Sentryl Thread %d")
                            .setDaemon(true)
                            .build());
            executor.setRemoveOnCancelPolicy(true);
            executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
            scheduler = executor;
        }
    }

    public static synchronized void shutdown() {
        if (scheduler == null) {
            return;
        }
        ScheduledExecutorService currentScheduler = scheduler;
        scheduler = null;
        currentScheduler.shutdownNow();
        try {
            if (!currentScheduler.awaitTermination(3, TimeUnit.SECONDS)) {
                log.warning("Sentryl asynchronous tasks did not stop within 3 seconds");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static ScheduledExecutorService requireScheduler() {
        ScheduledExecutorService currentScheduler = scheduler;
        if (currentScheduler == null || currentScheduler.isShutdown()) {
            throw new RejectedExecutionException("Sentryl asynchronous scheduler is not running");
        }
        return currentScheduler;
    }

    public static Future<?> run(Runnable runnable) {
        return requireScheduler().submit(new DecoratedRunnable(runnable));
    }

    public static <T> Future<T> run(Callable<T> callable) {
        return requireScheduler().submit(new DecoratedCallable<>(callable));
    }

    public static ScheduledFuture<?> later(Runnable runnable, long delay, TimeUnit time) {
        return requireScheduler().schedule(new DecoratedRunnable(runnable), delay, time);
    }

    public static ScheduledFuture<?> timer(Runnable runnable, long delay, long period, TimeUnit time) {
        return requireScheduler().scheduleAtFixedRate(new DecoratedRunnable(runnable), delay, period, time);
    }

    public static void cancel(ScheduledFuture<?> timer) {
        try {
            if (timer != null) {
                timer.cancel(true);
            }
        } catch (Exception ignored) {
        }
    }

    public static String toString(Object object) {
        if (object == null) {
            return "null";
        }

        Class<?> clazz = object.getClass();
        StringBuilder sb = new StringBuilder(clazz.getSimpleName() + "{");

        Field[] fields = clazz.getDeclaredFields();
        for (int i = 0; i < fields.length; i++) {
            Field field = fields[i];
            field.setAccessible(true);

            try {
                if (field.getName().indexOf(INNER_CLASS_SEPARATOR_CHAR) != -1) {
                    sb.append(field.getName()).append("=");
                    Object value = field.get(object);
                    sb.append(value == null ? "null" : value.toString());
                }
            } catch (IllegalAccessException e) {
                sb.append(field.getName()).append("=<access denied>");
            }

            if (i < fields.length - 1) {
                sb.append(", ");
            }
        }

        sb.append("}");
        return sb.toString();
    }

    @ToString
    public static class DecoratedRunnable implements Runnable {
        @Setter
        private static Function<Runnable, Runnable> hotfixDecorator = runnable -> runnable;

        private final Runnable originalRunnable;
        private final Runnable decoratedRunnable;

        public DecoratedRunnable(Runnable originalRunnable) {
            this.originalRunnable = originalRunnable;
            this.decoratedRunnable = hotfixDecorator.apply(originalRunnable);
        }

        @Override
        public void run() {
            long start = System.currentTimeMillis();
            try {
                decoratedRunnable.run();
            } catch (Throwable e) {
                log.severe("Error during execution of asynchronous task " + AsyncScheduler.toString(originalRunnable));
                e.printStackTrace();
                if (e instanceof InterruptedException)
                    throw e;

            } finally {
                long after = System.currentTimeMillis() - start;
                if (after > STOP_WATCH_TIME_MILLIS) {
                    if (true) return;
                    String l = AsyncScheduler.toString(originalRunnable);
                    if (l.length() > 26) l = l.substring(0, 26) + "...";
                    log.warning("Busy task " + l + ", it was performed " + after + "ms.");
                }
            }
        }
    }

    @ToString
    public static class DecoratedCallable<T> implements Callable<T> {
        @Setter
        private static Function<Callable<?>, Callable<?>> hotfixDecorator = callable -> callable;

        private final Callable<T> originalCallable;
        private final Callable<T> decoratedCallable;

        @SuppressWarnings("unchecked")
        public DecoratedCallable(Callable<T> originalCallable) {
            this.originalCallable = originalCallable;
            this.decoratedCallable = (Callable<T>) hotfixDecorator.apply(originalCallable);
        }

        @Override
        public T call() throws Exception {
            long start = System.currentTimeMillis();
            try {
                return decoratedCallable.call();
            } catch (Throwable e) {
                log.severe("Error while accepting to call method: " + AsyncScheduler.toString(originalCallable));
                e.printStackTrace();
                throw e;
            } finally {
                long after = System.currentTimeMillis() - start;
                if (after > STOP_WATCH_TIME_MILLIS) {
                    if (false) {
                        String l = AsyncScheduler.toString(originalCallable);
                        if (l.length() > 26) l = l.substring(0, 26) + "...";
                        log.warning("Busy task " + l + ", it was performed " + after + "ms.");
                    }
                }
            }
        }
    }
}

package dev.florium.anticheat.checks.neural.aim;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/** Limit concurrent HTTP calls per player, but apply scores in capture order. */
final class AimInferenceQueue<T> {
    private static final int LIMIT = 3;
    private final Executor executor;
    private final ArrayDeque<Runnable> waiting = new ArrayDeque<>();
    private CompletableFuture<Void> tail = CompletableFuture.completedFuture(null);
    private int running;

    AimInferenceQueue(Executor executor) {
        this.executor = executor;
    }

    synchronized void submit(Supplier<CompletableFuture<T>> request, BiConsumer<T, Throwable> receive) {
        var result = new CompletableFuture<T>();
        tail = tail.handle((ignored, failure) -> null)
                .thenCompose(ignored -> result)
                .handleAsync((value, failure) -> {
                    receive.accept(value, failure);
                    return null;
                }, executor);
        waiting.addLast(() -> CompletableFuture.completedFuture(null)
                .thenComposeAsync(ignored -> request.get(), executor)
                .whenComplete((value, failure) -> {
                    if (failure == null) result.complete(value);
                    else result.completeExceptionally(failure);
                    finished();
                }));
        startNext();
    }

    private synchronized void finished() {
        running--;
        startNext();
    }

    private void startNext() {
        if (running < LIMIT && !waiting.isEmpty()) {
            running++;
            waiting.removeFirst().run();
        }
    }
}

package dev.florium.anticheat.predictionengine;

import dev.florium.anticheat.platform.BatchingTaskQueue;

import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Serial physics and serial delivery, both retired together on a player reset. */
final class PredictionQueue {
    private final BatchingTaskQueue worker, results;
    private final BooleanSupplier active;

    PredictionQueue(int limit, BooleanSupplier active, Consumer<Runnable> async,
                    BiPredicate<Runnable, Runnable> entity, Consumer<Throwable> failure) {
        this.active = active;
        results = new BatchingTaskQueue(limit, entity, error ->
                System.getLogger(PredictionQueue.class.getName()).log(
                        System.Logger.Level.WARNING, "Cannot deliver prediction", error));
        worker = new BatchingTaskQueue(limit, (task, retired) -> {
            async.accept(task);
            return true;
        }, error -> deliver(() -> failure.accept(error)));
    }

    void submit(Supplier<SimulationResult> compute, Consumer<SimulationResult> apply) {
        worker.submit(() -> {
            if (!active.getAsBoolean()) return;
            var result = compute.get();
            deliver(() -> apply.accept(result));
        }, () -> {});
    }

    private void deliver(Runnable action) {
        if (!active.getAsBoolean()) return;
        results.submit(() -> {
            if (active.getAsBoolean()) action.run();
        }, () -> {});
    }

    boolean closed() { return worker.isClosed() || results.isClosed(); }

    void close() {
        worker.close();
        results.close();
    }
}

package dev.florium.anticheat.checks.neural;

import dev.florium.anticheat.neural.NeuralWindow;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Recent feature windows and an isolated, retryable restore upload. */
public final class NeuralRestoreBuffer {
    public int MIN_SAMPLES = 10;
    private static final int MAX_SAMPLES = 15;

    private final Deque<NeuralWindow> recent = new ArrayDeque<>();
    private Batch pending;
    private boolean uploading;

    synchronized void add(NeuralWindow sample) {
        recent.addLast(sample);
        while (recent.size() > MAX_SAMPLES) {
            recent.removeFirst();
        }
    }

    public <T> CompletableFuture<T> upload(
            boolean cheat,
            Function<Batch, CompletableFuture<T>> uploader
    ) {
        Batch batch;
        synchronized (this) {
            if (uploading) {
                return CompletableFuture.failedFuture(new IllegalStateException(
                        "Restore upload is already in progress"));
            }
            if (pending != null && pending.cheat() != cheat) {
                return CompletableFuture.failedFuture(new IllegalStateException(
                        "Retry the failed restore with its original label: "
                                + (pending.cheat() ? "cheat" : "legit")));
            }
            if (pending == null) {
                if (recent.size() < MIN_SAMPLES) {
                    return CompletableFuture.failedFuture(new IllegalStateException(
                            "Not enough samples to restore ("
                                    + recent.size() + "/" + MIN_SAMPLES + ")"));
                }
                pending = new Batch(List.copyOf(recent), cheat,
                        UUID.randomUUID().toString());
                recent.clear();
            }
            batch = pending;
            uploading = true;
        }

        CompletableFuture<T> completion = new CompletableFuture<>();
        try {
            uploader.apply(batch).whenComplete((result, failure) -> {
                synchronized (this) {
                    uploading = false;
                    if (failure == null) {
                        pending = null;
                    }
                }
                if (failure == null) {
                    completion.complete(result);
                } else {
                    completion.completeExceptionally(failure);
                }
            });
        } catch (RuntimeException failure) {
            synchronized (this) {
                uploading = false;
            }
            completion.completeExceptionally(failure);
        }
        return completion;
    }

    public record Batch(List<NeuralWindow> samples, boolean cheat, String sessionId) {
    }
}

package dev.florium.anticheat.checks.neural;

import java.util.ArrayDeque;

/** Serial admission for one player and detector. The owning NeuralCheck guards all operations. */
final class PredictionQueue<T> {
    private static final long MAX_AGE_MILLIS = 5_000L;

    record Window<T>(T value, long capturedAt) {
        boolean fresh(long now) {
            return capturedAt > 0 && now >= capturedAt && now - capturedAt <= MAX_AGE_MILLIS;
        }
    }

    private final ArrayDeque<Window<T>> waiting = new ArrayDeque<>();
    private Window<T> running;

    void add(T value, long capturedAt, int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("Expected a positive prediction capacity");
        while (waiting.size() >= capacity) waiting.removeFirst();
        waiting.addLast(new Window<>(value, capturedAt));
    }

    Window<T> start(long now) {
        if (running != null) return null;
        while (!waiting.isEmpty()) {
            var next = waiting.removeFirst();
            if (next.fresh(now)) return running = next;
        }
        return null;
    }

    /** Reference identity rejects a late response from before a boundary, even for equal data. */
    boolean finish(Window<T> window) {
        if (window == null || window != running) return false;
        running = null;
        return true;
    }

    boolean running() { return running != null; }

    void reset() {
        waiting.clear();
        running = null;
    }
}

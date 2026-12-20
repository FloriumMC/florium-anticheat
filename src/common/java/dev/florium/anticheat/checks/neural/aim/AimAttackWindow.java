package dev.florium.anticheat.checks.neural.aim;

import java.util.ArrayDeque;
import java.util.function.Consumer;

/** Each attack tick gets its own 32-tick view of the shared movement history. */
final class AimAttackWindow<T> {
    static final int WINDOW = AimTickHistory.WINDOW;
    static final int BEFORE = WINDOW / 2;
    record Entry<T>(T attack, int anchor, long endTick, boolean primary) {}

    private final ArrayDeque<Entry<T>> pending = new ArrayDeque<>();
    private long tick;
    private long primaryEnd = -1;
    private boolean started;

    boolean canStart(int frames) {
        return !started && frames > 0;
    }

    void start(T attack, int frames) {
        if (!canStart(frames)) throw new IllegalStateException("No available attack frame");
        int anchor = Math.min(BEFORE, frames - 1);
        long end = tick + WINDOW - anchor - 1;
        // Keep the original cadence for training and the violation buffer.
        boolean primary = tick > primaryEnd;
        if (primary) primaryEnd = end;
        pending.addLast(new Entry<>(attack, anchor, end, primary));
        started = true;
    }

    /** Early attacks can finish together when the history first reaches 32 ticks. */
    Entry<T> pollReady() {
        return !pending.isEmpty() && pending.getFirst().endTick() <= tick ? pending.removeFirst() : null;
    }

    // After combat stops, use older real ticks to replace the missing post-roll.
    Entry<T> pollIdle(int frames) {
        if (frames < WINDOW || pending.isEmpty()) return null;
        Entry<T> entry = pending.removeFirst();
        int anchor = entry.anchor() + Math.toIntExact(entry.endTick() - tick);
        if (entry.primary()) primaryEnd = tick;
        return new Entry<>(entry.attack(), anchor, tick, entry.primary());
    }

    void forEachPending(Consumer<T> action) {
        for (Entry<T> entry : pending) action.accept(entry.attack());
    }

    void afterMovement() {
        tick++;
        started = false;
    }

    void clear() {
        pending.clear();
        tick = 0;
        primaryEnd = -1;
        started = false;
    }
}

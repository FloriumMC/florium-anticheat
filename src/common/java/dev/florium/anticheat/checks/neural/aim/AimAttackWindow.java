package dev.florium.anticheat.checks.neural.aim;

import java.util.function.Consumer;

/** One 32-tick window per attack burst; further attacks mark ticks inside the open window. */
final class AimAttackWindow<T> {
    static final int WINDOW = AimTickHistory.WINDOW;
    static final int BEFORE = WINDOW / 2;
    record Entry<T>(T attack, int anchor, long endTick, boolean primary) {}

    private Entry<T> pending;
    private long tick;

    boolean canStart(int frames) {
        return pending == null && frames > 0;
    }

    T active() {
        return pending == null ? null : pending.attack();
    }

    void start(T attack, int frames) {
        if (!canStart(frames)) throw new IllegalStateException("Window already open or no available attack frame");
        int anchor = Math.min(BEFORE, frames - 1);
        long end = tick + WINDOW - anchor - 1;
        pending = new Entry<>(attack, anchor, end, true);
    }

    Entry<T> pollReady() {
        if (pending == null || pending.endTick() > tick) return null;
        Entry<T> ready = pending;
        pending = null;
        return ready;
    }

    // After combat stops, use older real ticks to replace the missing post-roll.
    Entry<T> pollIdle(int frames) {
        if (frames < WINDOW || pending == null) return null;
        int anchor = pending.anchor() + Math.toIntExact(pending.endTick() - tick);
        Entry<T> ready = new Entry<>(pending.attack(), anchor, tick, true);
        pending = null;
        return ready;
    }

    void forEachPending(Consumer<T> action) {
        if (pending != null) action.accept(pending.attack());
    }

    void afterMovement() {
        tick++;
    }

    void clear() {
        pending = null;
        tick = 0;
    }
}

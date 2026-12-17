package dev.florium.anticheat.checks.neural.aim;

/** A 32-tick window: prefer 16 ticks of pre-roll, fill missing history after the attack. */
final class AimAttackWindow<T> {
    static final int WINDOW = AimTickHistory.WINDOW;
    static final int BEFORE = WINDOW / 2;
    private int anchor;
    private T pending;
    private int remaining;

    boolean canStart(int frames) {
        return pending == null && frames > 0;
    }

    int start(T attack, int frames) {
        if (!canStart(frames)) throw new IllegalStateException("No available attack frame");
        pending = attack;
        anchor = Math.min(BEFORE, frames - 1);
        remaining = WINDOW - anchor - 1;
        return anchor;
    }

    int anchor() {
        return anchor;
    }

    /** Seal the last frame only after any attacks belonging to it have arrived. */
    T beforeMovement() {
        if (remaining != 0) return null;
        T completed = pending;
        pending = null;
        return completed;
    }

    void afterMovement() {
        if (pending != null) remaining--;
    }

    void clear() {
        pending = null;
        remaining = 0;
    }
}

package dev.florium.anticheat.checks.neural.crystal;

import dev.florium.anticheat.api.neural.CrystalCapture;

import java.util.ArrayDeque;
import java.util.List;

/** Keep consecutive movement packets across bursts. Only the first hit anchors the open window. */
final class CrystalAttackWindow {
    private static final int SIZE = CrystalCapture.TICK.maximumFrames();
    private static final int ANCHOR = SIZE / 2;
    private final ArrayDeque<CrystalInputFrame> history = new ArrayDeque<>(SIZE);
    private int remaining;

    // The next movement packet carries the attack and counts toward the remaining rows.
    boolean start(boolean placement) {
        if (placement || remaining != 0 || history.size() < ANCHOR) return false;
        remaining = SIZE - ANCHOR;
        return true;
    }

    List<CrystalInputFrame> append(CrystalInputFrame tick) {
        if (history.size() == SIZE) history.removeFirst();
        history.addLast(tick);
        if (remaining == 0 || --remaining != 0) return null;
        return List.copyOf(history);
    }

    void reset() {
        history.clear();
        remaining = 0;
    }
}

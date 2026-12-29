package dev.florium.anticheat.checks.movement;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NoDelayCheckTest {
    private final NoDelayCheck.JumpDelay delay = new NoDelayCheck.JumpDelay();

    private boolean flagged(long tick, boolean grounded, boolean rising) {
        return delay.move(tick, grounded, rising, true) < NoDelayCheck.JumpDelay.TICKS;
    }

    @Test
    void heldJumpCountsFromTakeoff() {
        assertFalse(flagged(0, true, false));
        assertFalse(flagged(1, false, true));
        assertFalse(flagged(2, false, true));
        assertFalse(flagged(5, true, false));
        assertTrue(flagged(10, false, true));
        assertFalse(flagged(19, true, false));
        assertFalse(flagged(20, false, true));
    }

    @Test
    void releaseBetweenMovesClearsDelay() {
        flagged(0, true, false);
        flagged(1, false, true);
        flagged(4, true, false);
        delay.release();
        assertFalse(flagged(5, false, true));
    }

    @Test
    void stepsAndFallsDoNotStartDelay() {
        flagged(0, true, false);
        assertFalse(flagged(1, true, true));
        assertFalse(flagged(2, false, false));
        flagged(3, true, false);
        assertFalse(flagged(4, false, true));
    }
}

package dev.florium.anticheat.checks.movement;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NoDelayCheckTest {
    private final NoDelayCheck.JumpDelay delay = new NoDelayCheck.JumpDelay();

    @Test
    void heldJumpCountsFromLastJump() {
        assertTrue(delay.jump(1) >= NoDelayCheck.JumpDelay.TICKS);
        assertEquals(9, delay.jump(10));
        assertEquals(10, delay.jump(20));
    }

    @Test
    void releaseBetweenJumpsClearsDelay() {
        delay.jump(1);
        delay.release();
        assertTrue(delay.jump(5) >= NoDelayCheck.JumpDelay.TICKS);
    }
}

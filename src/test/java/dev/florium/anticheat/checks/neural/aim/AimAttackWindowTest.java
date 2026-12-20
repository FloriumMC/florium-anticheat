package dev.florium.anticheat.checks.neural.aim;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AimAttackWindowTest {
    private final AimAttackWindow<Integer> windows = new AimAttackWindow<>();

    @Test
    void tenConsecutiveAttacksFinishInOrderWithoutMultiplyingViolations() {
        for (int tick = 0; tick < 25; tick++) {
            if (tick < 10) {
                assertTrue(windows.canStart(32));
                windows.start(tick, 32);
                assertFalse(windows.canStart(32));
            }
            if (tick >= 15) {
                var ready = windows.pollReady();
                assertEquals(tick - 15, ready.attack());
                assertEquals(16, ready.anchor());
                assertEquals(tick == 15, ready.primary());
            }
            assertNull(windows.pollReady());
            windows.afterMovement();
        }
    }

    @Test
    void initialAttacksShareEndTickButKeepTheirOwnAnchors() {
        assertFalse(windows.canStart(0));
        for (int tick = 0; tick < 31; tick++) {
            if (tick <= 16) windows.start(tick, tick + 1);
            assertNull(windows.pollReady());
            windows.afterMovement();
        }
        for (int tick = 0; tick <= 16; tick++) {
            var ready = windows.pollReady();
            assertEquals(tick, ready.attack());
            assertEquals(tick, ready.anchor());
        }
        assertNull(windows.pollReady());
    }

    @Test
    void resetDropsPendingAttacksAndRestoresPrimaryCadence() {
        windows.start(1, 32);
        windows.afterMovement();
        windows.start(2, 32);
        windows.clear();
        windows.start(3, 32);
        for (int i = 0; i < 15; i++) windows.afterMovement();
        var ready = windows.pollReady();
        assertEquals(3, ready.attack());
        assertTrue(ready.primary());
        windows.afterMovement();
        windows.start(4, 32);
        for (int i = 0; i < 15; i++) windows.afterMovement();
        assertTrue(windows.pollReady().primary());
        assertNull(windows.pollReady());
    }

    @Test
    void idleFlushRepositionsEachAttackAndDoesNotSubmitTwice() {
        windows.start(1, 32);
        for (int i = 0; i < 5; i++) windows.afterMovement();
        windows.start(2, 32);
        assertNull(windows.pollReady());
        assertEquals(26, windows.pollIdle(32).anchor());
        assertEquals(31, windows.pollIdle(32).anchor());
        assertNull(windows.pollIdle(32));
        for (int i = 0; i < 15; i++) windows.afterMovement();
        assertNull(windows.pollReady());
    }

    @Test
    void idleTimeoutNeverInventsTicks() {
        windows.start(1, 10);
        assertNull(windows.pollIdle(10));
        for (int i = 0; i < 22; i++) windows.afterMovement();
        assertEquals(9, windows.pollReady().anchor());
        assertNull(windows.pollIdle(32));
    }
}

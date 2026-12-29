package dev.florium.anticheat.checks.neural;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PredictionQueueTest {
    @Test void boundedBacklogDropsOldestAndKeepsResultsInCaptureOrder() {
        var queue = new PredictionQueue<Integer>();
        queue.add(1, 2000, 2);
        var first = queue.start(2000);
        assertEquals(1, first.value());
        assertTrue(queue.running());
        for (int i = 2; i < 1000; i++) queue.add(i, 2000 + i, 2);
        assertNull(queue.start(3000));
        assertTrue(queue.finish(first));
        var next = queue.start(3001);
        assertEquals(998, next.value());
        assertFalse(queue.finish(first));
        assertTrue(queue.finish(next));
        assertEquals(999, queue.start(3001).value());
    }

    @Test void boundaryDiscardsPendingAndNeverAppliesAnOldResponseToANewWindow() {
        var queue = new PredictionQueue<String>();
        queue.add("same", 1234, 1);
        var stale = queue.start(1234);
        queue.add("pending", 1234, 1);
        queue.reset();
        assertNull(queue.start(1235));
        queue.add("same", 1234, 1);
        var current = queue.start(1235);
        assertFalse(queue.finish(stale));
        assertTrue(queue.running());
        assertTrue(queue.finish(current));
        assertFalse(queue.running());
    }

    @Test void staleOrFutureWindowsDoNotStartAndResultsHaveATimeLimit() {
        var queue = new PredictionQueue<Integer>();
        queue.add(1, 1000, 4);
        queue.add(2, 6500, 4);
        queue.add(3, 5000, 4);
        var valid = queue.start(6001);
        assertEquals(3, valid.value());
        assertTrue(valid.fresh(10000));
        assertFalse(valid.fresh(10001));
        assertFalse(valid.fresh(4999));
        assertTrue(queue.finish(valid));
        assertNull(queue.start(7000));
        assertThrows(IllegalArgumentException.class, () -> queue.add(4, 6000, 0));
    }
}

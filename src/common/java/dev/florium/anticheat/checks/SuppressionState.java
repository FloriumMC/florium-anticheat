package dev.florium.anticheat.checks;

import dev.florium.anticheat.api.config.PluginConfig.*;

import java.util.Arrays;
import java.util.Collections;

/** Shared by a player's checks. Packet processing and damage events may run on different threads. */
public final class SuppressionState {
    private Suppression policy;
    private long lastFlag, expires, nextInventoryAction;
    private int count;
    private Stage active;

    public synchronized Stage flag(Suppression current, long now) {
        if (current.mode() != Mode.CUSTOM) return null;
        if (policy != current || now - lastFlag >= current.resetSeconds() * 1000L) {
            count = 0;
            policy = current;
        }
        lastFlag = now;
        int flags = ++count;
        Stage last = current.stages().getLast();
        for (Stage stage : current.stages()) {
            if (stage.flags() == flags || stage == last && current.repeatLast() && flags > last.flags()) {
                active = stage;
                expires = now + stage.seconds() * 1000L;
                return stage;
            }
        }
        return null;
    }

    public synchronized double multiplier(Suppression current, long now, boolean outgoing) {
        if (policy != current || active == null || now >= expires) return 1;
        return outgoing ? 1 - active.damageCut() / 100.0 : 1 + active.vulnerability() / 100.0;
    }

    public synchronized boolean allowInventory(long now) {
        if (now < nextInventoryAction) return false;
        nextInventoryAction = now + 3000;
        return true;
    }

    static <T> void shuffle(T[] contents, Shuffle scope) {
        int length = switch (scope) {
            case NONE -> 0;
            case HOTBAR -> 9;
            case INVENTORY -> 36;
        };
        var slots = Arrays.asList(contents).subList(0, Math.min(contents.length, length));
        var original = slots.toArray();
        Collections.shuffle(slots);
        if (Arrays.equals(original, slots.toArray())) Collections.rotate(slots, 1);
    }
}

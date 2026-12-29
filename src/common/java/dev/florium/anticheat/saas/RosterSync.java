package dev.florium.anticheat.saas;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Joins can run on different Folia regions. Only the global scheduler takes a snapshot. */
public final class RosterSync {
    RosterSync() {}

    private static final long REGULAR = TimeUnit.SECONDS.toNanos(10);
    private static final long CHANGED = TimeUnit.MILLISECONDS.toNanos(1_500);
    private static final long VALID = TimeUnit.SECONDS.toNanos(32);
    private final AtomicLong changes = new AtomicLong();
    private long captured;
    private long lastSent;
    private boolean sent;
    private volatile Accepted accepted;

    private record Accepted(Set<UUID> members, boolean managed, boolean overLimit, long at) {
        boolean valid(long now) { return !overLimit && now - at < VALID; }
    }

    /** Read-only view shared by packet and region threads. No daily quota is needed for local checks. */
    public boolean licensed() { return confirmed(System.nanoTime()); }

    void changed() {
        changes.incrementAndGet();
    }

    boolean due(long now) {
        return !sent || now - lastSent >= (captured == changes.get() ? REGULAR : CHANGED);
    }

    void capturing(long now) {
        captured = changes.get();
        lastSent = now;
        sent = true;
    }

    boolean acknowledged(Set<UUID> members, boolean managed, boolean overLimit, long now) {
        boolean initial = !confirmed(now);
        accepted = new Accepted(members, managed, overLimit, now);
        return initial && !overLimit;
    }

    void invalidate() {
        accepted = null;
    }

    boolean confirmed(long now) {
        var current = accepted;
        return current != null && current.valid(now);
    }

    boolean ready(UUID player, long now) {
        var current = accepted;
        return current != null && current.valid(now) &&
                (!current.managed || player != null && current.members.contains(player));
    }
}

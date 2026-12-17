package dev.florium.anticheat.listeners;

import dev.florium.anticheat.events.UseEntityEvent;

import java.util.ArrayDeque;

/** Bounded receipts bridge packet observations to the server's cancellable action. */
public final class UseEntityCancellation {
    private record Receipt(long time, UseEntityEvent event) {}
    private final ArrayDeque<Receipt> receipts = new ArrayDeque<>();

    public synchronized void clear() { receipts.clear(); }

    public synchronized void record(long now, UseEntityEvent event) {
        expire(now);
        if (receipts.size() >= 128) receipts.removeFirst();
        receipts.addLast(new Receipt(now, event));
    }

    public synchronized boolean consume(long now, int entityId, boolean attack) {
        expire(now);
        // The server can ignore preceding packets (cooldown, dead targets, etc.).
        // Only use the newest matching receipt; never cancel an unrelated entity/action.
        Receipt match = null;
        for (Receipt receipt : receipts) {
            if (receipt.event.getEntityId() == entityId && receipt.event.isAttack() == attack)
                match = receipt;
        }
        if (match == null) return false;
        boolean cancelled = match.event.isCancelled();
        var iterator = receipts.iterator();
        while (iterator.hasNext()) {
            Receipt receipt = iterator.next();
            if (receipt.event.getEntityId() == entityId && receipt.event.isAttack() == attack)
                iterator.remove();
            if (receipt == match) break;
        }
        return cancelled;
    }

    private void expire(long now) {
        while (!receipts.isEmpty() && now - receipts.peekFirst().time > 1000)
            receipts.removeFirst();
    }
}

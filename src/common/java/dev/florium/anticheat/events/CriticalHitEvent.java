package dev.florium.anticheat.events;

import org.bukkit.entity.Entity;

/**
 * Server-confirmed result of a player attack.
 */
public final class CriticalHitEvent {

    private final Entity target;
    private final boolean critical;

    public CriticalHitEvent(Entity target, boolean critical) {
        this.target = target;
        this.critical = critical;
    }

    public Entity getTarget() {
        return target;
    }

    public boolean isCritical() {
        return critical;
    }
}

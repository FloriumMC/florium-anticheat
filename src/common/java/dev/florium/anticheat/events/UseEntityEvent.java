package dev.florium.anticheat.events;

import dev.florium.anticheat.network.EntityCache;
import dev.florium.anticheat.services.PlayerSyncState.CombatSnapshot;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.bukkit.entity.Entity;

@Data
@AllArgsConstructor
public final class UseEntityEvent {
    private Entity target;
    private boolean attack;
    private int entityId;
    private boolean cancelled;
    private CombatSnapshot syncSnapshot;
    private long replayAttackId;

    public UseEntityEvent(Entity target, boolean attack, int entityId, boolean cancelled, CombatSnapshot syncSnapshot) {
        this(target, attack, entityId, cancelled, syncSnapshot, 0);
    }

    public UseEntityEvent(Entity target, boolean attack, int entityId, boolean cancelled) {
        this(target, attack, entityId, cancelled, null);
    }

    /** Prefer the cache, retaining the event's target when no cached entry exists. */
    public Entity resolveTarget() {
        Entity cached = EntityCache.get(entityId);
        return cached != null ? cached : getTarget();
    }
}

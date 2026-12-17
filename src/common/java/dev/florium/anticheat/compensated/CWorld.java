package dev.florium.anticheat.compensated;

import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.services.PlayerSyncService;
import dev.florium.anticheat.services.PlayerSyncState.CombatSnapshot;
import dev.florium.anticheat.services.PlayerSyncState;

import java.util.List;
import java.util.Map;

public final class CWorld {
    private static final long MAX_ATTACK_AGE_MS = 200;
    private final PlayerSyncState state;

    public CWorld(PlayerProfile profile) {
        state = profile.getSyncState();
    }

    public List<CHitbox> hitboxes(int entityId) {
        return capture(entityId).boxes();
    }

    public List<CHitbox> hitboxes(UseEntityEvent attack) {
        CombatSnapshot snapshot = attack.getSyncSnapshot();
        if (snapshot == null || !snapshot.allowed() || snapshot.generation() != state.generation()
                || !fresh(snapshot.capturedAt(), PlayerSyncService.now())) {
            return List.of();
        }
        return snapshot.boxes();
    }

    static boolean fresh(long capturedAt, long now) {
        return now >= capturedAt && now - capturedAt <= MAX_ATTACK_AGE_MS;
    }

    public Map<Integer, List<CHitbox>> playerHitboxes() {
        return state.capturePlayers(PlayerSyncService.now());
    }

    public CombatSnapshot capture(int entityId) {
        return state.capture(entityId, PlayerSyncService.now());
    }

    public void unload() {
        state.reset();
    }
}

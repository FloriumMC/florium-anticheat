package dev.florium.anticheat.services;

import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.block.Block;

import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Covers the interval between a Bukkit placement and the first outgoing block update. */
public final class RecentBlockPlacements {
    private static final long RETENTION = TimeUnit.MILLISECONDS.toNanos(1500);
    private static final int MAX_PLACEMENTS = 8192;
    private static final LinkedHashMap<Position, Placement> placements = new LinkedHashMap<>();

    private RecentBlockPlacements() {}

    public static synchronized void record(Block block, UUID placer) {
        Position position = position(block);
        placements.remove(position);
        placements.put(position, new Placement(placer, System.nanoTime()));
        if (placements.size() > MAX_PLACEMENTS) placements.pollFirstEntry();
    }

    public static boolean canObstruct(PlayerProfile observer, PlayerSyncState.CombatSnapshot attack, Block block) {
        Placement placement = recent(position(block), System.nanoTime());
        return placement == null || placement.placer().equals(observer.getPlayer().getUniqueId())
                || observer.getSyncState().confirmedBlockUpdate(attack, block.getX(), block.getY(), block.getZ(),
                        placement.placedAt());
    }

    private static synchronized Placement recent(Position position, long now) {
        Placement placement = placements.get(position);
        if (placement != null && now - placement.placedAt() > RETENTION) {
            placements.remove(position);
            return null;
        }
        return placement;
    }

    static synchronized void clear() {
        placements.clear();
    }

    private static Position position(Block block) {
        return new Position(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    private record Position(UUID world, int x, int y, int z) {}
    private record Placement(UUID placer, long placedAt) {}
}

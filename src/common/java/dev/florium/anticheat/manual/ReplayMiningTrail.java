package dev.florium.anticheat.manual;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/** Viewer-only mining markers. The live world and its collision stay untouched. */
final class ReplayMiningTrail {
    private static final AtomicInteger IDS = new AtomicInteger(1_300_000_000);
    private final Player viewer;
    private final int stone;
    private final int ore;
    private final List<Integer> entities = new ArrayList<>();
    private final Set<BlockPosition> path = new HashSet<>();

    ReplayMiningTrail(Player viewer) {
        this.viewer = viewer;
        var version = PacketEvents.getAPI().getPlayerManager().getUser(viewer).getPacketVersion();
        stone = StateTypes.STONE.createBlockState(version).getGlobalId();
        ore = StateTypes.WHITE_CONCRETE.createBlockState(version).getGlobalId();
    }

    void show(Location location, boolean targetOre) {
        var position = new BlockPosition(location.getBlockX(), location.getBlockY(), location.getBlockZ());
        if (!targetOre && !path.add(position)) return;
        int id = IDS.getAndDecrement();
        entities.add(id);
        var manager = PacketEvents.getAPI().getPlayerManager();
        manager.sendPacket(viewer, new WrapperPlayServerSpawnEntity(id, Optional.of(UUID.randomUUID()),
                EntityTypes.FALLING_BLOCK, new Vector3d(position.x + .5, position.y, position.z + .5),
                0, 0, 0, targetOre ? ore : stone, Optional.empty()));
        manager.sendPacket(viewer, new WrapperPlayServerEntityMetadata(id,
                List.of(new EntityData<>(5, EntityDataTypes.BOOLEAN, true))));
    }

    void close() {
        if (!entities.isEmpty() && viewer.isOnline()) {
            PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                    new WrapperPlayServerDestroyEntities(entities.stream().mapToInt(Integer::intValue).toArray()));
        }
        entities.clear();
        path.clear();
    }

    private record BlockPosition(int x, int y, int z) {}
}

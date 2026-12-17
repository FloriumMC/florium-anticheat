package dev.florium.anticheat.manual;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.player.*;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import dev.florium.anticheat.network.packets.PacketEntityPackets;
import dev.florium.anticheat.platform.PlatformScheduler;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/** A client-only player, with no Bukkit entity or server-side physics. */
final class ReplayNpc implements ManualReplayService.ReplayEntity {
    // Keep replay IDs away from normal entities and the anticheat's fake-player IDs.
    private static final AtomicInteger NEXT_ID = new AtomicInteger(1_500_000_000);
    private final int id = NEXT_ID.getAndDecrement();
    private final Player viewer;
    private final ClientVersion version;
    private final UserProfile profile;
    private Location location;
    private ManualReplay.Snapshot snapshot;
    private ManualReplay.EquipmentSnapshot equipment;
    private PlatformScheduler.Task tabRemoval;
    private boolean closed;
    private boolean hidden;
    private boolean spawned;

    private ReplayNpc(Player viewer, Location location, UUID sourceId, String name) {
        this.viewer = viewer;
        this.location = location.clone();
        this.version = PacketEvents.getAPI().getPlayerManager().getUser(viewer).getPacketVersion();
        Player source = sourceId == null ? null : Bukkit.getPlayer(sourceId);
        var sourceUser = source == null ? null : PacketEvents.getAPI().getPlayerManager().getUser(source);
        // A separate UUID prevents tab-list removal from removing the real player.
        this.profile = new UserProfile(UUID.randomUUID(), name, sourceUser == null
                ? List.of() : List.copyOf(sourceUser.getProfile().getTextureProperties()));
    }

    static ReplayNpc spawn(JavaPlugin plugin, Player viewer, Location location, UUID sourceId, String name) {
        ReplayNpc npc = new ReplayNpc(viewer, location, sourceId, name);
        try {
            npc.spawnModel();
            // Allow the client time to obtain the skin before hiding the temporary tab entry.
            npc.tabRemoval = PlatformScheduler.runEntityLater(plugin, viewer,
                    () -> {
                        npc.tabRemoval = null;
                        if (!npc.closed) npc.removeTabEntry();
                    }, 40L);
            return npc;
        } catch (RuntimeException | LinkageError failure) {
            npc.close();
            throw failure;
        }
    }

    private void spawnModel() {
        send(PacketEntityPackets.playerInfo(version, profile, 0, false, false));
        send(PacketEntityPackets.spawnPlayer(version, id, profile.getUUID(), position(),
                location.getYaw(), location.getPitch()));
        spawned = true;
        sendMetadata();
    }

    private Vector3d position() { return new Vector3d(location.getX(), location.getY(), location.getZ()); }
    private void send(PacketWrapper<?> packet) {
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, packet);
    }
    private void removeTabEntry() { send(PacketEntityPackets.playerInfo(version, profile, 0, true, false)); }

    public boolean isValid() { return !closed; }
    public void apply(Location location, ManualReplay.Snapshot snapshot) {
        this.location = location.clone();
        this.snapshot = snapshot;
        if (hidden) return;
        send(PacketEntityPackets.position(version, id, position(), location.getYaw(),
                location.getPitch(), snapshot.onGround()));
        send(new WrapperPlayServerEntityHeadLook(id, location.getYaw()));
        sendMetadata();
        sendEquipment(snapshot.equipment());
    }

    static List<EntityData<?>> metadata(ClientVersion version, ManualReplay.Snapshot snapshot) {
        byte flags = 0;
        if (snapshot != null) {
            if (snapshot.sneaking()) flags |= 0x02;
            if (snapshot.sprinting()) flags |= 0x08;
            if (snapshot.swimming()) flags |= 0x10;
            if (snapshot.gliding()) flags |= (byte) 0x80;
        }
        EntityPose pose = snapshot == null ? EntityPose.STANDING
                : snapshot.sneaking() ? EntityPose.CROUCHING
                : snapshot.gliding() ? EntityPose.FALL_FLYING
                : snapshot.swimming() ? EntityPose.SWIMMING : EntityPose.STANDING;
        // 1.21.9 moved skin parts into Avatar at index 16. Index 17 is now
        // absorption (FLOAT); sending a BYTE there disconnects modern clients.
        int skinIndex = skinPartsIndex(version);
        return List.of(new EntityData<>(0, EntityDataTypes.BYTE, flags),
                new EntityData<>(6, EntityDataTypes.ENTITY_POSE, pose),
                new EntityData<>(skinIndex, EntityDataTypes.BYTE, (byte) 0x7f));
    }

    static int skinPartsIndex(ClientVersion version) {
        return version.isOlderThan(ClientVersion.V_1_17)
                || version.isNewerThanOrEquals(ClientVersion.V_1_21_9) ? 16 : 17;
    }

    private void sendMetadata() { send(new WrapperPlayServerEntityMetadata(id, metadata(version, snapshot))); }
    private void sendEquipment(ManualReplay.EquipmentSnapshot next) {
        if (next.equals(equipment)) return;
        send(new WrapperPlayServerEntityEquipment(id, List.of(
                item(EquipmentSlot.MAIN_HAND, next.mainHand()), item(EquipmentSlot.OFF_HAND, next.offHand()),
                item(EquipmentSlot.HELMET, next.helmet()), item(EquipmentSlot.CHEST_PLATE, next.chestplate()),
                item(EquipmentSlot.LEGGINGS, next.leggings()), item(EquipmentSlot.BOOTS, next.boots()))));
        equipment = next;
    }

    private static Equipment item(EquipmentSlot slot, String encoded) {
        var item = ManualReplayService.decode(encoded);
        return new Equipment(slot, item == null
                ? com.github.retrooper.packetevents.protocol.item.ItemStack.EMPTY
                : SpigotConversionUtil.fromBukkitItemStack(item));
    }

    public void setInvisible(boolean invisible) {
        if (hidden == invisible || closed) return;
        hidden = invisible;
        if (hidden) {
            send(new WrapperPlayServerDestroyEntities(id));
            spawned = false;
        } else {
            spawnModel();
            equipment = null;
            if (snapshot != null) apply(location, snapshot);
            // The skin is already cached after the first spawn.
            if (tabRemoval == null) removeTabEntry();
        }
    }

    public void swingMainHand() {
        if (!hidden) send(PacketEntityPackets.swingMainHand(version, id));
    }
    public void hurt() { if (!hidden) send(new WrapperPlayServerEntityStatus(id, 2)); }
    public Location getLocation() { return location.clone(); }
    public double getHeight() {
        return snapshot != null && (snapshot.gliding() || snapshot.swimming()) ? 0.6D
                : snapshot != null && snapshot.sneaking() ? 1.5D : 1.8D;
    }
    public Location getEyeLocation() { return location.clone().add(0, getHeight() - 0.18D, 0); }
    public void close() {
        if (closed) return;
        closed = true;
        if (tabRemoval != null) { tabRemoval.cancel(); tabRemoval = null; }
        if (!viewer.isOnline()) return;
        try {
            try { if (spawned) send(new WrapperPlayServerDestroyEntities(id)); }
            finally { removeTabEntry(); }
        } catch (RuntimeException ignored) {
            // The viewer's connection may already have closed.
        }
    }
}

package dev.florium.anticheat.services;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.network.packets.PacketEntityPackets;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.platform.VersionUtil;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.utils.MessageUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class MonitorHologramService {
    private static final int UPDATE_INTERVAL = 1;
    private static final double RANGE_SQUARED = 64 * 64;
    private static final AtomicInteger NEXT_ENTITY_ID = new AtomicInteger(Integer.MAX_VALUE - 4096);
    private static final Map<UUID, Monitor> MONITORS = new ConcurrentHashMap<>();

    private MonitorHologramService() {
    }

    public static boolean toggle(Player viewer) {
        if (remove(viewer)) {
            return false;
        }

        Monitor monitor = new Monitor(viewer);
        MONITORS.put(viewer.getUniqueId(), monitor);
        monitor.update();
        monitor.task = PlatformScheduler.repeatAsync(FloriumAC.getInstance(), monitor::update, UPDATE_INTERVAL, UPDATE_INTERVAL);
        return true;
    }

    public static boolean remove(Player viewer) {
        Monitor monitor = MONITORS.remove(viewer.getUniqueId());
        if (monitor == null) {
            return false;
        }

        monitor.close();
        return true;
    }

    public static void shutdown() {
        MONITORS.values().forEach(Monitor::close);
        MONITORS.clear();
    }

    private static int armorStandFlagsIndex() {
        if (VersionUtil.is1_17orAbove()) return 15;
        if (VersionUtil.is1_15orAbove()) return 14;
        if (VersionUtil.is1_14orAbove()) return 13;
        return 11;
    }

    public static void follow(Player viewer, int entityId, PlayerSyncState state, Vector3d delta) {
        Monitor monitor = MONITORS.get(viewer.getUniqueId());
        if (monitor != null) monitor.follow(entityId, state, delta);
    }

    public static int[] withHologramPassenger(Player viewer, int entityId, int[] passengers) {
        Monitor monitor = MONITORS.get(viewer.getUniqueId());
        return monitor == null ? passengers : monitor.withHologramPassenger(entityId, passengers);
    }

    public static void resetTarget(Player viewer, int entityId) {
        Monitor monitor = MONITORS.get(viewer.getUniqueId());
        if (monitor != null) monitor.resetTarget(entityId);
    }

    private static final class Hologram {
        private final int id;
        private final boolean mounted;
        private volatile double height;
        private volatile boolean tracked;
        private List<Double> probabilities;
        private Component text;

        private Hologram(int id, double height, boolean tracked, boolean mounted) {
            this.id = id;
            this.mounted = mounted;
            this.height = height;
            this.tracked = tracked;
        }

        private Vector3d positionAbove(Vector3d position) {
            return new Vector3d(position.x, position.y + height, position.z);
        }
    }

    private static final class Monitor {
        private final Player viewer;
        private final PlayerProfile profile;
        private final Map<Integer, Hologram> holograms = new ConcurrentHashMap<>();
        // Packet callbacks only publish reset requests. Spawn/remove remain owned by update/close.
        private final Set<Integer> pendingResets = ConcurrentHashMap.newKeySet();
        private PlatformScheduler.Task task;
        private UUID worldId;

        private Monitor(Player viewer) {
            this.viewer = viewer;
            this.profile = Players.getProfile(viewer);
        }

        private synchronized void update() {
            if (MONITORS.get(viewer.getUniqueId()) != this) return;

            drainResets();
            var user = PacketEvents.getAPI().getPlayerManager().getUser(viewer);
            if (user == null) return;

            var version = user.getPacketVersion();
            var clientVersion = PacketEvents.getAPI().getPlayerManager().getClientVersion(viewer);
            boolean textDisplay = version.isNewerThanOrEquals(ClientVersion.V_1_19_4)
                    && clientVersion.isNewerThanOrEquals(ClientVersion.V_1_19_4);
            // 1.20.2 inserted the position interpolation duration before billboard and text.
            int displayIndexOffset = version.isOlderThan(ClientVersion.V_1_20_2) ? -1 : 0;
            Location origin = viewer.getLocation();
            var world = viewer.getWorld();
            if (!world.getUID().equals(worldId)) {
                destroyAll();
                worldId = world.getUID();
            }

            Set<Integer> visible = new HashSet<>();
            for (Player target : world.getPlayers()) {
                if (target.equals(viewer) || !viewer.canSee(target)) continue;

                Location head = target.getEyeLocation();
                if (head.getWorld() != world || origin.distanceSquared(head) > RANGE_SQUARED) continue;

                int targetId = target.getEntityId();
                Vector3d position = profile.getSyncState().latestPosition(targetId);
                boolean tracked = position != null;
                double eyeHeight = target.getEyeHeight();
                if (!tracked) {
                    position = new Vector3d(head.getX(), head.getY() - eyeHeight, head.getZ());
                }

                PlayerProfile targetProfile = Players.getProfile(target);
                if (targetProfile == null) continue;
                visible.add(targetId);
                double height = eyeHeight + 0.5;
                List<Double> probabilities = targetProfile.getNeural().snapshot().activeHistory();
                Hologram existing = holograms.get(targetId);
                Component text = existing != null && probabilities.equals(existing.probabilities)
                        ? existing.text : probabilityText(probabilities);

                EntityData<?> name = textDisplay
                        ? new EntityData<>(23 + displayIndexOffset, EntityDataTypes.ADV_COMPONENT, text)
                        : new EntityData<>(2, EntityDataTypes.OPTIONAL_ADV_COMPONENT, Optional.of(text));
                Hologram hologram = holograms.get(targetId);
                if (hologram == null) {
                    int id = NEXT_ENTITY_ID.getAndDecrement();
                    hologram = new Hologram(id, height, tracked, textDisplay);
                    hologram.probabilities = List.copyOf(probabilities);
                    hologram.text = text;
                    holograms.put(targetId, hologram);
                    Vector3d spawnPosition = hologram.positionAbove(position);
                    if (textDisplay) {
                        user.sendPacket(PacketEntityPackets.spawnTextDisplay(version, id, UUID.randomUUID(), spawnPosition));
                        user.sendPacket(new WrapperPlayServerEntityMetadata(id, List.of(
                                new EntityData<>(15 + displayIndexOffset, EntityDataTypes.BYTE, (byte) 3),
                                new EntityData<>(27 + displayIndexOffset, EntityDataTypes.BYTE, (byte) (0x02 | 0x01)),
                                new EntityData<>(11 + displayIndexOffset, EntityDataTypes.VECTOR3F, new Vector3f(0, 0.8f, 0)),
                                name)));
                    } else {
                        user.sendPacket(PacketEntityPackets.spawnArmorStand(version, id, UUID.randomUUID(), spawnPosition));
                        user.sendPacket(new WrapperPlayServerEntityMetadata(id, List.of(
                                new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x20),
                                name,
                                new EntityData<>(3, EntityDataTypes.BOOLEAN, true),
                                new EntityData<>(5, EntityDataTypes.BOOLEAN, true),
                                new EntityData<>(armorStandFlagsIndex(), EntityDataTypes.BYTE, (byte) 0x10))));
                    }
                    if (textDisplay) {
                        int[] passengers = target.getPassengers().stream().mapToInt(Entity::getEntityId).toArray();
                        user.sendPacket(new WrapperPlayServerSetPassengers(
                                targetId, withHologramPassenger(targetId, passengers)));
                    }
                } else {
                    if (!textDisplay && (!tracked || !hologram.tracked || hologram.height != height)) {
                        hologram.height = height;
                        hologram.tracked = tracked;
                        move(targetId, position);
                    }
                    if (!text.equals(hologram.text)) {
                        user.sendPacket(new WrapperPlayServerEntityMetadata(hologram.id, List.of(name)));
                        hologram.text = text;
                    }
                    hologram.probabilities = List.copyOf(probabilities);
                }
            }

            sendActionbar();

            holograms.entrySet().removeIf(entry -> {
                if (visible.contains(entry.getKey())) return false;
                user.sendPacket(new WrapperPlayServerDestroyEntities(entry.getValue().id));
                return true;
            });
            drainResets();
        }

        private int[] withHologramPassenger(int entityId, int[] passengers) {
            Hologram hologram = holograms.get(entityId);
            if (hologram == null || !hologram.mounted) return passengers;
            for (int passenger : passengers) {
                if (passenger == hologram.id) return passengers;
            }

            int[] combined = Arrays.copyOf(passengers, passengers.length + 1);
            combined[passengers.length] = hologram.id;
            return combined;
        }

        private void resetTarget(int entityId) {
            if (holograms.containsKey(entityId)) pendingResets.add(entityId);
        }

        private void drainResets() {
            for (Integer entityId : pendingResets) {
                if (!pendingResets.remove(entityId)) continue;
                Hologram hologram = holograms.remove(entityId);
                if (hologram != null) PacketEvents.getAPI().getPlayerManager().sendPacketSilently(
                        viewer, new WrapperPlayServerDestroyEntities(hologram.id));
            }
        }

        private void follow(int entityId, PlayerSyncState state, Vector3d delta) {
            Hologram hologram = holograms.get(entityId);
            if (hologram == null || hologram.mounted) return;

            Vector3d position = state.latestPosition(entityId);
            if (position == null) return;
            if (delta == null || !hologram.tracked) {
                hologram.tracked = true;
                move(entityId, position);
                return;
            }

            PacketEvents.getAPI().getPlayerManager().sendPacketSilently(viewer,
                    new WrapperPlayServerEntityRelativeMove(hologram.id, delta.x, delta.y, delta.z, false));
        }

        private void move(int entityId, Vector3d position) {
            Hologram hologram = holograms.get(entityId);
            if (hologram == null) return;

            var manager = PacketEvents.getAPI().getPlayerManager();
            var user = manager.getUser(viewer);
            if (user == null) return;
            manager.sendPacketSilently(viewer, PacketEntityPackets.position(
                    user.getPacketVersion(), hologram.id, hologram.positionAbove(position), 0, 0, false));
        }

        private static String percent(double value) {
            long tenths = Math.round(value * 1000.0);
            return (tenths / 10) + "%";
        }

        private static Component probabilityText(List<Double> probabilities) {
            double avg = MathUtil.average(probabilities);
            Component text = MessageUtils.wrapColors("<gray>avg=<" + MessageUtils.probabilityColor(avg).asHexString() + ">" + percent(avg) + "</gray><dark_gray>;</dark_gray> <gray>probs=</gray>");
            List<Double> list = probabilities.subList(Math.max(0, probabilities.size() - 4), probabilities.size());
            for (int i = 0; i < list.size(); i++) {
                double prob = list.get(i);
                text = text.append(MessageUtils.wrapColors("<" + MessageUtils.probabilityColor(prob).asHexString() + ">" + percent(prob)));
                if (i < list.size() - 1) text = text.append(MessageUtils.wrapColors("<dark_gray>, </dark_gray>"));
            }
            return text;
        }

        private void sendActionbar() {
            var prediction = profile.getNeural().monitorSnapshot();
            List<Double> probabilities = prediction.history();
            if (probabilities.isEmpty()) {
                return;
            }
            double buffer = Math.round(prediction.buffer() * 10.0D) / 10.0D;
            double change = Math.round(prediction.bufferDelta() * 100.0D) / 100.0D;
            String signedChange = Math.abs(change) + (change > 0 ? "⬈" : "⬊");
            NamedTextColor changeColor = change > 0.0D ? NamedTextColor.GREEN
                    : change < 0.0D ? NamedTextColor.RED : NamedTextColor.GRAY;
            Component text = Component.text(buffer, TextColor.color(0x8EF56A))
                    .append(MessageUtils.wrapColors(String.format("<dark_gray> / <%s>%s", TextColor.color(changeColor.value()).asHexString(), signedChange)))
                    .append(MessageUtils.wrapColors("<dark_gray> / "));
            text = text.append(Component.text(Math.round(probabilities.getLast() * 100.0) + "% ", MessageUtils.probabilityColor(probabilities.getLast())));
            viewer.sendActionBar(text);
        }

        private synchronized void close() {
            if (task != null) {
                task.cancel();
                task = null;
            }
            destroyAll();
        }

        private void destroyAll() {
            var user = PacketEvents.getAPI().getPlayerManager().getUser(viewer);
            if (user != null && viewer.isOnline() && !holograms.isEmpty()) {
                user.sendPacket(new WrapperPlayServerDestroyEntities(
                        holograms.values().stream().mapToInt(hologram -> hologram.id).toArray()));
            }
            holograms.clear();
            pendingResets.clear();
        }
    }
}

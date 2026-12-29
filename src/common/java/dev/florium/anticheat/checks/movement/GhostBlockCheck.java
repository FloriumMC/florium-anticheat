package dev.florium.anticheat.checks.movement;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.compat.common.ServerCompatibility;
import dev.florium.anticheat.compat.common.VersionAdapter;
import dev.florium.anticheat.events.GroundStatusEvent;
import dev.florium.anticheat.events.ServerTickEvent;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.predictionengine.LatencyTracker;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Player;
import org.bukkit.entity.Shulker;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.BoundingBox;

import java.util.ArrayList;
import java.util.function.LongSupplier;

public class GhostBlockCheck extends Check {
    private static final long MAX_RECORD_AGE_MILLIS = 10_000L;
    private static final int MAX_RECORDS = 256;
    private static final double GROUND_TOLERANCE = 0.03125D;
    private final LongSupplier clock;

    public GhostBlockCheck(PlayerProfile profile) {
        this(profile, System::currentTimeMillis);
    }

    GhostBlockCheck(PlayerProfile profile, LongSupplier clock) {
        super(profile, "block_abuse", Category.MOVEMENT, "Network (block abuse)", "Abuse ghost blocks (aka wallclimb)");
        this.clock = clock;
    }

    final ArrayList<BlockRecord> queue = new ArrayList<>();
    private Location lastPacketPosition;
    private boolean lastClaimedGround;
    private boolean inferredGround;
    private int levelAirFrames;
    private Location lastSupportedPosition;
    private long lastPlacementAt = -1L;
    private long unsupportedSince = -1L;
    private long unsupportedAllowance;
    private Location unsupportedSetback;
    private boolean reported;
    private long lastResyncAt = -1L;

    @Override
    public void event(Object event) {
        Player player = profile.getPlayer();
        long now = clock.getAsLong();
        if (event instanceof PlayerTeleportEvent teleport && !teleport.isCancelled()
                || event instanceof PlayerChangedWorldEvent || event instanceof PlayerRespawnEvent) {
            queue.clear();
            lastPacketPosition = null;
            inferredGround = false;
            levelAirFrames = 0;
            lastSupportedPosition = null;
            lastPlacementAt = -1L;
            resetUnsupported();
        } else if (event instanceof BlockPlaceEvent placed) {
            if (!player.getUniqueId().equals(placed.getPlayer().getUniqueId()) || !placed.isCancelled()) return;
            markPlacementAttempt(now);
            prune(now, player.getWorld());
            Location position = placed.getBlockPlaced().getLocation();
            BlockRecord previous = null;
            for (BlockRecord record : queue) {
                if (record.loc.equals(position)) {
                    previous = record;
                    break;
                }
            }
            queue.remove(previous);
            if (!placed.isCancelled() && placed.canBuild()) return;
            BoundingBox bounds = placed.getBlockPlaced().getBoundingBox().clone();
            if (bounds.getVolume() <= 0.0D) return;
            Location setback = previous == null ? player.getLocation().clone() : previous.setback;
            if (previous == null) setback.setY(Math.min(setback.getY(), bounds.getMinY()));
            // Repeated clicks must not restart the latency allowance for the same ghost.
            if (queue.size() >= MAX_RECORDS) queue.removeFirst();
            queue.add(new BlockRecord(bounds, position, setback,
                    previous == null ? now : previous.createdAt,
                    previous == null ? compensationMillis(now) : previous.compensationMillis));
            // Do not unconditionally overwrite the client after a cancelled
            // placement. Other plugins may complete the placement immediately
            // after this event; a delayed replacement creates intermittent
            // ghost blocks for valid placements.
        } else if (event instanceof PacketReceiveEvent received
                && received.getPacketType() == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT) {
            WrapperPlayClientPlayerBlockPlacement packet = new WrapperPlayClientPlayerBlockPlacement(received);
            EquipmentSlot slot = packet.getHand() == InteractionHand.MAIN_HAND
                    ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND;
            if (packet.getFaceId() >= 0 && packet.getFaceId() <= 5
                    && isHoldingBlock(slot)) {
                // Rejected interactions/rate-limited uses do not necessarily fire BlockPlaceEvent.
                markPlacementAttempt(now);
            }
        } else if (event instanceof GroundStatusEvent ground && ground.getProfile() == profile) {
            // Use the shared movement path, including packets without a new position.
            Location position = ground.getTo();
            if (position != null) handleMovement(position, ground.isClaimedOnGround(),
                    ground.isPositionChanged(), now);
        } else if (event instanceof ServerTickEvent) {
            prune(now, player.getWorld());
            // A stationary client may send no new coordinates while the grace period expires.
            if (lastPacketPosition != null && (lastClaimedGround || inferredGround)) {
                checkSupport(lastPacketPosition, now);
            }
        }
    }

    void markPlacementAttempt(long now) {
        lastPlacementAt = now;
    }

    boolean isHoldingBlock(EquipmentSlot slot) {
        return profile.getPlayer().getEquipment().getItem(slot).getType().isBlock();
    }

    void handleMovement(Location position, boolean onGround, long now) {
        handleMovement(position, onGround, true, now);
    }

    private void handleMovement(Location position, boolean onGround, boolean hasPosition, long now) {
        if (!Double.isFinite(position.getX()) || !Double.isFinite(position.getY())
                || !Double.isFinite(position.getZ())) return;
        if (onGround) {
            levelAirFrames = 0;
            inferredGround = false;
        } else if (hasPosition) {
            levelAirFrames = lastPacketPosition != null
                    && Math.abs(position.getY() - lastPacketPosition.getY()) < 1.0E-7
                    ? Math.min(3, levelAirFrames + 1) : 0;
            // A client cannot disable support checks just by clearing its ground bit.
            // Count actual position frames, never repeated server ticks or rotation-only packets.
            inferredGround = levelAirFrames >= 3;
        }
        lastPacketPosition = position.clone();
        lastClaimedGround = onGround;
        Player player = profile.getPlayer();
        prune(now, player.getWorld());
        if (exempt(player)) {
            resetUnsupported();
            inferredGround = false;
            levelAirFrames = 0;
            return;
        }
        if (onGround || inferredGround) checkSupport(position, now);
    }

    private void checkSupport(Location position, long now) {
        Player player = profile.getPlayer();
        if (exempt(player)) {
            resetUnsupported();
            return;
        }
        int minChunkX = (int) Math.floor(position.getX() - 0.3D) >> 4;
        int maxChunkX = (int) Math.floor(position.getX() + 0.3D) >> 4;
        int minChunkZ = (int) Math.floor(position.getZ() - 0.3D) >> 4;
        int maxChunkZ = (int) Math.floor(position.getZ() + 0.3D) >> 4;
        for (int x = minChunkX; x <= maxChunkX; x++) {
            for (int z = minChunkZ; z <= maxChunkZ; z++) {
                if (!position.getWorld().isChunkLoaded(x, z)) return;
            }
        }
        if (hasRealSupport(position)) {
            lastSupportedPosition = position.clone();
            resetUnsupported();
            return;
        }
        BlockRecord matched = null;
        for (BlockRecord record : queue) {
            if (standsOn(record.box, position)) {
                matched = record;
                break;
            }
        }
        if (unsupportedSince < 0L) {
            if (matched == null && (lastPlacementAt < 0L
                    || now - lastPlacementAt > MAX_RECORD_AGE_MILLIS)) return;
            unsupportedSince = matched == null ? now : matched.createdAt;
            unsupportedAllowance = matched == null ? compensationMillis(now) : matched.compensationMillis;
            unsupportedSetback = lastSupportedPosition != null ? lastSupportedPosition.clone()
                    : matched != null ? matched.setback.clone() : fallbackSetback(player, position);
        }
        // One deadline covers the whole unsupported run, even when every clicked block is new.
        if (lastResyncAt < 0L || now - lastResyncAt >= 150L) {
            resyncFeet(position, player);
            lastResyncAt = now;
        }
        long age = now - unsupportedSince;
        if (age <= unsupportedAllowance) return;
        Location setback = unsupportedSetback.clone();
        Location current = player.getLocation();
        setback.setYaw(current.getYaw());
        setback.setPitch(current.getPitch());
        // A cancelled setback must not suppress the detection or flood alerts on every tick.
        if (player.teleport(setback)) {
            queue.clear();
            lastPacketPosition = null;
            inferredGround = false;
            levelAirFrames = 0;
            resetUnsupported();
        }
    }

    private void resetUnsupported() {
        unsupportedSince = -1L;
        unsupportedSetback = null;
        reported = false;
        lastResyncAt = -1L;
    }

    private static boolean exempt(Player player) {
        return player.getAllowFlight() || player.isInsideVehicle() || player.isGliding()
                || player.isSwimming() || ServerCompatibility.get().isClimbing(player) || player.isInWater()
                || player.getActivePotionEffects().stream()
                .anyMatch(effect -> "LEVITATION".equalsIgnoreCase(effect.getType().getName()));
    }

    private static Location fallbackSetback(Player player, Location position) {
        Location setback = player.getLocation().clone();
        if (hasRealSupport(setback) || setback.getY() < position.getY() - GROUND_TOLERANCE) return setback;
        // If Bukkit already accepted the ghost position, move below the fake surface.
        // Prefer the top of real support underneath, including partial blocks.
        for (double offset = 0.5D; offset <= 2.0D; offset += 0.5D) {
            Location below = position.clone().subtract(0.0D, offset, 0.0D);
            if (hasRealSupport(below)) return below;
        }
        setback.setY(position.getY() - 1.0D);
        return setback;
    }

    private static void resyncFeet(Location position, Player player) {
        World world = position.getWorld();
        for (int x = (int) Math.floor(position.getX() - 0.3D);
             x <= (int) Math.floor(position.getX() + 0.3D); x++) {
            for (int z = (int) Math.floor(position.getZ() - 0.3D);
                 z <= (int) Math.floor(position.getZ() + 0.3D); z++) {
                if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;
                for (int y = position.getBlockY() - 1; y <= position.getBlockY(); y++) {
                    Block block = world.getBlockAt(x, y, z);
                    player.sendBlockChange(block.getLocation(), block.getBlockData());
                }
            }
        }
    }

    private long compensationMillis(long now) {
        LatencyTracker.Snapshot latency = profile.getLatencyTracker().snapshot(now);
        long ping = Math.max(profile.getTransactionPing(), profile.getPlayer().getPing());
        if (latency.fresh()) ping = Math.max(ping, latency.pingMillis());
        return compensationMillis(ping, latency.fresh() ? latency.jitterMillis() : 0L);
    }

    static long compensationMillis(long ping, long jitter) {
        // RTT already includes both directions. Extra RTT and two ticks cover jitter/scheduling.
        return Math.min(3_000L, 100L + 2L * Math.clamp(ping, 0L, 1_500L)
                + 2L * Math.clamp(jitter, 0L, 500L));
    }

    private void prune(long now, World world) {
        // Blink can deliver many packets in one tick; packet counts are not elapsed time.
        queue.removeIf(record -> now - record.createdAt > MAX_RECORD_AGE_MILLIS
                || !world.equals(record.loc.getWorld()));
    }

    static boolean standsOn(BoundingBox block, Location position) {
        return VersionAdapter.standsOn(block, position, 0.3D, GROUND_TOLERANCE);
    }

    private static boolean hasRealSupport(Location position) {
        World world = position.getWorld();
        int minX = (int) Math.floor(position.getX() - 0.3D);
        int maxX = (int) Math.floor(position.getX() + 0.3D);
        int minZ = (int) Math.floor(position.getZ() - 0.3D);
        int maxZ = (int) Math.floor(position.getZ() + 0.3D);
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (!world.isChunkLoaded(x >> 4, z >> 4)) return false;
                for (int y = position.getBlockY() - 2; y <= position.getBlockY(); y++) {
                    Block block = world.getBlockAt(x, y, z);
                    if (ServerCompatibility.get().hasBlockSupport(block, position, 0.3D, GROUND_TOLERANCE)) return true;
                }
            }
        }
        BoundingBox feet = new BoundingBox(position.getX() - 0.3D, position.getY() - GROUND_TOLERANCE,
                position.getZ() - 0.3D, position.getX() + 0.3D,
                position.getY() + GROUND_TOLERANCE, position.getZ() + 0.3D);
        for (var entity : world.getNearbyEntities(feet)) {
            if ((entity instanceof Boat || entity instanceof Shulker)
                    && standsOn(entity.getBoundingBox(), position)) return true;
        }
        return false;
    }

    record BlockRecord(BoundingBox box, Location loc, Location setback, long createdAt,
                       long compensationMillis) {}

}

package dev.florium.anticheat.compat.v1_16_5;

import dev.florium.anticheat.compat.common.VersionAdapter;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.lang.reflect.Proxy;
import java.util.function.Consumer;

/** Legacy servers never access modern NMS or run movement physics. */
public final class Paper1165Adapter implements VersionAdapter {
    @Override public String name() { return "v1_16_5"; }
    @Override public boolean supportsSimulation() { return false; }
    @Override public boolean wasInPowderSnow(Player player) { return false; }
    @Override public double itemUseSpeedMultiplier(Player player) { return 1.0; }
    @Override public BlockPhysics blockPhysics(World world, int x, int y, int z) { return null; }

    @Override public boolean isClimbing(Player player) {
        return switch (player.getLocation().getBlock().getType()) {
            case LADDER, VINE, SCAFFOLDING, WEEPING_VINES, WEEPING_VINES_PLANT,
                    TWISTING_VINES, TWISTING_VINES_PLANT -> true;
            default -> false;
        };
    }

    @Override public boolean hasBlockSupport(Block block, Location feet, double halfWidth, double tolerance) {
        BoundingBox box = block.getBoundingBox();
        if (box.getVolume() <= 0 || box.getMaxY() < feet.getY() - tolerance
                || box.getMinY() > feet.getY() + tolerance) return false;
        double minX = Math.max(box.getMinX(), feet.getX() - halfWidth);
        double maxX = Math.min(box.getMaxX(), feet.getX() + halfWidth);
        double minZ = Math.max(box.getMinZ(), feet.getZ() - halfWidth);
        double maxZ = Math.min(box.getMaxZ(), feet.getZ() + halfWidth);
        if (minX >= maxX || minZ >= maxZ) return false;
        // 1.16 has no VoxelShape API. Its ray tracer still uses the precise server
        // collision shape, including the lower step of stairs and partial blocks.
        double insetX = Math.min(1.0E-6, (maxX - minX) / 4);
        double insetZ = Math.min(1.0E-6, (maxZ - minZ) / 4);
        for (double x : new double[]{minX + insetX, (minX + maxX) / 2, maxX - insetX}) {
            for (double z : new double[]{minZ + insetZ, (minZ + maxZ) / 2, maxZ - insetZ}) {
                RayTraceResult hit = block.rayTrace(
                        new Location(feet.getWorld(), x, feet.getY() + tolerance, z),
                        new Vector(0, -1, 0), tolerance * 2, FluidCollisionMode.NEVER);
                if (hit != null && hit.getHitBlockFace() == BlockFace.UP
                        && Math.abs(hit.getHitPosition().getY() - feet.getY()) <= tolerance + 1.0E-7) return true;
            }
        }
        return false;
    }

    @Override public ArmorStand spawnReplayArmorStand(Location location, Consumer<ArmorStand> configure) {
        try {
            Class<?> legacyConsumer = Class.forName("org.bukkit.util.Consumer");
            Object callback = Proxy.newProxyInstance(legacyConsumer.getClassLoader(), new Class<?>[]{legacyConsumer},
                    (proxy, method, args) -> {
                        if (method.getName().equals("accept")) { configure.accept((ArmorStand) args[0]); return null; }
                        return switch (method.getName()) {
                            case "toString" -> "Replay armor stand configuration";
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == args[0];
                            default -> null;
                        };
                    });
            return (ArmorStand) World.class.getMethod("spawn", Location.class, Class.class,
                    CreatureSpawnEvent.SpawnReason.class, legacyConsumer).invoke(
                    location.getWorld(), location, ArmorStand.class, CreatureSpawnEvent.SpawnReason.CUSTOM, callback);
        } catch (java.lang.reflect.InvocationTargetException exception) {
            throw new IllegalStateException("Could not spawn legacy replay armor stand", exception.getCause());
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Legacy armor stand spawn API is unavailable", exception);
        }
    }
}

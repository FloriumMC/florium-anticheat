package dev.florium.anticheat.compat.common;

import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.util.BoundingBox;

import java.util.UUID;
import java.util.function.Consumer;

public interface VersionAdapter {
    record BlockPhysics(double friction, double speedFactor, double jumpFactor, double bounceRestitution) {}

    default boolean sameEquipment(org.bukkit.inventory.ItemStack first, org.bukkit.inventory.ItemStack second) {
        return java.util.Objects.equals(first, second);
    }

    String name();
    default boolean supportsSimulation() { return true; }
    boolean wasInPowderSnow(Player player);
    double itemUseSpeedMultiplier(Player player);
    default double heldItemUseSpeed(Player player, boolean offHand) { return 0.2F; }
    BlockPhysics blockPhysics(World world, int x, int y, int z);
    default org.bukkit.util.Vector fluidFlow(World world, int x, int y, int z) {
        return new org.bukkit.util.Vector();
    }
    boolean isClimbing(Player player);
    boolean hasBlockSupport(Block block, Location feet, double halfWidth, double tolerance);

    static boolean standsOn(BoundingBox box, Location feet, double halfWidth, double tolerance) {
        return Math.abs(box.getMaxY() - feet.getY()) <= tolerance
                && feet.getX() + halfWidth > box.getMinX() && feet.getX() - halfWidth < box.getMaxX()
                && feet.getZ() + halfWidth > box.getMinZ() && feet.getZ() - halfWidth < box.getMaxZ();
    }

    default boolean supportsMannequins(World world) { return false; }
    default LivingEntity spawnMannequin(Location location, UUID id, String name,
            Component description, Consumer<LivingEntity> configure) {
        throw new UnsupportedOperationException("Mannequins require 1.21.9+");
    }
    default void applyMannequinPose(LivingEntity entity, Pose pose) {}
    default ArmorStand spawnReplayArmorStand(Location location, Consumer<ArmorStand> configure) {
        return location.getWorld().spawn(location, ArmorStand.class,
                org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM, configure);
    }
}

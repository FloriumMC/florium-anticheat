package dev.florium.anticheat.compat.v26_4_rc1;

import dev.florium.anticheat.compat.common.VersionAdapter;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.VoxelShape;

import java.util.function.Consumer;

public final class Paper264Adapter implements VersionAdapter {

    private static final double DEFAULT_FRICTION = 0.6;
    private static final double DEFAULT_SPEED = 1.0;
    private static final double DEFAULT_JUMP = 1.0;
    private static final double DEFAULT_BOUNCE = 0.0;

    @Override
    public String name() {
        return "v26_4";
    }

    @Override
    public boolean supportsSimulation() {
        return true;
    }

    @Override
    public boolean wasInPowderSnow(Player player) {
        return player.isInPowderedSnow();
    }

    @Override
    public double itemUseSpeedMultiplier(Player player) {
        return player.isHandRaised() ? 0.2 : 1.0;
    }

    @Override
    public BlockPhysics blockPhysics(World world, int x, int y, int z) {
        Material material = world.getBlockAt(x, y, z).getType();

        double friction = DEFAULT_FRICTION;
        double speed = DEFAULT_SPEED;
        double jump = DEFAULT_JUMP;
        double bounce = DEFAULT_BOUNCE;

        switch (material) {
            case ICE, PACKED_ICE, FROSTED_ICE -> friction = 0.98;
            case BLUE_ICE -> friction = 0.989;

            case SOUL_SAND -> speed = 0.4;

            case HONEY_BLOCK -> {
                speed = 0.4;
                jump = 0.5;
            }

            case SLIME_BLOCK -> bounce = 1.0;

            default -> {
            }
        }

        return new BlockPhysics(friction, speed, jump, bounce);
    }

    @Override
    public boolean isClimbing(Player player) {
        return player.isClimbing();
    }

    @Override
    public boolean hasBlockSupport(
            Block block,
            Location feet,
            double halfWidth,
            double tolerance
    ) {
        if (block == null || feet == null || feet.getWorld() == null) {
            return false;
        }

        if (block.isPassable()) {
            return false;
        }

        VoxelShape shape = block.getCollisionShape();

        if (shape.getBoundingBoxes().isEmpty()) {
            return false;
        }

        int blockX = block.getX();
        int blockY = block.getY();
        int blockZ = block.getZ();

        for (BoundingBox local : shape.getBoundingBoxes()) {
            BoundingBox worldBox = new BoundingBox(
                    local.getMinX() + blockX,
                    local.getMinY() + blockY,
                    local.getMinZ() + blockZ,
                    local.getMaxX() + blockX,
                    local.getMaxY() + blockY,
                    local.getMaxZ() + blockZ
            );

            if (VersionAdapter.standsOn(
                    worldBox,
                    feet,
                    halfWidth,
                    tolerance
            )) {
                return true;
            }
        }

        return false;
    }

    @Override
    public ArmorStand spawnReplayArmorStand(
            Location location,
            Consumer<ArmorStand> configure
    ) {
        return location.getWorld().spawn(
                location,
                ArmorStand.class,
                org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM,
                configure
        );
    }
}

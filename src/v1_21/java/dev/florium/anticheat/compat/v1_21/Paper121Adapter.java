package dev.florium.anticheat.compat.v1_21;

import dev.florium.anticheat.compat.common.VersionAdapter;
import net.minecraft.core.BlockPos;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;

import java.lang.reflect.Method;

public class Paper121Adapter implements VersionAdapter {
    private static final Method BOUNCE = findBounce();

    @Override public boolean sameEquipment(org.bukkit.inventory.ItemStack first, org.bukkit.inventory.ItemStack second) {
        return net.minecraft.world.item.ItemStack.matches(
                org.bukkit.craftbukkit.inventory.CraftItemStack.asNMSCopy(first),
                org.bukkit.craftbukkit.inventory.CraftItemStack.asNMSCopy(second));
    }

    @Override public String name() { return "v1_21"; }

    @Override public boolean isClimbing(Player player) { return player.isClimbing(); }

    @Override public boolean hasBlockSupport(Block block, Location feet, double halfWidth, double tolerance) {
        for (BoundingBox shape : block.getCollisionShape().getBoundingBoxes()) {
            if (VersionAdapter.standsOn(shape.clone().shift(block.getX(), block.getY(), block.getZ()),
                    feet, halfWidth, tolerance)) return true;
        }
        return false;
    }

    @Override public boolean wasInPowderSnow(Player player) {
        return ((CraftPlayer) player).getHandle().wasInPowderSnow;
    }

    @Override public double itemUseSpeedMultiplier(Player player) {
        return player.isHandRaised() ? 0.2 : 1.0;
    }

    @Override public BlockPhysics blockPhysics(World world, int x, int y, int z) {
        if (!(world instanceof CraftWorld craftWorld) || y < world.getMinHeight()
                || y >= world.getMaxHeight() || !world.isChunkLoaded(x >> 4, z >> 4)) return null;
        var block = craftWorld.getHandle().getBlockState(new BlockPos(x, y, z)).getBlock();
        double bounce = 0;
        if (BOUNCE != null) {
            try {
                Object value = BOUNCE.invoke(block);
                if (value instanceof Number number && Double.isFinite(number.doubleValue())) {
                    bounce = Math.max(0, number.doubleValue());
                }
            } catch (ReflectiveOperationException exception) {
                throw new IllegalStateException("Cannot read block bounce restitution", exception);
            }
        }
        return new BlockPhysics(block.getFriction(), block.getSpeedFactor(), block.getJumpFactor(), bounce);
    }

    @Override public org.bukkit.util.Vector fluidFlow(World world, int x, int y, int z) {
        var level = ((CraftWorld) world).getHandle();
        var pos = new BlockPos(x, y, z);
        var flow = level.getFluidState(pos).getFlow(level, pos);
        return new org.bukkit.util.Vector(flow.x, flow.y, flow.z);
    }

    private static Method findBounce() {
        try { return net.minecraft.world.level.block.Block.class.getMethod("getBounceRestitution"); }
        catch (NoSuchMethodException ignored) { return null; }
    }
}

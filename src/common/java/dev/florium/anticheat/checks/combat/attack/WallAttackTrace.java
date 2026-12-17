package dev.florium.anticheat.checks.combat.attack;

import dev.florium.anticheat.geometry.AABBHelper;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.function.Predicate;

/** Conservative obstruction test: uncertain or partially visible hits are allowed. */
final class WallAttackTrace {
    private static final double MARGIN = 0.05;

    static Block obstruction(Location eye, BoundingBox target, Predicate<Block> canObstruct) {
        if (eye.getWorld() == null || target.contains(eye.toVector())) return null;
        Vector origin = eye.toVector();
        Vector direction = eye.getDirection();
        RayTraceResult intersection = target.clone().expand(MARGIN).rayTrace(origin, direction, 6.0);
        if (intersection == null) return null;
        Block blocked = trace(eye, intersection.getHitPosition(), canObstruct);
        if (blocked == null) return null;

        // A target can be hit at an exposed edge even if its centre is hidden.
        Vector closest = AABBHelper.closest(origin, target);
        if (trace(eye, closest, canObstruct) == null || trace(eye, target.getCenter(), canObstruct) == null) return null;
        for (double x : new double[]{target.getMinX(), target.getMaxX()}) {
            for (double y : new double[]{target.getMinY(), target.getMaxY()}) {
                for (double z : new double[]{target.getMinZ(), target.getMaxZ()}) {
                    if (trace(eye, new Vector(x, y, z), canObstruct) == null) return null;
                }
            }
        }
        return blocked;
    }

    private static Block trace(Location eye, Vector point, Predicate<Block> canObstruct) {
        Vector delta = point.clone().subtract(eye.toVector());
        double length = delta.length() - MARGIN;
        if (length <= MARGIN) return null;
        RayTraceResult hit = eye.getWorld().rayTraceBlocks(eye, delta.normalize(), length,
                FluidCollisionMode.NEVER, false);
        Block block = hit == null ? null : hit.getHitBlock();
        return block != null && canObstruct.test(block) ? block : null;
    }
}

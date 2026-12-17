package dev.florium.anticheat.geometry;

import org.bukkit.Location;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

public final class AABBHelper {

    private AABBHelper() {
    }

    public static Vector closest(Location position, BoundingBox box) {
        return closest(position.toVector(), box);
    }

    public static Vector closest(Vector position, BoundingBox box) {
        return new Vector(
                Math.clamp(position.getX(), box.getMinX(), box.getMaxX()),
                Math.clamp(position.getY(), box.getMinY(), box.getMaxY()),
                Math.clamp(position.getZ(), box.getMinZ(), box.getMaxZ()));
    }

    public static double distanceSquared(Vector position, BoundingBox box) {
        double x = axisDistance(position.getX(), box.getMinX(), box.getMaxX());
        double y = axisDistance(position.getY(), box.getMinY(), box.getMaxY());
        double z = axisDistance(position.getZ(), box.getMinZ(), box.getMaxZ());
        return x * x + y * y + z * z;
    }

    public static BoundingBox shifted(
            BoundingBox box, double x, double y, double z
    ) {
        return new BoundingBox(
                box.getMinX() + x,
                box.getMinY() + y,
                box.getMinZ() + z,
                box.getMaxX() + x,
                box.getMaxY() + y,
                box.getMaxZ() + z);
    }

    private static double axisDistance(double value, double minimum, double maximum) {
        if (value < minimum) {
            return minimum - value;
        }
        if (value > maximum) {
            return value - maximum;
        }
        return 0.0D;
    }
}

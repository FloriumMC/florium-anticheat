package dev.florium.anticheat.compensated;

import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

public record CHitbox(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
    private static final double PADDING = 0.0625;

    public CHitbox(BoundingBox bounds) {
        this(bounds.getMinX(), bounds.getMinY(), bounds.getMinZ(),
                bounds.getMaxX(), bounds.getMaxY(), bounds.getMaxZ());
    }

    public BoundingBox toBoundingBox() {
        return new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ);
    }

    public static CHitbox swept(double x, double y, double z, double toX, double toY, double toZ,
                               double width, double height) {
        double radius = width / 2 + PADDING;
        return new CHitbox(Math.min(x, toX) - radius, Math.min(y, toY) - PADDING, Math.min(z, toZ) - radius,
                Math.max(x, toX) + radius, Math.max(y, toY) + height + PADDING, Math.max(z, toZ) + radius);
    }

    public boolean withinReach(Vector eye, double reach) {
        double x = eye.getX() - Math.clamp(eye.getX(), minX, maxX);
        double y = eye.getY() - Math.clamp(eye.getY(), minY, maxY);
        double z = eye.getZ() - Math.clamp(eye.getZ(), minZ, maxZ);
        return x * x + y * y + z * z <= reach * reach;
    }

    public boolean intersects(Vector eye, Vector direction, double reach) {
        double near = 0, far = reach / direction.length();
        double x = eye.getX(), y = eye.getY(), z = eye.getZ();
        double dx = direction.getX(), dy = direction.getY(), dz = direction.getZ();
        if (dx == 0) {
            if (x < minX || x > maxX) return false;
        } else {
            double a = (minX - x) / dx, b = (maxX - x) / dx;
            near = Math.max(near, Math.min(a, b));
            far = Math.min(far, Math.max(a, b));
        }
        if (dy == 0) {
            if (y < minY || y > maxY) return false;
        } else {
            double a = (minY - y) / dy, b = (maxY - y) / dy;
            near = Math.max(near, Math.min(a, b));
            far = Math.min(far, Math.max(a, b));
        }
        if (dz == 0) {
            if (z < minZ || z > maxZ) return false;
        } else {
            double a = (minZ - z) / dz, b = (maxZ - z) / dz;
            near = Math.max(near, Math.min(a, b));
            far = Math.min(far, Math.max(a, b));
        }
        return near <= far;
    }
}

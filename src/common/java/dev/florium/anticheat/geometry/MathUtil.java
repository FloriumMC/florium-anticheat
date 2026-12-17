package dev.florium.anticheat.geometry;

import dev.florium.anticheat.player.rotation.Rotation;
import org.bukkit.Location;
import org.bukkit.util.Vector;

import java.util.Collection;
import java.util.HashSet;

public final class MathUtil {
    private MathUtil() {}

    public static double average(Collection<? extends Number> samples) {
        return samples.stream().mapToDouble(Number::doubleValue).average().orElse(0);
    }

    public static int distinctCount(Collection<?> samples) {
        return new HashSet<>(samples).size();
    }

    /** Shortest signed turn in [-180, 180). */
    public static double wrapDegrees(double angle) {
        double turn = angle % 360;
        if (turn >= 180) return turn - 360;
        if (turn < -180) return turn + 360;
        return turn;
    }

    public static float wrapDegrees(float angle) {
        return (float) wrapDegrees((double) angle);
    }

    public static double horizontalDistance(Location from, Location to) {
        return Math.hypot(to.getX() - from.getX(), to.getZ() - from.getZ());
    }

    public static double distance(Location from, Location to) {
        double dx = to.getX() - from.getX();
        double dy = to.getY() - from.getY();
        return Math.hypot(Math.hypot(dx, dy), to.getZ() - from.getZ());
    }

    public static double yawTo(double dx, double dz) {
        return Math.toDegrees(Math.atan2(dz, dx)) - 90;
    }

    public static double pitchTo(double dy, double horizontalDistance) {
        return -Math.toDegrees(Math.atan2(dy, horizontalDistance));
    }

    public record Bearing(double yaw, double pitch) {}

    public static Bearing bearing(Location from, Location to) {
        double yaw = yawTo(to.getX() - from.getX(), to.getZ() - from.getZ());
        double pitch = pitchTo(to.getY() - from.getY(), horizontalDistance(from, to));
        return new Bearing(yaw, pitch);
    }

    public static Rotation calculate(Vector offset) {
        double horizontal = Math.hypot(offset.getX(), offset.getZ());
        float yaw = (float) Math.toDegrees(Math.atan2(offset.getZ(), offset.getX())) - 90;
        return new Rotation(wrapDegrees(yaw), (float) pitchTo(offset.getY(), horizontal));
    }

    public static Vector toVec(float yaw, float pitch) {
        double azimuth = Math.toRadians(yaw);
        double elevation = Math.toRadians(pitch);
        double horizontal = Math.cos(elevation);
        return new Vector(-horizontal * Math.sin(azimuth), -Math.sin(elevation), horizontal * Math.cos(azimuth));
    }
}

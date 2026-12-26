package dev.florium.anticheat.checks.neural.aim;

import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;

import java.util.UUID;

/** Position metadata for a tick and the next tick's movement calculation. */
record AimTargetFeatures(double distance, double horizontalMovement, Location location, long capturedAt,
                         boolean geometryValid, double yawError, double pitchError,
                         double yawStep, double pitchStep, double bearingYaw, double bearingPitch) {
    private static final long GEOMETRY_MAX_AGE_MILLIS = 125;
    static final AimTargetFeatures MISSING = new AimTargetFeatures(0, 0, null, 0, false, 0, 0, 0, 0, 0, 0);

    static AimTargetFeatures capture(Location attacker, boolean attackerSneaking, long capturedAt,
                                     Entity entity, AimPositionHistory.Snapshot practiceSnapshot, AimTargetFeatures previous) {
        UUID targetId = entity.getUniqueId();
        AimPositionHistory.Snapshot snapshot = practiceSnapshot != null ? practiceSnapshot
                : AimPositionHistory.at(targetId, capturedAt, GEOMETRY_MAX_AGE_MILLIS);
        Location target = snapshot == null ? null : snapshot.location();
        boolean aligned = target != null;
        if (target == null) {
            // A stationary target may have no recent movement packet in the history.
            PlayerProfile profile = Players.find(targetId);
            Location fallback = profile == null ? null : profile.getTo();
            if (fallback != null && fallback.getWorld() != null) {
                target = fallback.clone();
            } else {
                target = entity.getLocation();
            }
        }
        if (target == null || !attacker.getWorld().equals(target.getWorld())) {
            return MISSING;
        }

        double movement = 0.0D;
        if (previous.location != null && previous.location.getWorld().equals(target.getWorld())
                && capturedAt - previous.capturedAt <= 250L) {
            movement = MathUtil.horizontalDistance(previous.location, target);
            if (movement > 3.0D) {
                return MISSING;
            }
        }
        double distance = attacker.distance(target);
        if (!Double.isFinite(distance) || distance > 16.0D) return MISSING;
        double dx = target.getX() - attacker.getX(), dz = target.getZ() - attacker.getZ();
        double horizontal = Math.hypot(dx, dz);
        if (!aligned || horizontal < 1.0E-4D || distance > 8.0D) {
            return new AimTargetFeatures(distance, movement, target, capturedAt, false, 0, 0, 0, 0, 0, 0);
        }
        double eyeHeight = attackerSneaking ? 1.27D : 1.62D;
        double targetHeight = entity instanceof Mob ? entity.getHeight() * 0.5D : snapshot.sneaking() ? 0.75D : 0.90D;
        double bearingYaw = MathUtil.yawTo(dx, dz);
        double bearingPitch = MathUtil.pitchTo(target.getY() + targetHeight - attacker.getY() - eyeHeight, horizontal);
        double yawError = MathUtil.wrapDegrees(bearingYaw - attacker.getYaw());
        double pitchError = Math.clamp(bearingPitch - attacker.getPitch(), -180.0D, 180.0D);
        boolean consecutive = previous.geometryValid && capturedAt - previous.capturedAt <= GEOMETRY_MAX_AGE_MILLIS;
        double yawStep = consecutive ? MathUtil.wrapDegrees(bearingYaw - previous.bearingYaw) : 0;
        double pitchStep = consecutive ? bearingPitch - previous.bearingPitch : 0;
        return new AimTargetFeatures(distance, movement, target, capturedAt, true,
                yawError, pitchError, yawStep, pitchStep, bearingYaw, bearingPitch);
    }
}

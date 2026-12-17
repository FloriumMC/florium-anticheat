package dev.florium.anticheat.checks.neural.aim;

import dev.florium.anticheat.api.neural.AimCapture;
import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.player.rotation.Rotation;
import org.bukkit.Location;

import java.util.List;

/** References are read synchronously into immutable numeric columns before queuing. */
record AimInputFrame(Location actor, Rotation delta, AimKinematics.Motion motion, AimTargetFeatures target,
                     long deltaMillis, double movement, boolean rotationChanged,
                     boolean attack, boolean sneaking, boolean mixedTargets) {
    static NeuralWindow window(List<AimInputFrame> frames) {
        return NeuralWindow.from(frames)
                .field("deltaYaw", f -> f.delta.yaw())
                .field("deltaPitch", f -> f.delta.pitch())
                .field("targetValid", f -> f.target.location() != null ? 1 : 0)
                .field("attackPhase", f -> f.attack ? 0 : 1)
                .field("deltaMillis", AimInputFrame::deltaMillis)
                .field("distance", f -> f.target.distance())
                .field("actorHorizontalMovement", AimInputFrame::movement)
                .field("targetHorizontalMovement", f -> f.target.horizontalMovement())
                .field("rotationChanged", f -> f.rotationChanged ? 1 : 0)
                .field("ticksSinceAttack", f -> f.attack ? 0 : f.motion.ticksSinceAttack())
                .field("accelYaw", f -> f.motion.accelYaw())
                .field("accelPitch", f -> f.motion.accelPitch())
                .field("targetYawError", f -> f.target.geometryValid() ? f.target.yawError() : AimCapture.UNAVAILABLE_TARGET_YAW)
                .field("targetPitchError", f -> f.target.pitchError())
                .field("targetYawStep", f -> f.target.yawStep())
                .field("targetPitchStep", f -> f.target.pitchStep())
                .field("yaw", f -> f.actor.getYaw())
                .field("pitch", f -> f.actor.getPitch())
                .field("sneaking", f -> f.sneaking ? 1 : 0)
                .field("mixedTargets", f -> f.mixedTargets ? 1 : 0)
                .field("targetGeometryValid", f -> f.target.geometryValid() ? 1 : 0)
                .field("bearingYaw", f -> f.target.bearingYaw())
                .field("bearingPitch", f -> f.target.bearingPitch())
                .field("targetOffsetX", f -> f.target.location() == null ? 0 : f.target.location().getX() - f.actor.getX())
                .field("targetOffsetY", f -> f.target.location() == null ? 0 : f.target.location().getY() - f.actor.getY())
                .field("targetOffsetZ", f -> f.target.location() == null ? 0 : f.target.location().getZ() - f.actor.getZ())
                .build("aim");
    }
}

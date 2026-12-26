package dev.florium.anticheat.checks.neural.crystal.adapters;

import dev.florium.anticheat.checks.neural.crystal.CrystalInputFrame;
import dev.florium.anticheat.events.MovementFrameEvent;

/** Motion and action ages advance once per movement packet, independently of server ticks. */
public final class CrystalMotion {
    private double previousYaw, previousPitch;
    private long lastMovement = -1, lastRotation = -1;
    private long sinceAttack = 255, sincePlace = 255;

    public CrystalInputFrame sample(MovementFrameEvent frame, boolean placement, int attacks,
                                    double distance, double matchedDelay, boolean matched,
                                    double errorYaw, double errorPitch, double switchYaw, double switchPitch,
                                    double attackInterval) {
        long now = frame.capturedAt();
        boolean first = lastMovement < 0;
        long millis = first ? 50 : Math.max(0, now - lastMovement);
        double yaw = frame.delta().yaw(), pitch = frame.delta().pitch();
        double accelYaw = first ? 0 : yaw - previousYaw;
        double accelPitch = first ? 0 : pitch - previousPitch;
        int reversals = yaw * previousYaw < 0 || pitch * previousPitch < 0 ? 1 : 0;
        if (yaw != 0 || pitch != 0) lastRotation = now;
        long idleMillis = lastRotation < 0 ? 2000 : Math.clamp(now - lastRotation, 0, 2000);
        previousYaw = yaw;
        previousPitch = pitch;
        lastMovement = now;
        sinceAttack = attacks > 0 ? 0 : Math.min(255, sinceAttack + 1);
        sincePlace = placement ? 0 : Math.min(255, sincePlace + 1);
        return new CrystalInputFrame(millis, placement, attacks, yaw, pitch, distance,
                matchedDelay, matched, Math.abs(yaw), Math.abs(pitch), Math.hypot(yaw, pitch),
                Math.hypot(accelYaw, accelPitch), reversals, frame.rotationChanged() ? 1 : 0,
                errorYaw, errorPitch, switchYaw, switchPitch, attackInterval,
                idleMillis, accelYaw, accelPitch, attacks > 0, sinceAttack, sincePlace);
    }

    public void reset() {
        previousYaw = previousPitch = 0;
        lastMovement = lastRotation = -1;
        sinceAttack = sincePlace = 255;
    }
}

package dev.florium.anticheat.checks.neural.aim;

/** Keep acceleration continuous across overlapping windows of the same recording. */
final class AimKinematics {
    private static final int MAX_ATTACK_AGE = 255;

    record Motion(int ticksSinceAttack, float accelYaw, float accelPitch) {}

    private float previousYaw;
    private float previousPitch;
    private boolean hasPrevious;
    private int ticksSinceAttack = MAX_ATTACK_AGE;

    Motion tick(float yaw, float pitch) {
        float yawAcceleration = hasPrevious ? yaw - previousYaw : 0;
        float pitchAcceleration = hasPrevious ? pitch - previousPitch : 0;
        previousYaw = yaw;
        previousPitch = pitch;
        hasPrevious = true;
        ticksSinceAttack = Math.min(MAX_ATTACK_AGE, ticksSinceAttack + 1);
        return new Motion(ticksSinceAttack, yawAcceleration, pitchAcceleration);
    }

    void attack() {
        ticksSinceAttack = 0;
    }

    void clear() {
        hasPrevious = false;
        ticksSinceAttack = MAX_ATTACK_AGE;
    }
}

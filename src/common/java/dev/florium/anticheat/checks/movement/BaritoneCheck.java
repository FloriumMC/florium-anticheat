package dev.florium.anticheat.checks.movement;

import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.events.RotationEvent;
import dev.florium.anticheat.player.PlayerProfile;

public class BaritoneCheck extends Check {
    private int steps, ticks, corrections, reversals, turns;
    private double step, lastCorrection;
    private boolean leveled;
    private long lastTime;

    private final float[] angles = new float[8];
    private final long[] times = new long[8];
    private int angleCount;

    private int completed, samples, changes, targetReversals, magnitudes;
    private double previous, drift, yawTravel;
    private long started;
    private boolean tracking, snapped, reported;

    public BaritoneCheck(PlayerProfile profile) {
        super(profile, "baritone", Category.MOVEMENT, "Baritone", "Repeated automated look corrections.");
    }

    @Override
    public void event(Object event) {
        if (!(event instanceof RotationEvent rotation)) return;
        var from = rotation.getFrom();
        var to = rotation.getTo();
        if (sample(System.currentTimeMillis(), from.yaw(), to.yaw(), from.pitch(), to.pitch())) {
            alert("Repeated automated look corrections", 1);
        }
    }

    private void clearNavigation() {
        steps = turns = 0;
        leveled = false;
        clearLeg();
    }

    private void clearLeg() {
        ticks = corrections = reversals = 0;
        lastCorrection = 0;
    }

    boolean sample(long now, float fromYaw, float yaw, float fromPitch, float pitch) {
        if (now < lastTime || now - lastTime > 1500) angleCount = 0;
        if (now < lastTime || now - lastTime > 250) {
            clearNavigation();
            clearTarget();
        }
        lastTime = now;
        if (!Float.isFinite(yaw) || !Float.isFinite(fromYaw)
                || !(Math.abs(fromPitch) <= 90 && Math.abs(pitch) <= 90)) {
            clearNavigation();
            clearTarget();
            angleCount = 0;
            return false;
        }
        double delta = Math.IEEEremainder((double) yaw - fromYaw, 360);
        if (repeatedPitch(now, fromPitch, pitch)
                || targetLock(now, delta, fromPitch, pitch) || navigation(delta, yaw, fromPitch, pitch)) {
            clearNavigation();
            clearTarget();
            reported = true;
            angleCount = 0;
            return true;
        }
        return false;
    }

    private boolean navigation(double delta, float yaw, float fromPitch, float pitch) {
        // LookBehavior.nudgeToLevel moves by one degree, rounded to mouse sensitivity.
        if (fromPitch < -20 || fromPitch > 10) {
            double amount = fromPitch < -20 ? pitch - fromPitch : fromPitch - pitch;
            if (amount < 0.72 || amount > 1.28) {
                clearNavigation();
                return false;
            }
            if (steps == 0 || Math.abs(amount - step) > 0.015) {
                clearNavigation();
                step = amount;
            }
            steps++;
            leveled = steps >= 8 && pitch >= -20 && pitch <= 10;
            return false;
        }
        steps = 0;
        if (pitch != fromPitch) {
            clearNavigation();
            return false;
        }

        // Require long, noisy runs along the block grid on both sides of each snap.
        if (Math.abs(delta) >= 35 && Math.abs(Math.IEEEremainder(delta, 45)) <= 3) {
            if (confirmedLeg()) turns++;
            else clearNavigation();
            clearLeg();
            return false;
        }
        if ((!leveled && Math.abs(Math.IEEEremainder(yaw, 45)) > 1.6) || Math.abs(delta) > 2.6) {
            clearNavigation();
            return false;
        }
        ticks++;
        if (Math.abs(delta) >= 0.08) {
            if (delta * lastCorrection < 0) reversals++;
            lastCorrection = delta;
            corrections++;
        }
        if ((leveled || turns >= 3) && confirmedLeg()) {
            return true;
        }
        if (ticks >= 120 || (leveled && ticks >= 30)) clearNavigation();
        return false;
    }

    private boolean confirmedLeg() {
        return ticks >= 20 && corrections * 4 >= ticks * 3 && reversals * 2 >= corrections;
    }

    // Count returns to distinct pitch angles, not packets spent on a single target.
    private boolean repeatedPitch(long now, float from, float pitch) {
        // Mouse movement against the vertical clamp also repeats exactly.
        if (Math.abs(pitch) == 90) return false;
        double change = Math.abs(pitch - from);
        if (change <= 0.003) return false;
        if (change < 6) {
            angleCount = 0;
            return false;
        }
        int start = 0;
        while (start < angleCount && (angleCount - start == angles.length || now - times[start] > 10_000)) start++;
        if (start > 0) {
            angleCount -= start;
            System.arraycopy(angles, start, angles, 0, angleCount);
            System.arraycopy(times, start, times, 0, angleCount);
        }
        angles[angleCount] = pitch;
        times[angleCount++] = now;
        if (angleCount < 6) return false;

        int matched = 0, repeatedLevels = 0;
        for (int i = 0; i < angleCount; i++) {
            if ((matched & (1 << i)) != 0) continue;
            boolean repeated = false;
            for (int j = i + 1; j < angleCount; j++) {
                if ((matched & (1 << j)) == 0 && Math.abs(angles[i] - angles[j]) <= 0.003) {
                    matched |= 1 << j;
                    repeated = true;
                }
            }
            if (repeated) repeatedLevels++;
        }
        return repeatedLevels >= 3;
    }

    private void clearTarget() {
        tracking = false;
        reported = false;
        completed = 0;
    }

    private void beginTarget(long now, boolean snap) {
        if (!snap || !tracking || !snapped || !confirmedTarget()) {
            completed = 0;
            started = now;
        } else {
            completed++;
        }
        tracking = true;
        snapped = snap;
        samples = changes = targetReversals = magnitudes = 0;
        previous = drift = yawTravel = 0;
    }

    private boolean targetLock(long now, double yawDelta, float fromPitch, float pitch) {
        double change = Math.abs(pitch - fromPitch);
        if (reported && change <= 0.003) return false;
        reported = false;
        if (tracking && now - started > 6000) clearTarget();
        double magnitude = Math.abs(yawDelta);
        if (change >= 6 || (change >= 2 && magnitude >= 10)) {
            beginTarget(now, true);
            return false;
        }
        if (change > 0.003 || magnitude > 2.6) {
            clearTarget();
            return false;
        }
        // A rotation stream can start mid-block, with no initial pitch snap.
        if (!tracking) {
            if (Math.abs(pitch) < 12 || magnitude < 0.08) return false;
            beginTarget(now, false);
        }
        drift += yawDelta;
        if (Math.abs(drift) > 5) {
            clearTarget();
            return false;
        }
        samples++;
        yawTravel += magnitude;
        if (magnitude >= 0.08) {
            magnitudes |= 1 << (int) Math.round(magnitude * 10);
            if (previous * yawDelta < 0) targetReversals++;
            previous = yawDelta;
            changes++;
        }
        // RotationUtils aims at a block or face, then LookBehavior rounds to
        // mouse steps. Neither the absolute angle nor its sign identifies a bot.
        int minimum = snapped && Math.abs(pitch) < 90 ? 16 : 24;
        return (completed >= 2 && confirmedTarget())
                || (samples >= minimum && yawTravel >= 4 && changes * 5 >= samples * 4 && targetReversals * 2 >= changes
                && Integer.bitCount(magnitudes) >= 4 && Math.abs(drift) <= 2);
    }

    private boolean confirmedTarget() {
        return samples >= 6 && yawTravel >= 1.5 && changes * 4 >= samples * 3 && targetReversals * 3 >= changes
                && Integer.bitCount(magnitudes) >= 3;
    }
}

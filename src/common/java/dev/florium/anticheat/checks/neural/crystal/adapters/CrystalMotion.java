package dev.florium.anticheat.checks.neural.crystal.adapters;

import dev.florium.anticheat.checks.neural.crystal.CrystalInputFrame;

import java.util.ArrayDeque;
import java.util.Deque;

/** Packet rotation history for crystal ticks. Opposite turns must not cancel travel or peaks. */
public final class CrystalMotion {
    private record Turn(double yaw, double pitch, long time) { }
    private final Deque<Turn> turns = new ArrayDeque<>();
    private double previousYaw, previousPitch;
    private double lookYaw, lookPitch, accelYaw, accelPitch;
    private long lastRotation;
    private boolean known;

    public void rotate(double deltaYaw, double deltaPitch, double toYaw, double toPitch, long now) {
        if (!Double.isFinite(deltaYaw) || !Double.isFinite(deltaPitch)
                || !Double.isFinite(toYaw) || !Double.isFinite(toPitch)) return;
        trim(now);
        if (turns.size() >= 128) turns.removeFirst();
        turns.addLast(new Turn(deltaYaw, deltaPitch, now));

        accelYaw = known ? deltaYaw - previousYaw : 0;
        accelPitch = known ? deltaPitch - previousPitch : 0;
        previousYaw = deltaYaw;
        previousPitch = deltaPitch;

        lookYaw = toYaw;
        lookPitch = toPitch;
        known = true;
        if (deltaYaw != 0 || deltaPitch != 0) lastRotation = now;
    }

    public double lookYaw(double fallback) { return known ? lookYaw : fallback; }
    public double lookPitch(double fallback) { return known ? lookPitch : fallback; }

    public CrystalInputFrame sample(double millis, boolean placement, int attacks, double distance, double matchedDelay, boolean matched,
                             double errorYaw, double errorPitch, double switchYaw, double switchPitch,
                             double attackInterval, long now, boolean attacked, long ticksSinceAttack, long ticksSincePlace) {
        // The first action must not accumulate minutes of unrelated pre-combat camera movement.
        trim(now);
        double yaw = 0, pitch = 0, yawTravel = 0, pitchTravel = 0;
        double peak = 0, acceleration = 0;
        int reversals = 0;
        Turn previous = null;
        for (Turn turn : turns) {
            yaw += turn.yaw;
            pitch += turn.pitch;
            yawTravel += Math.abs(turn.yaw);
            pitchTravel += Math.abs(turn.pitch);
            peak = Math.max(peak, Math.hypot(turn.yaw, turn.pitch));
            if (previous != null) {
                double change = Math.hypot(turn.yaw - previous.yaw, turn.pitch - previous.pitch);
                acceleration = Math.max(acceleration, change);
                if (turn.yaw * previous.yaw < 0 || turn.pitch * previous.pitch < 0) reversals++;
            }
            previous = turn;
        }
        double idleMillis = lastRotation == 0 ? 2000 : Math.clamp((now - lastRotation) / 1_000_000.0, 0, 2000);
        return new CrystalInputFrame(millis, placement, attacks, yaw, pitch, distance,
                matchedDelay, matched, yawTravel, pitchTravel, peak, acceleration, reversals, turns.size(),
                errorYaw, errorPitch, switchYaw, switchPitch, attackInterval,
                idleMillis, accelYaw, accelPitch, attacked, ticksSinceAttack, ticksSincePlace);
    }

    public void endTick() { turns.clear(); }

    private void trim(long now) {
        while (!turns.isEmpty() && now - turns.getFirst().time > 500_000_000L) turns.removeFirst();
    }

    public void reset() {
        endTick();
        known = false;
        lastRotation = 0;
        accelYaw = accelPitch = 0;
    }

}

package dev.florium.anticheat.checks.movement;

import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.events.RotationEvent;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.RecentHistory;
import dev.florium.anticheat.player.rotation.Rotation;

import java.util.HashSet;
import java.util.Set;

public final class RotationPatternCheck extends Check {
    private static final int WINDOW_SIZE = 50;
    private static final int HISTORY_SIZE = 5;
    private final RecentHistory<Sweep> history = new RecentHistory<>(HISTORY_SIZE);
    private Sweep current = new Sweep();
    private int buffer;

    public RotationPatternCheck(PlayerProfile profile) {
        super(profile, "complex_machine", Category.MOVEMENT, "Complex (machine moves)", "Player moves and rotations analysis");
        localCfg.put("vl", 30);
        localCfg.put("vl_long", 20);
    }

    @Override
    public void event(Object event) {
        if (!(event instanceof RotationEvent rotation)) return;
        Rotation delta = rotation.getDelta();
        boolean continuous = Math.abs(delta.pitch()) < 10 && Math.abs(profile.getTo().getPitch()) < 89.9f;
        if (!continuous || profile.isIgnoreFirstTick() || profile.getPlayer().getVehicle() != null) {
            reset();
            return;
        }
        current.add(delta);
        if (current.samples < WINDOW_SIZE) return;
        if (current.reverses()) {
            reset();
            return;
        }
        history.add(current);
        if (history.size() == HISTORY_SIZE) checkHistory();
        profile.debug("&8Rotation sweep " + current);
        if (current.repetitive()) {
            buffer += 3;
            if (buffer > 5) {
                alert("Machine-like rotations " + current, ((Number) localCfg.get("vl")).floatValue());
                buffer = 3;
            }
        } else if (buffer > 0) {
            buffer--;
        }
        current = new Sweep();
    }

    private void reset() {
        current = new Sweep();
        history.clear();
        buffer = 0;
    }

    private void checkHistory() {
        var yaw = new Range();
        var pitch = new Range();
        double distinct = 0, yawSpan = 0, pitchSpan = 0, travel = 0;
        for (Sweep sweep : history) {
            yaw.include(sweep.yaw);
            pitch.include(sweep.pitch);
            distinct += sweep.pitches.size();
            yawSpan += sweep.yaw.span();
            pitchSpan += sweep.pitch.span();
            travel += sweep.travel;
        }
        // A player can reverse direction between two otherwise uniform sweeps.
        if (yaw.reverses() || pitch.reverses()) return;

        double mean = distinct / HISTORY_SIZE;
        double variance = 0;
        for (Sweep sweep : history) {
            double deviation = sweep.pitches.size() - mean;
            variance += deviation * deviation;
        }
        double spread = roundedMean(variance);
        double count = roundedMean(distinct);
        double horizontal = roundedMean(yawSpan);
        double vertical = roundedMean(pitchSpan);
        double distance = roundedMean(travel);
        String summary = "[variance=" + spread + ", distinct=" + count + ", yaw=" + horizontal
                + ", pitch=" + vertical + ", travel=" + distance + "]";
        profile.debug("&7Rotation history " + summary);
        if (spread < 4 && count < 48 && horizontal < 3 && vertical < 3 && distance > 100) {
            alert("Machine-like rotations (long) " + summary, ((Number) localCfg.get("vl_long")).floatValue());
        }
    }

    // Existing thresholds use the upward-rounded mean.
    private static double roundedMean(double sum) {
        return Math.ceil(sum / HISTORY_SIZE * 100) / 100;
    }

    static final class Sweep {
        private final Range yaw = new Range();
        private final Range pitch = new Range();
        private final Set<Float> pitches = new HashSet<>();
        private float travel;
        private int samples;

        void add(Rotation delta) {
            yaw.add(delta.yaw());
            pitch.add(delta.pitch());
            pitches.add(delta.pitch());
            travel += Math.abs(delta.yaw());
            samples++;
        }

        boolean reverses() {
            return yaw.reverses() || pitch.reverses();
        }

        boolean repetitive() {
            boolean level = Math.max(Math.abs(pitch.min), Math.abs(pitch.max)) < 0.009;
            return level
                    ? yaw.span() < 0.01 && pitches.size() < WINDOW_SIZE && travel > 4
                    : pitch.span() < 0.01 && pitches.size() < 15 && travel > 30;
        }

        @Override
        public String toString() {
            return "[yaw=" + yaw.span() + ", pitch=" + pitch.span() + ", distinct=" + pitches.size()
                    + ", travel=" + travel + "]";
        }
    }

    private static final class Range {
        private double min = Double.POSITIVE_INFINITY;
        private double max = Double.NEGATIVE_INFINITY;

        void add(double value) {
            min = Math.min(min, value);
            max = Math.max(max, value);
        }

        void include(Range range) {
            add(range.min);
            add(range.max);
        }

        double span() {
            return max - min;
        }

        boolean reverses() {
            return min < -0.009 && max > 0.009;
        }
    }
}

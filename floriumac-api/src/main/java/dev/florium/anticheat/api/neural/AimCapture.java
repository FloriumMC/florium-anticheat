package dev.florium.anticheat.api.neural;

import java.util.ArrayList;
import java.util.List;

/** Aim capture layout, validation and compatibility with persisted samples. */
public final class AimCapture {
    public static final int WINDOW_TICKS = 32;
    public static final int ROTATION_CHANNELS = 12;
    public static final int TARGET_YAW_ERROR = 12;
    public static final int TARGET_PITCH_ERROR = 13;
    public static final int TARGET_YAW_STEP = 14;
    public static final int TARGET_PITCH_STEP = 15;
    /** v9 uses an out-of-range yaw error for unavailable geometry. */
    public static final double UNAVAILABLE_TARGET_YAW = NeuralSchema.UNAVAILABLE_TARGET_YAW;
    public static final int GEOMETRY_VALID = 16;
    public static final int TRACKING_CHANNELS = 17;

    public static final NeuralSchema TICK = new NeuralSchema("aim", "aim-tick-v9", List.of(
            "deltaYaw", "deltaPitch", "targetValid", "attackPhase", "deltaMillis", "distance",
            "actorHorizontalMovement", "targetHorizontalMovement", "rotationChanged",
            "ticksSinceAttack", "accelYaw", "accelPitch",
            "targetYawError", "targetPitchError", "targetYawStep", "targetPitchStep"), 32);
    /** Same columns as v9, with 1 for an attack and 0 for idle. */
    public static final NeuralSchema PACKETS = new NeuralSchema("aim", "aim-tick-v10", TICK.channels(), WINDOW_TICKS);
    public static final NeuralSchema NANO = new NeuralSchema("aim", "aim-nano-v1", List.of(
            "deltaYaw", "deltaPitch", "attackPhase",
            "ticksSinceAttack", "accelYaw", "accelPitch"), 32);

    private static final NeuralSchema AIM_V6 = new NeuralSchema("aim", "aim-tick-v6", List.of(
            "deltaYaw", "deltaPitch", "hitboxYawError", "hitboxPitchError",
            "targetValid", "attackPhase", "deltaMillis", "distance",
            "actorHorizontalMovement", "targetHorizontalMovement", "bearingYawDelta", "bearingPitchDelta",
            "rotationChanged", "ticksSinceAttack", "accelYaw", "accelPitch"), 32);
    private static final NeuralSchema AIM_V7 = new NeuralSchema("aim", "aim-tick-v7", List.of(
            "deltaYaw", "deltaPitch",
            "targetValid", "attackPhase", "deltaMillis", "distance",
            "actorHorizontalMovement", "targetHorizontalMovement",
            "rotationChanged",
            "ticksSinceAttack", "accelYaw", "accelPitch"), 32);
    private static final NeuralSchema AIM_V8 = new NeuralSchema("aim", "aim-tick-v8", java.util.stream.Stream.concat(
            AIM_V7.channels().stream(), java.util.stream.Stream.of(
                    "targetYawError", "targetPitchError", "targetYawStep", "targetPitchStep",
                    "targetGeometryValid")).toList(), 32);

    private AimCapture() { }

    public static NeuralSchema readSchema(String version) {
        if (PACKETS.version().equals(version)) return PACKETS;
        if (TICK.version().equals(version)) return TICK;
        if (NANO.version().equals(version)) return NANO;
        if (AIM_V8.version().equals(version)) return AIM_V8;
        if (AIM_V7.version().equals(version)) return AIM_V7;
        if (AIM_V6.version().equals(version)) return AIM_V6;
        throw new IllegalArgumentException("Unsupported Aim featureSchema: " + version);
    }

    /** Only for unversioned archives that predate the current 16-channel layout. */
    public static NeuralSchema archivedSchema(int width) {
        if (width == AIM_V8.channels().size()) return AIM_V8;
        if (width == AIM_V7.channels().size()) return AIM_V7;
        if (width == AIM_V6.channels().size()) return AIM_V6;
        throw new IllegalArgumentException("Unsupported archived Aim channel count: " + width);
    }

    public static NeuralSchema storageSchema(NeuralSchema capture) {
        return TICK.equals(capture) || PACKETS.equals(capture) ? AIM_V8 : capture;
    }

    /** The caller validates the wire shape before conversion. */
    public static List<List<Double>> toStorage(NeuralSchema capture, List<List<Double>> channels) {
        if (!TICK.equals(capture) && !PACKETS.equals(capture)) return channels;
        var stored = new ArrayList<>(channels);
        // The positional v8 archive is immutable and still uses zero on hit.
        if (PACKETS.equals(capture)) {
            stored.set(3, channels.get(3).stream().map(value -> {
                if (value != 0 && value != 1) throw new IllegalArgumentException("attackPhase must be binary");
                return 1.0 - value;
            }).toList());
        }
        var yawErrors = new ArrayList<>(channels.get(TARGET_YAW_ERROR));
        var geometry = new ArrayList<Double>(yawErrors.size());
        for (int tick = 0; tick < yawErrors.size(); tick++) {
            boolean missing = yawErrors.get(tick) == UNAVAILABLE_TARGET_YAW;
            geometry.add(missing ? 0.0 : 1.0);
            if (missing) yawErrors.set(tick, 0.0);
        }
        stored.set(TARGET_YAW_ERROR, yawErrors);
        stored.add(geometry);
        return stored;
    }

    /** Selects rotation and attack channels from the stored format. */
    public static <T> List<T> withoutLegacyTargetAngles(List<T> channels) {
        if (channels == null) return null;
        if (channels.size() == TRACKING_CHANNELS) return channels.subList(0, ROTATION_CHANNELS);
        if (channels.size() != AIM_V6.channels().size()) return channels;
        var rotation = new ArrayList<T>(ROTATION_CHANNELS);
        rotation.addAll(channels.subList(0, 2));
        rotation.addAll(channels.subList(4, 10));
        rotation.addAll(channels.subList(12, 16));
        return rotation;
    }

    public static boolean validGeometry(double valid, double targetValid, double yawError, double pitchError,
                                        double yawStep, double pitchStep) {
        if (valid == 0) return yawError == 0 && pitchError == 0 && yawStep == 0 && pitchStep == 0;
        return valid == 1 && targetValid >= 0.5
                && Math.abs(yawError) <= 180 && Math.abs(pitchError) <= 180
                && Math.abs(yawStep) <= 180 && Math.abs(pitchStep) <= 180;
    }

    public static double fromLegacyPhase(double phase) {
        return Math.abs(phase) <= .1 ? 1.0 : 0.0;
    }

    /** Protocol 1 has no phase version. Use the independent counter across the entire window. */
    public static List<Double> normalizePhase(List<Double> phase, List<Double> since) {
        boolean legacy = true, current = true;
        for (int i = 0; i < phase.size(); i++) {
            double hit = since.get(i) == 0 ? 1 : 0;
            legacy &= fromLegacyPhase(phase.get(i)) == hit;
            current &= phase.get(i) == hit;
        }
        if (current) return phase;
        if (legacy) return phase.stream().map(AimCapture::fromLegacyPhase).toList();
        throw new IllegalArgumentException("Inconsistent Aim attackPhase and ticksSinceAttack");
    }

    public static String kinematicsError(List<List<Double>> channels) {
        return kinematicsError(channels, false);
    }

    public static String kinematicsError(List<List<Double>> channels, boolean legacy) {
        boolean hasAttack = false;
        for (int tick = 0; tick < WINDOW_TICKS; tick++) {
            double phase = channels.get(3).get(tick);
            if (!legacy && phase != 0 && phase != 1) return "attackPhase must be binary";
            boolean attack = (legacy ? fromLegacyPhase(phase) : phase) == 1;
            hasAttack |= attack;
            double since = channels.get(9).get(tick);
            if (attack && since != 0) return "attack counter must be zero on attack tick";
            if (!legacy && !attack && since == 0) return "zero attack counter without attack";
            if (tick == 0) continue; // The first row can carry acceleration from outside the window.
            float yawDelta = channels.get(0).get(tick).floatValue() - channels.get(0).get(tick - 1).floatValue();
            float pitchDelta = channels.get(1).get(tick).floatValue() - channels.get(1).get(tick - 1).floatValue();
            if (Math.abs(channels.get(10).get(tick) - yawDelta) > 1e-4
                    || Math.abs(channels.get(11).get(tick) - pitchDelta) > 1e-4) {
                return "acceleration does not match consecutive client ticks";
            }
            double expected = attack ? 0 : Math.min(255, channels.get(9).get(tick - 1) + 1);
            if (since != expected) return "non-consecutive ticks-since-attack";
        }
        return hasAttack ? null : "window has no attack tick";
    }
}

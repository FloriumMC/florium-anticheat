package dev.florium.anticheat.checks.neural.aim;

import dev.florium.anticheat.api.neural.AimCapture;
import dev.florium.anticheat.api.neural.NeuralSchemas;

import java.util.List;

/**
 * Cheap plugin-side guard. SaaS repeats stricter validation and remains the
 * final authority, so a modified client plugin cannot bypass dataset hygiene.
 */
final class AimSampleQuality {

    static final int CHANNELS = AimCapture.ROTATION_CHANNELS;
    private static final int MIN_LENGTH = 32;

    private AimSampleQuality() {
    }

    static boolean isUseful(List<List<Double>> sample) {
        return rejectionReason(sample) == null;
    }

    static String rejectionReason(List<List<Double>> sample) {
        if (sample == null || (sample.size() != CHANNELS && sample.size() != NeuralSchemas.AIM.channels().size())) {
            return "expected an Aim tick window";
        }
        int length = sample.getFirst() == null
                ? 0 : sample.getFirst().size();
        if (length < MIN_LENGTH || length > 32) {
            return "window length=" + length + ", expected exactly 32";
        }
        for (List<Double> channel : sample) {
            if (channel == null || channel.size() != length) {
                return "unequal channel lengths";
            }
            for (Double value : channel) {
                if (value == null || !Double.isFinite(value)
                        || Math.abs(value) > 1_000_000.0D) {
                    return "invalid numeric value";
                }
            }
        }

        double energy = 0.0D;
        int validTarget = 0;
        int attackFrames = 0;
        int rotationFrames = 0;
        double durationMillis = 0.0D;
        for (int index = 0; index < length; index++) {
            if (sample.size() == NeuralSchemas.AIM.channels().size()) {
                double yawError = sample.get(AimCapture.TARGET_YAW_ERROR).get(index);
                boolean missing = yawError == AimCapture.UNAVAILABLE_TARGET_YAW;
                if (!AimCapture.validGeometry(missing ? 0 : 1, sample.get(2).get(index),
                        missing ? 0 : yawError, sample.get(AimCapture.TARGET_PITCH_ERROR).get(index),
                        sample.get(AimCapture.TARGET_YAW_STEP).get(index),
                        sample.get(AimCapture.TARGET_PITCH_STEP).get(index))) {
                    return "invalid target geometry at frame " + index;
                }
            }
            double yaw = sample.get(0).get(index);
            double pitch = sample.get(1).get(index);
            if (Math.abs(yaw) > 180.0001D
                    || Math.abs(pitch) > 180.0001D) {
                return "rotation out of range";
            }
            energy += Math.abs(yaw) + Math.abs(pitch);
            double validity = sample.get(2).get(index);
            double phase = sample.get(3).get(index);
            double deltaMillis = sample.get(4).get(index);
            double distance = sample.get(5).get(index);
            double actorMovement = sample.get(6).get(index);
            double targetMovement = sample.get(7).get(index);
            double rotationChanged = sample.get(8).get(index);
            double ticksSinceAttack = sample.get(9).get(index);
            double accelYaw = sample.get(10).get(index);
            double accelPitch = sample.get(11).get(index);
            if (validity < -1.0E-6D || validity > 1.000001D
                    || phase < -1.000001D || phase > 1.000001D
                    || deltaMillis < 1.0D || deltaMillis > 250.0D
                    || distance < 0.0D || distance > 16.0D
                    || actorMovement < 0.0D || actorMovement > 10.0D
                    || targetMovement < 0.0D || targetMovement > 10.0D
                    || !unit(rotationChanged)
                    || ticksSinceAttack < 0 || ticksSinceAttack > 255 || ticksSinceAttack != Math.rint(ticksSinceAttack)
                    || Math.abs(accelYaw) > 360.0001D
                    || Math.abs(accelPitch) > 360.0001D) {
                return "feature out of range at frame " + index;
            }
            durationMillis += deltaMillis;
            if (validity >= 0.5D) {
                validTarget++;
            }
            if (Math.abs(phase) <= 0.1D) {
                attackFrames++;
            }
            if (rotationChanged >= 0.5D) {
                rotationFrames++;
            }
        }
        if (durationMillis < 250.0D || durationMillis > 8_000.0D) return "window duration=" + durationMillis + "ms";
        String error=dev.florium.anticheat.api.neural.AimCapture.kinematicsError(sample);
        if(error!=null)return error;
        return null;
    }

    private static boolean unit(double value) {
        return Math.abs(value) <= 1.0E-6D
                || Math.abs(value - 1.0D) <= 1.0E-6D;
    }
}

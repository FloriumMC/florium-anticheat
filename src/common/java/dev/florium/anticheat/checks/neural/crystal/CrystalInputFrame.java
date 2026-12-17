package dev.florium.anticheat.checks.neural.crystal;

import dev.florium.anticheat.neural.NeuralWindow;

import java.util.List;

public record CrystalInputFrame(double millis, boolean placement, int attacks, double yaw, double pitch,
                                double distance, double matchedDelay, boolean matched, double yawTravel,
                                double pitchTravel, double peak, double acceleration, int reversals, int packets,
                                double errorYaw, double errorPitch, double switchYaw, double switchPitch,
                                double attackInterval, double rotationIdle, double accelYaw, double accelPitch,
                                boolean attacked, long ticksSinceAttack, long ticksSincePlace) {
    static NeuralWindow window(List<CrystalInputFrame> frames) {
        return NeuralWindow.from(frames)
                .field("deltaMillis", f -> f.millis())
                .field("placement", f -> f.placement() ? 1 : 0)
                .field("attackCrystal", f -> f.attacks() > 0 ? 1 : 0)
                .field("deltaYaw", f -> f.yaw())
                .field("deltaPitch", f -> f.pitch())
                .field("distance", CrystalInputFrame::distance)
                .field("matchedPlacementDelay", f -> f.matchedDelay())
                .field("placementMatched", f -> f.matched() ? 1 : 0)
                .field("yawTravel", CrystalInputFrame::yawTravel)
                .field("pitchTravel", CrystalInputFrame::pitchTravel)
                .field("peakRotationStep", f -> f.peak())
                .field("peakRotationAcceleration", f -> f.acceleration())
                .field("rotationReversals", f -> f.reversals())
                .field("rotationPackets", f -> f.packets())
                .field("targetErrorYaw", f -> f.errorYaw())
                .field("targetErrorPitch", f -> f.errorPitch())
                .field("targetSwitchYaw", f -> f.switchYaw())
                .field("targetSwitchPitch", f -> f.switchPitch())
                .field("attackInterval", CrystalInputFrame::attackInterval)
                .field("rotationIdleMillis", f -> f.rotationIdle())
                .field("attacksInTick", f -> f.attacks())
                .field("accelYaw", CrystalInputFrame::accelYaw)
                .field("accelPitch", CrystalInputFrame::accelPitch)
                .field("attackPhase", f -> f.attacked() ? 1 : 0)
                .field("placePhase", f -> f.placement() ? 1 : 0)
                .field("tickSinceAttack", f -> Math.min(255, f.ticksSinceAttack()))
                .field("tickSincePlace", f -> Math.min(255, f.ticksSincePlace()))
                .field("ticksSinceAttack", CrystalInputFrame::ticksSinceAttack)
                .field("ticksSincePlace", CrystalInputFrame::ticksSincePlace)
                .build("crystal");
    }
}

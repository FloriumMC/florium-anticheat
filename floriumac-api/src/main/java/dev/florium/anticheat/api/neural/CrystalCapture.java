package dev.florium.anticheat.api.neural;

import java.util.List;

/** Positional Crystal layouts for archived recordings and checkpoints. */
public final class CrystalCapture {
    public static final NeuralSchema TICK = new NeuralSchema("crystal", "crystal-tick-v4", List.of(
            "deltaMillis", "placement", "attackCrystal", "deltaYaw", "deltaPitch", "distance",
            "matchedPlacementDelay", "placementMatched", "yawTravel", "pitchTravel",
            "peakRotationStep", "peakRotationAcceleration", "rotationReversals", "rotationPackets",
            "targetErrorYaw", "targetErrorPitch", "targetSwitchYaw", "targetSwitchPitch",
            "attackInterval", "rotationIdleMillis", "attacksInTick"), 32);

    public static final NeuralSchema OMNI = new NeuralSchema("crystal", "crystal-omni", List.of(
            "deltaYaw", "deltaPitch", "accelYaw", "accelPitch", "attackPhase", "placePhase", "tickSinceAttack", "tickSincePlace"), 32);

    private CrystalCapture() { }
}

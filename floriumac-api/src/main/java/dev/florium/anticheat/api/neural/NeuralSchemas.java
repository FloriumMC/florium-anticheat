package dev.florium.anticheat.api.neural;

import java.util.List;

/** Historical checkpoint and replay layouts. New model features are defined in the SaaS. */
public final class NeuralSchemas {
    public static final int XRAY_CONTEXT_BLOCKS = 10;
    public static final NeuralSchema XRAY_V2 = new NeuralSchema("xray", "xray-mining-v2", List.of(
            "dx", "dy", "dz", "distance", "yawError", "pitchError",
            "velocityX", "velocityY", "velocityZ", "deltaYaw", "deltaPitch",
            "blockOffsetX", "blockOffsetY", "blockOffsetZ", "oreBreaks",
            "millisBeforeOre", "blockBreaks", "playerTravel", "oreTarget"), 31);

    public static final NeuralSchema XRAY = new NeuralSchema("xray", "xray-mining-v3", List.of(
            "dx", "dy", "dz", "distance", "yawError", "pitchError",
            "velocityX", "velocityY", "velocityZ", "deltaYaw", "deltaPitch",
            "blockOffsetX", "blockOffsetY", "blockOffsetZ", "oreBreaks",
            "millisFromOre", "blockBreaks", "playerTravel", "oreTarget"), 2 * XRAY_CONTEXT_BLOCKS + 1);

    public static final int XRAY_V4_APPROACH = 21;
    public static final NeuralSchema XRAY_V4 = new NeuralSchema("xray", "xray-datura",
            XRAY.channels(), XRAY_V4_APPROACH + 1 + XRAY_CONTEXT_BLOCKS);

    public static final NeuralSchema AIM = new NeuralSchema("aim", "aim-tick-v9", List.of(
            "deltaYaw", "deltaPitch", "targetValid", "attackPhase", "deltaMillis", "distance",
            "actorHorizontalMovement", "targetHorizontalMovement", "rotationChanged",
            "ticksSinceAttack", "accelYaw", "accelPitch",
            "targetYawError", "targetPitchError", "targetYawStep", "targetPitchStep"), 32);
    public static final NeuralSchema AIM_NANO = new NeuralSchema("aim", "aim-nano-v1", List.of(
            "deltaYaw", "deltaPitch", "attackPhase",
            "ticksSinceAttack", "accelYaw", "accelPitch"), 32);

    public static final NeuralSchema CRYSTAL = new NeuralSchema("crystal", "crystal-tick-v4", List.of(
            "deltaMillis", "placement", "attackCrystal", "deltaYaw", "deltaPitch", "distance",
            "matchedPlacementDelay", "placementMatched", "yawTravel", "pitchTravel",
            "peakRotationStep", "peakRotationAcceleration", "rotationReversals", "rotationPackets",
            "targetErrorYaw", "targetErrorPitch", "targetSwitchYaw", "targetSwitchPitch",
            "attackInterval", "rotationIdleMillis", "attacksInTick"), 32);

    public static final NeuralSchema CRYSTAL_OMNI = new NeuralSchema("crystal", "crystal-omni", List.of(
            "deltaYaw", "deltaPitch", "accelYaw", "accelPitch", "attackPhase", "placePhase", "tickSinceAttack", "tickSincePlace"), 32);

    private NeuralSchemas() { }
}

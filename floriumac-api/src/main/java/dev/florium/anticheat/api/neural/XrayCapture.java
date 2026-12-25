package dev.florium.anticheat.api.neural;

import java.util.List;

/** Raw route layout for local replay archives, independent of server model features. */
public final class XrayCapture {
    public static final int CONTEXT_BLOCKS = 10;
    public static final int APPROACH_BLOCKS = 21;
    public static final NeuralSchema ROUTE = new NeuralSchema("xray", "xray-datura", List.of(
            "dx", "dy", "dz", "distance", "yawError", "pitchError",
            "velocityX", "velocityY", "velocityZ", "deltaYaw", "deltaPitch",
            "blockOffsetX", "blockOffsetY", "blockOffsetZ", "oreBreaks",
            "millisFromOre", "blockBreaks", "playerTravel", "oreTarget"), APPROACH_BLOCKS + 1 + CONTEXT_BLOCKS);

    private XrayCapture() { }
}

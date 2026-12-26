package dev.florium.anticheat.checks.neural.anchor;

import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.api.neural.NeuralSchema;

import java.util.List;

public record AnchorInputFrame(
        double deltaYaw, double deltaPitch, double errorYaw, double errorPitch,
        boolean placedAnchor, boolean placedCharge, boolean explodedAnchor,
        long ticksSinceAnchor, boolean attackEntity, boolean changedSlot) {
    // Local replay layout only. Uploads use the original named fields.
    public static final NeuralSchema REPLAY = new NeuralSchema("anchor", "anchor-replay-v1", List.of(
            "deltaYaw", "deltaPitch", "errorYaw", "errorPitch", "placedAnchor", "placedCharge",
            "explodedAnchor", "attackPhase", "ticksSinceAnchor", "attackEntity", "changedSlot"), AnchorHistory.WINDOW);

    static NeuralWindow window(List<AnchorInputFrame> frames) {
        return NeuralWindow.from(frames)
                .field("deltaYaw", d -> d.deltaYaw)
                .field("deltaPitch", d -> d.deltaPitch)
                .field("errorYaw", d -> d.errorYaw)
                .field("errorPitch", d -> d.errorPitch)
                .field("placedAnchor", d -> d.placedAnchor ? 1 : 0)
                .field("placedCharge", d -> d.placedCharge ? 1 : 0)
                .field("explodedAnchor", d -> d.explodedAnchor ? 1 : 0)
                .field("attackPhase", d -> d.explodedAnchor || d.attackEntity ? 1 : 0)
                .field("ticksSinceAnchor", d -> Math.min(255, d.ticksSinceAnchor))
                .field("attackEntity", d -> d.attackEntity ? 1 : 0)
                .field("changedSlot", d -> d.changedSlot ? 1 : 0)
                .build("anchor");
    }
}

package dev.florium.anticheat.checks.neural.xray;

import dev.florium.anticheat.checks.neural.xray.XrayMiningHistory.BlockSample;
import dev.florium.anticheat.checks.neural.xray.XrayMiningHistory.BreakFrame;
import dev.florium.anticheat.checks.neural.xray.XrayMiningHistory.MiningStep;
import dev.florium.anticheat.geometry.MathUtil;
import org.bukkit.Location;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;

/** Bounded mining trail. All positions are made relative to the ore only when it is broken. */
final class XrayV2MiningHistory implements XrayInputAdapter {
    static final int HISTORY_LIMIT = 30;
    static final int LOCAL_LIMIT = 3;
    private static final double LOCAL_RADIUS = 4;
    private static final long IDLE_NANOS = 60_000_000_000L;
    private final List<Sample> history = new ArrayList<>(HISTORY_LIMIT);
    private Location lastEye;
    private long lastBreak;

    /** A non-ore break updates history but never produces an inference or training window. */
    @Override
    public List<XrayMiningHistory.Window> collectData(BlockSample event) {
        var path = new ArrayList<MiningStep>();
        var frames = breakBlock(event.eye(), event.previousLook(), event.velocity(),
                event.block(), event.ore() != null, event.time(), path);
        return frames.isEmpty() ? List.of() : List.of(new XrayMiningHistory.Window(frames,
                XrayFeatures.between(event.eye(), event.block(), event.previousLook(), event.velocity()), List.copyOf(path)));
    }

    private List<BreakFrame> breakBlock(Location eye, Location previousLook, Vector velocity,
                                     Location block, boolean ore, long now, List<MiningStep> path) {
        if (lastEye != null && (lastEye.getWorld() != eye.getWorld()
                || now < lastBreak || now - lastBreak > IDLE_NANOS)) reset();
        // Reuse regions on revisits too: moving back and forth near an ore is not new progress.
        Location anchor = null;
        double nearest = Double.POSITIVE_INFINITY;
        for (Sample sample : history) {
            double distance = MathUtil.distance(sample.anchor, eye);
            if (distance <= LOCAL_RADIUS && distance < nearest) {
                anchor = sample.anchor;
                nearest = distance;
            }
        }
        if (anchor == null) anchor = eye.clone();
        double travel = lastEye == null ? 0 : MathUtil.distance(lastEye, eye);
        Sample current = new Sample(now, eye.clone(), previousLook.clone(), velocity.clone(),
                block.clone(), anchor, 1, ore ? 1 : 0, travel);
        List<BreakFrame> window = List.of();
        if (ore) {
            window = new ArrayList<>(history.size() + 1);
            for (Sample sample : history) {
                window.add(sample.features(block, now, false));
                path.add(MiningStep.of(sample.time, sample.eye, sample.previousLook, sample.block));
            }
            window.add(current.features(block, now, true));
            path.add(MiningStep.of(now, eye, previousLook, block));
        }

        // Anchor to the PLAYER, not the block or a grid cell: digging around one ore,
        // even across cell boundaries, must not evict the approach that led to it.
        int localSamples = 0, tailIndex = -1;
        for (int i = 0; i < history.size(); i++) {
            if (history.get(i).anchor == anchor) {
                localSamples++;
                tailIndex = i;
            }
        }
        if (localSamples < LOCAL_LIMIT) {
            if (history.size() == HISTORY_LIMIT) history.removeFirst();
            history.add(current);
        } else {
            // Keep the first two points and refresh the last point of this local area.
            // Reappend it to keep timestamps ordered even after revisiting an older area.
            Sample tail = history.remove(tailIndex);
            history.add(new Sample(now, current.eye, current.previousLook,
                    current.velocity, current.block, anchor, tail.breaks + 1, tail.ores + (ore ? 1 : 0),
                    tail.travel + travel));
        }
        lastEye = eye.clone();
        lastBreak = now;
        return window;
    }

    @Override
    public void reset() {
        history.clear();
        lastEye = null;
        lastBreak = 0;
    }

    private record Sample(long time, Location eye, Location previousLook, Vector velocity,
                          Location block, Location anchor, long breaks, long ores, double travel) {
        BreakFrame features(Location target, long now, boolean targetFrame) {
            return new BreakFrame(XrayFeatures.between(eye, target, previousLook, velocity),
                    block.getX() - target.getX(), block.getY() - target.getY(), block.getZ() - target.getZ(),
                    ores, (now - time) / 1_000_000.0, breaks, travel, targetFrame, eye.getYaw(), eye.getPitch());
        }
    }
}

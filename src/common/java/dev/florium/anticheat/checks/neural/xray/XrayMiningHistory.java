package dev.florium.anticheat.checks.neural.xray;

import dev.florium.anticheat.api.neural.XrayCapture;
import dev.florium.anticheat.events.MovementFrameEvent;
import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.manual.ManualReplay;
import dev.florium.anticheat.neural.NeuralWindow;
import org.bukkit.Location;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Builds time-ordered mining windows anchored to the first block of a vein. */
public final class XrayMiningHistory {
    private static final int CONTEXT_BLOCKS = XrayCapture.CONTEXT_BLOCKS;
    private static final int MAX_VEIN_BLOCKS = 30;
    private static final long IDLE_MILLIS = TimeUnit.MINUTES.toMillis(1);

    private final int veinsPerWindow;
    private final Deque<Sample> history = new ArrayDeque<>();
    private final Deque<Pending> pending = new ArrayDeque<>();
    private final Deque<Long> veinCutoffs = new ArrayDeque<>();
    private final Deque<Location> veinBlocks = new ArrayDeque<>();
    private String veinOre;
    private long packetIndex;
    private Location lastBlock;
    private int breaks, ores;
    private record Discovery(Location block, long cutoff) {}
    private final List<Discovery> discoveries = new ArrayList<>();
    private long lastOreIndex;
    private Location lastEye;
    private long lastBreak;

    public XrayMiningHistory(int veinsPerWindow) {
        if (veinsPerWindow < 1 || veinsPerWindow > MAX_VEIN_BLOCKS) {
            throw new IllegalArgumentException("Invalid number of veins per Xray window");
        }
        this.veinsPerWindow = veinsPerWindow;
    }

    public record Window(List<BreakFrame> frames, XrayFeatures targetFeatures, List<MiningStep> path) {
        NeuralWindow input() {
            return NeuralWindow.from(frames)
                    .field("dx", f -> f.geometry().dx())
                    .field("dy", f -> f.geometry().dy())
                    .field("dz", f -> f.geometry().dz())
                    .field("distance", f -> f.geometry().distance())
                    .field("yawError", f -> f.geometry().yawError())
                    .field("pitchError", f -> f.geometry().pitchError())
                    .field("velocityX", f -> f.geometry().velocityX())
                    .field("velocityY", f -> f.geometry().velocityY())
                    .field("velocityZ", f -> f.geometry().velocityZ())
                    .field("deltaYaw", f -> f.geometry().deltaYaw())
                    .field("deltaPitch", f -> f.geometry().deltaPitch())
                    .field("blockOffsetX", BreakFrame::x)
                    .field("blockOffsetY", BreakFrame::y)
                    .field("blockOffsetZ", BreakFrame::z)
                    .field("oreBreaks", BreakFrame::ores)
                    .field("millisFromOre", BreakFrame::millis)
                    .field("blockBreaks", BreakFrame::breaks)
                    .field("playerTravel", BreakFrame::travel)
                    .field("oreTarget", f -> f.target() ? 1 : 0)
                    .field("yaw", BreakFrame::yaw)
                    .field("pitch", BreakFrame::pitch)
                    .build("xray");
        }
    }

    record BreakFrame(XrayFeatures geometry, double x, double y, double z, long ores,
                      double millis, long breaks, double travel, boolean target, double yaw, double pitch) { }

    record MiningStep(long time, ManualReplay.Snapshot actor, ManualReplay.Snapshot block) {
        static MiningStep of(long time, Location eye, Location feet, Location block) {
            return new MiningStep(time,
                    new ManualReplay.Snapshot(feet.getX(), feet.getY(), feet.getZ(), eye.getYaw(), eye.getPitch(),
                            true, false, false),
                    new ManualReplay.Snapshot(block.getX(), block.getY(), block.getZ(), 0, 0,
                            false, false, false));
        }
    }

    /** Breaks annotate the next packet. Even several completed breaks cannot advance the clock. */
    void recordBreak(Location block, String ore, long now) {
        if (lastBreak != 0 && now - lastBreak > IDLE_MILLIS) {
            veinBlocks.clear();
            veinCutoffs.clear();
            veinOre = null;
            lastOreIndex = 0;
        }
        lastBreak = now;
        lastBlock = block.clone();
        breaks++;
        if (ore == null) return;
        ores++;
        if (!ore.equals(veinOre) || veinBlocks.stream().noneMatch(previous -> adjacent(previous, block))) {
            veinOre = ore;
            veinBlocks.clear();
            veinCutoffs.addLast(lastOreIndex);
            if (veinCutoffs.size() > veinsPerWindow) veinCutoffs.removeFirst();
            if (discoveries.size() < CONTEXT_BLOCKS) discoveries.add(new Discovery(lastBlock, veinCutoffs.getFirst()));
        }
        if (veinBlocks.size() == MAX_VEIN_BLOCKS) veinBlocks.removeFirst();
        veinBlocks.addLast(lastBlock);
        lastOreIndex = packetIndex + 1;
    }

    List<Window> movement(MovementFrameEvent movement, double eyeHeight, Vector velocity) {
        var eye = movement.eye(eyeHeight);
        if (lastEye != null && (lastEye.getWorld() != eye.getWorld()
                || movement.capturedAt() < history.getLast().time())) reset();
        double travel = lastEye == null ? 0 : MathUtil.distance(lastEye, eye);
        var sample = new Sample(++packetIndex, movement, eye, velocity.clone(), lastBlock, ores, breaks, travel);
        lastEye = eye;
        for (var window : pending) window.append(sample);
        List<Window> ready = pending.isEmpty() || !pending.getFirst().complete() ? List.of() : new ArrayList<>();
        while (!pending.isEmpty() && pending.getFirst().complete()) {
            ready.add(pending.removeFirst().finish());
        }
        for (var target : discoveries) {
            pending.addLast(new Pending(sample, target.block(), history, target.cutoff()));
        }
        discoveries.clear();
        lastBlock = null;
        breaks = ores = 0;
        if (history.size() == XrayCapture.APPROACH_BLOCKS) history.removeFirst();
        history.addLast(sample);
        return ready;
    }

    public List<Window> finishPending() {
        List<Window> ready = new ArrayList<>(pending.size());
        while (!pending.isEmpty()) ready.add(pending.removeFirst().finish());
        return ready;
    }

    public void reset() {
        history.clear();
        pending.clear();
        veinBlocks.clear();
        veinCutoffs.clear();
        veinOre = null;
        packetIndex = 0;
        discoveries.clear();
        lastBlock = null;
        breaks = ores = 0;
        lastOreIndex = 0;
        lastEye = null;
        lastBreak = 0;
    }

    private static boolean adjacent(Location a, Location b) {
        return Math.abs(a.getBlockX() - b.getBlockX()) <= 1
                && Math.abs(a.getBlockY() - b.getBlockY()) <= 1
                && Math.abs(a.getBlockZ() - b.getBlockZ()) <= 1;
    }

    private static final class Pending {
        private final Location target;
        private final long time;
        private final List<BreakFrame> frames = new ArrayList<>(XrayCapture.ROUTE.maximumFrames());
        private final List<MiningStep> path = new ArrayList<>();
        private final XrayFeatures targetFeatures;
        private int after;

        private Pending(Sample anchor, Location target, Deque<Sample> history, long cutoff) {
            this.target = target;
            time = anchor.time();
            for (Sample sample : history) {
                if (sample.index() > cutoff) {
                    frames.add(sample.frame(target, time, false));
                    if (sample.block() != null) path.add(sample.step(sample.block()));
                }
            }
            var marker = anchor.frame(target, time, true);
            targetFeatures = marker.geometry();
            frames.add(marker);
            path.add(anchor.step(target));
        }

        private void append(Sample sample) {
            frames.add(sample.frame(target, time, false));
            after++;
        }

        private boolean complete() {
            return after >= CONTEXT_BLOCKS;
        }

        private Window finish() {
            return new Window(List.copyOf(frames), targetFeatures, List.copyOf(path));
        }
    }

    private record Sample(long index, MovementFrameEvent movement, Location eye, Vector velocity,
                          Location block, int ores, int breaks, double travel) {
        private long time() { return movement.capturedAt(); }

        private MiningStep step(Location block) {
            return MiningStep.of(time(), eye, movement.location(), block);
        }

        private BreakFrame frame(Location target, long anchorTime, boolean targetFrame) {
            var geometry = XrayFeatures.between(eye, target, movement.delta(), velocity);
            // No block offset is defined on a movement-only packet. blockBreaks is its mask.
            Location point = targetFrame || block == null ? target : block;
            return new BreakFrame(geometry, point.getX() - target.getX(), point.getY() - target.getY(),
                    point.getZ() - target.getZ(), ores, time() - anchorTime, breaks, travel, targetFrame,
                    eye.getYaw(), eye.getPitch());
        }
    }
}

package dev.florium.anticheat.checks.neural.xray;

import dev.florium.anticheat.api.neural.NeuralSchema;
import dev.florium.anticheat.api.neural.NeuralSchemas;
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
public final class XrayMiningHistory implements XrayInputAdapter {
    private static final int CONTEXT_BLOCKS = NeuralSchemas.XRAY_CONTEXT_BLOCKS;
    private static final int MAX_VEIN_BLOCKS = 30;
    static final long FOLLOW_UP_NANOS = TimeUnit.SECONDS.toNanos(20);
    private static final long IDLE_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final int veinsPerWindow;
    private final int approachBlocks;
    private final Deque<Sample> history = new ArrayDeque<>();
    private final Deque<Pending> pending = new ArrayDeque<>();
    private final Deque<Long> veinCutoffs = new ArrayDeque<>();
    private final Deque<Location> veinBlocks = new ArrayDeque<>();
    private String veinOre;
    private long breakIndex;
    private long lastOreIndex;
    private Location lastEye;
    private long lastBreak;

    public XrayMiningHistory(int veinsPerWindow) {
        this(veinsPerWindow, CONTEXT_BLOCKS);
    }

    static XrayMiningHistory v4(int veinsPerWindow) {
        return new XrayMiningHistory(veinsPerWindow, NeuralSchemas.XRAY_V4_APPROACH);
    }

    private XrayMiningHistory(int veinsPerWindow, int approachBlocks) {
        this.approachBlocks = approachBlocks;
        if (veinsPerWindow < 1 || veinsPerWindow > MAX_VEIN_BLOCKS) {
            throw new IllegalArgumentException("Invalid number of veins per Xray window");
        }
        this.veinsPerWindow = veinsPerWindow;
    }

    public record BlockSample(Location eye, Location previousLook, Vector velocity, Location block, String ore, long time) { }

    public record Window(List<BreakFrame> frames, XrayFeatures targetFeatures, List<MiningStep> path) {
        NeuralWindow input(NeuralSchema archive) {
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
                    .field(archive.equals(NeuralSchemas.XRAY_V2) ? "millisBeforeOre" : "millisFromOre", BreakFrame::millis)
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

    @Override
    public List<Window> collectData(BlockSample event) {
        return breakBlock(event.eye(), event.previousLook(), event.velocity(), event.block(), event.ore(), event.time());
    }

    public List<Window> breakBlock(Location eye, Location previousLook, Vector velocity,
                                   Location block, String ore, long now) {
        if (lastEye != null && (lastEye.getWorld() != eye.getWorld() || now < lastBreak)) reset();
        List<Window> ready = new ArrayList<>();
        collectExpired(now, ready);
        if (lastEye != null && now - lastBreak > IDLE_NANOS) reset();

        long index = ++breakIndex;
        boolean oreBreak = ore != null;
        double travel = lastEye == null ? 0 : MathUtil.distance(lastEye, eye);
        var sample = new Sample(index, now, eye.clone(), previousLook.clone(), velocity.clone(),
                block.clone(), oreBreak, travel);

        if (oreBreak) {
            if (!ore.equals(veinOre) || veinBlocks.stream().noneMatch(previous -> adjacent(previous, block))) {
                veinOre = ore;
                veinBlocks.clear();
                veinCutoffs.addLast(lastOreIndex);
                if (veinCutoffs.size() > veinsPerWindow) veinCutoffs.removeFirst();
                if (pending.size() == CONTEXT_BLOCKS) ready.add(pending.removeFirst().finish());
                pending.addLast(new Pending(sample, history, veinCutoffs.getFirst()));
            }
            if (veinBlocks.size() == MAX_VEIN_BLOCKS) veinBlocks.removeFirst();
            veinBlocks.addLast(sample.block());
            lastOreIndex = index;
        } else {
            for (var window : pending) window.append(sample);
            while (!pending.isEmpty() && pending.getFirst().complete()) {
                ready.add(pending.removeFirst().finish());
            }
        }

        if (history.size() == approachBlocks) history.removeFirst();
        history.addLast(sample);
        lastEye = sample.eye();
        lastBreak = now;
        return ready;
    }

    @Override
    public List<Window> expire(long now) {
        if (pending.isEmpty() || now - pending.getFirst().target.time() < FOLLOW_UP_NANOS) return List.of();
        List<Window> ready = new ArrayList<>();
        collectExpired(now, ready);
        return ready;
    }

    private void collectExpired(long now, List<Window> ready) {
        while (!pending.isEmpty() && now - pending.getFirst().target.time() >= FOLLOW_UP_NANOS) {
            ready.add(pending.removeFirst().finish());
        }
    }

    @Override
    public List<Window> finishPending() {
        List<Window> ready = new ArrayList<>(pending.size());
        while (!pending.isEmpty()) ready.add(pending.removeFirst().finish());
        return ready;
    }

    @Override
    public void reset() {
        history.clear();
        pending.clear();
        veinBlocks.clear();
        veinCutoffs.clear();
        veinOre = null;
        breakIndex = 0;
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
        private final Sample target;
        private final List<BreakFrame> frames = new ArrayList<>(NeuralSchemas.XRAY_V4.maximumFrames());
        private final List<MiningStep> path = new ArrayList<>();
        private final XrayFeatures targetFeatures;
        private int after;

        private Pending(Sample target, Deque<Sample> history, long cutoff) {
            this.target = target;
            for (Sample sample : history) {
                if (sample.index() > cutoff) {
                    frames.add(sample.frame(target, false));
                    path.add(sample.step());
                }
            }
            targetFeatures = target.features(target.block());
            frames.add(target.frame(target, true));
            path.add(target.step());
        }

        private void append(Sample sample) {
            frames.add(sample.frame(target, false));
            after++;
        }

        private boolean complete() {
            return after >= CONTEXT_BLOCKS;
        }

        private Window finish() {
            return new Window(List.copyOf(frames), targetFeatures, List.copyOf(path));
        }
    }

    private record Sample(long index, long time, Location eye, Location previousLook, Vector velocity,
                          Location block, boolean ore, double travel) {
        private MiningStep step() {
            return MiningStep.of(time, eye, previousLook, block);
        }
        private XrayFeatures features(Location target) {
            return XrayFeatures.between(eye, target, previousLook, velocity);
        }

        private BreakFrame frame(Sample target, boolean targetFrame) {
            return new BreakFrame(features(target.block()), block.getX() - target.block().getX(),
                    block.getY() - target.block().getY(), block.getZ() - target.block().getZ(),
                    ore ? 1 : 0, (time - target.time()) / 1_000_000.0, 1, travel, targetFrame, eye.getYaw(), eye.getPitch());
        }
    }
}

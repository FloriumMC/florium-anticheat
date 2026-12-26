package dev.florium.anticheat.checks.neural.xray;

import dev.florium.anticheat.api.neural.XrayCapture;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.events.MovementFrameEvent;
import dev.florium.anticheat.manual.ManualReplay;
import dev.florium.anticheat.neural.NeuralRecording;
import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Mining before and after a vein discovery, collected from completed block breaks. */
public final class XrayMLCheck extends NeuralCheck {
    private static final int VEINS_PER_WINDOW = 3;
    private final XrayMiningHistory history = new XrayMiningHistory(VEINS_PER_WINDOW);
    public record CompletedBlockBreak(BlockBreakEvent event) { }
    private Location lastPosition;
    private long lastTeleport = Long.MIN_VALUE;
    private XrayFeatures lastFeatures;

    public XrayMLCheck(PlayerProfile profile) {
        super(profile, "xray", "Xray (ML)", "Mining path and camera direction around ore discoveries");
        experimental = true;
        restoreBuffer.MIN_SAMPLES = 1;
    }

    @Override
    public Material getGuiMaterial() {
        return Material.DIAMOND_ORE;
    }

    @Override
    public synchronized void event(Object event) {
        if (event instanceof MovementFrameEvent frame) {
            recordMovement(frame);
        } else if (event instanceof CompletedBlockBreak completed) {
            onBlockBreak(completed.event());
        }
    }

    private void recordMovement(MovementFrameEvent frame) {
        Player player = profile.getPlayer();
        if (lastTeleport != profile.getLastTeleport() || lastPosition != null
                && lastPosition.getWorld() != frame.location().getWorld()) {
            onBoundary();
            lastTeleport = profile.getLastTeleport();
        }
        if (!eligiblePlayer(player)) {
            if (lastPosition != null) onBoundary();
            return;
        }
        lastPosition = frame.location();
        if (frame.capturedAt() - lastTeleport >= 1000) {
            publish(history.movement(frame, player.getEyeHeight(), player.getVelocity()));
        }
    }

    /** Called at Bukkit MONITOR priority, after cancellation by other checks/plugins. */
    public synchronized void onBlockBreak(BlockBreakEvent event) {
        Player player = profile.getPlayer();
        if (event.isCancelled() || !event.getPlayer().getUniqueId().equals(player.getUniqueId())
                || !canSample(player)) {
            return;
        }
        Location blockCenter = event.getBlock().getLocation().add(.5, .5, .5);
        Material material = event.getBlock().getType();
        String ore = isOre(material) ? material.name().replaceFirst("^DEEPSLATE_", "") : null;
        history.recordBreak(blockCenter, ore, System.currentTimeMillis());
    }

    private void publish(List<XrayMiningHistory.Window> windows) {
        for (var window : windows) {
            lastFeatures = window.targetFeatures();
            var input = window.input();
            var layout = XrayCapture.ROUTE;
            var channels = input.archivedChannels(layout);
            Player player = profile.getPlayer();
            long capturedAt = System.currentTimeMillis();
            if (NeuralRecording.recording(player.getUniqueId(), detector())) {
                NeuralRecording.capture(player.getUniqueId(), input,
                        replay(player, window, channels, capturedAt, layout.version(), ManualReplay.Prediction.empty()));
            } else {
                rememberWindow(input);
                queueReplayPrediction(input, replay(player, window, channels, capturedAt, layout.version(),
                        ManualReplay.Prediction.empty()));
            }
        }
    }

    private ManualReplay replay(Player player, XrayMiningHistory.Window window, List<List<Double>> channels,
                                long capturedAt, String featureSchema, ManualReplay.Prediction prediction) {
        var frames = new ArrayList<ManualReplay.Frame>(window.path().size());
        long offset = 0;
        long previous = window.path().getFirst().time();
        for (var step : window.path()) {
            if (!frames.isEmpty()) offset += Math.clamp(step.time() - previous, 0L, 650L);
            frames.add(new ManualReplay.Frame(offset, step.actor(), step.block()));
            previous = step.time();
        }
        UUID id = UUID.randomUUID();
        return new ManualReplay(ManualReplay.CURRENT_SCHEMA_VERSION, id, player.getUniqueId(), player.getName(),
                id, "Ore", capturedAt, capturedAt + offset, player.getWorld().getName(), frames, List.of(),
                List.of(channels), prediction, ManualReplay.InventorySnapshot.empty(), detector(), featureSchema);
    }

    @Override
    protected boolean canApplyPrediction(Player player) {
        return canSample(player);
    }

    @Override
    protected int maxPendingPredictions() {
        return XrayCapture.CONTEXT_BLOCKS;
    }

    private boolean canSample(Player player) {
        return lastPosition != null
                && lastPosition.getWorld() == player.getWorld()
                && lastTeleport == profile.getLastTeleport()
                && System.currentTimeMillis() - profile.getLastTeleport() >= 1000
                && eligiblePlayer(player);
    }

    private boolean eligiblePlayer(Player player) {
        return player.getGameMode() == GameMode.SURVIVAL
                && !player.isDead() && !player.isFlying() && !player.isInsideVehicle()
                && !profile.isSpectating();
    }

    public static boolean isOre(Material material) {
        return material.name().endsWith("_ORE") || material.name().equals("ANCIENT_DEBRIS");
    }

    public synchronized XrayFeatures getLastFeatures() {
        return lastFeatures;
    }

    @Override
    public synchronized void onRecordingBoundary() {
        try {
            if (NeuralRecording.recording(profile.getPlayer().getUniqueId(), detector())) {
                publish(history.finishPending());
            }
        } finally {
            onBoundary();
        }
    }

    @Override
    public synchronized void onBoundary() {
        lastPosition = null;
        lastFeatures = null;
        history.reset();
        super.onBoundary();
        resetPredictionBuffer();
    }
}

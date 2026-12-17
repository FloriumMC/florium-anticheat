package dev.florium.anticheat.checks.neural.xray;

import dev.florium.anticheat.api.neural.NeuralSchema;
import dev.florium.anticheat.api.neural.NeuralSchemas;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.events.TickEvent;
import dev.florium.anticheat.manual.ManualReplay;
import dev.florium.anticheat.manual.ManualReviewService;
import dev.florium.anticheat.neural.NeuralRecording;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.saas.SaasClient;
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
    private XrayInputAdapter history = XrayMiningHistory.v4(VEINS_PER_WINDOW);
    private NeuralSchema archive = NeuralSchemas.XRAY_V4;
    public record CompletedBlockBreak(BlockBreakEvent event) { }
    private Location previousTickPosition;
    private long previousTick = -1;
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
        if (event instanceof TickEvent tick) {
            rememberPosition(tick.getTick());
        } else if (event instanceof CompletedBlockBreak completed) {
            onBlockBreak(completed.event());
        }
    }

    private void rememberPosition(long tick) {
        Player player = profile.getPlayer();
        if (lastTeleport != profile.getLastTeleport() || (previousTickPosition != null
                && previousTickPosition.getWorld() != player.getWorld())) {
            onBoundary();
        }
        if (!eligiblePlayer(player)) {
            if (previousTickPosition != null) onBoundary();
            return;
        }
        if (tick <= previousTick) return;
        // Only the camera reference is sampled on ticks; block history is event driven.
        previousTickPosition = player.getLocation().clone();
        previousTick = tick;
        lastTeleport = profile.getLastTeleport();
        if (canSample(player)) {
            publish(history.expire(System.nanoTime()));
        }
    }

    /** Called at Bukkit MONITOR priority, after cancellation by other checks/plugins. */
    public synchronized void onBlockBreak(BlockBreakEvent event) {
        Player player = profile.getPlayer();
        if (event.isCancelled() || !event.getPlayer().getUniqueId().equals(player.getUniqueId())
                || !canSample(player)) {
            return;
        }
        // Old checkpoints require a different event boundary (each ore instead of each vein).
        boolean legacy = !NeuralRecording.recording(player.getUniqueId(), detector()) && SaasClient.legacyMining(model());
        if (legacy != archive.equals(NeuralSchemas.XRAY_V2)) {
            archive = legacy ? NeuralSchemas.XRAY_V2 : NeuralSchemas.XRAY_V4;
            history = legacy ? new XrayV2MiningHistory() : XrayMiningHistory.v4(VEINS_PER_WINDOW);
            invalidatePrediction();
            lastFeatures = null;
        }

        Location eye = player.getEyeLocation();
        Location blockCenter = event.getBlock().getLocation().add(.5, .5, .5);
        var velocity = player.getVelocity();
        Material material = event.getBlock().getType();
        String ore = isOre(material) ? material.name().replaceFirst("^DEEPSLATE_", "") : null;
        publish(history.collectData(new XrayMiningHistory.BlockSample(
                eye, previousTickPosition, velocity, blockCenter, ore, System.nanoTime())));
    }

    private void publish(List<XrayMiningHistory.Window> windows) {
        for (var window : windows) {
            lastFeatures = window.targetFeatures();
            var input = window.input(archive);
            var layout = archive;
            var channels = input.archivedChannels(layout);
            Player player = profile.getPlayer();
            long capturedAt = System.currentTimeMillis();
            if (NeuralRecording.recording(player.getUniqueId(), detector())) {
                NeuralRecording.capture(player.getUniqueId(), input,
                        replay(player, window, channels, capturedAt, layout.version(), ManualReplay.Prediction.empty()));
            } else {
                rememberWindow(input, layout);
                queuePrediction(input, (model, result) -> {
                    if (applyPrediction(model, result)) {
                        var prediction = new ManualReplay.Prediction(1, result.probability(),
                                result.probability(), result.threshold());
                        ManualReviewService.captureDetectorReplay(
                                replay(player, window, channels, capturedAt, layout.version(), prediction));
                    }
                });
            }
        }
    }

    private ManualReplay replay(Player player, XrayMiningHistory.Window window, List<List<Double>> channels,
                                long capturedAt, String featureSchema, ManualReplay.Prediction prediction) {
        var frames = new ArrayList<ManualReplay.Frame>(window.path().size());
        long offset = 0;
        long previous = window.path().getFirst().time();
        for (var step : window.path()) {
            if (!frames.isEmpty()) offset += Math.clamp((step.time() - previous) / 1_000_000L, 150L, 650L);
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
        return NeuralSchemas.XRAY_CONTEXT_BLOCKS;
    }

    private boolean canSample(Player player) {
        return previousTickPosition != null && previousTick >= 0
                && previousTickPosition.getWorld() == player.getWorld()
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
        previousTickPosition = null;
        previousTick = -1;
        lastFeatures = null;
        history.reset();
        super.onBoundary();
        resetPredictionBuffer();
    }
}

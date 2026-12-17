package dev.florium.anticheat.checks.neural.crystal;

import dev.florium.anticheat.api.neural.NeuralSchemas;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.checks.neural.crystal.adapters.CrystalMotion;
import dev.florium.anticheat.events.RotationEvent;
import dev.florium.anticheat.events.TickEvent;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.manual.ManualReplay;
import dev.florium.anticheat.manual.ManualReviewService;
import dev.florium.anticheat.neural.NeuralRecording;
import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** CrystalML: сбор действий, запись окон и оценка новых атак. */
public final class CrystalMLCheck extends NeuralCheck {
    private static final int WINDOW_SIZE = NeuralSchemas.CRYSTAL.maximumFrames();
    private static final int PRE_ACTION_TICKS = WINDOW_SIZE / 2 - 1;
    private static final long ACTION_TIMEOUT_NANOS = 2_000_000_000L;
    private static final Map<UUID, CrystalMLCheck> INSTANCES = new ConcurrentHashMap<>();

    private final Deque<CrystalInputFrame> preActionTicks = new ArrayDeque<>(PRE_ACTION_TICKS);
    private final List<CrystalInputFrame> values = new ArrayList<>();
    private final List<ManualReplay.Frame> frames = new ArrayList<>();
    private final List<ManualReplay.Action> actions = new ArrayList<>();
    private final Map<String, Long> placements = new HashMap<>();

    private final CrystalMotion motion = new CrystalMotion();

    private long lastAction;
    private long lastAttack;
    private long began;
    private long lastTickAt;
    private long lastTick = -1;
    private int windowAttacks;
    private int tickAttacks;
    private boolean placedThisTick;
    private ActionFeatures tickAction;
    private Location replayLocation;
    private long capturedAt;
    private long enforcedAttacks;
    private Location previousTarget;
    private UUID world;
    private String playerName;
    private String worldName;
    private UUID playerId;
    private UUID replayTarget;
    private long tickAttacked = 0, tickPlaced = 0;

    public CrystalMLCheck(PlayerProfile profile) {
        super(profile, "crystal", "Crystal (ML)", "Neural crystal interaction detector");
        if (profile != null && profile.getPlayer() != null) {
            INSTANCES.put(profile.getPlayer().getUniqueId(), this);
        }
    }

    @Override
    public Material getGuiMaterial() {
        return Material.END_CRYSTAL;
    }

    public static void boundary(UUID player) {
        CrystalMLCheck check = INSTANCES.get(player);
        if (check != null) {
            synchronized (check) {
                check.reset();
            }
        }
    }

    public static void retire(UUID player) {
        boundary(player);
        INSTANCES.remove(player);
    }

    public static void clearAll() {
        for (CrystalMLCheck check : INSTANCES.values()) {
            synchronized (check) {
                check.reset();
            }
        }
        INSTANCES.clear();
    }

    public static int bufferedActions(UUID player) {
        CrystalMLCheck check = INSTANCES.get(player);
        if (check == null) {
            return 0;
        }
        synchronized (check) {
            return check.actions.size();
        }
    }

    private void reset() {
        clearWindow();
        preActionTicks.clear();
        lastTickAt = 0;
        lastTick = -1;
        motion.reset();
        resetCombat();
    }

    @Override
    public synchronized void onBoundary() {
        super.onBoundary();
        reset();
    }

    private void resetCombat() {
        placements.clear();
        lastAction = 0;
        lastAttack = 0;
        enforcedAttacks = 0;
        previousTarget = null;
        invalidatePrediction();
    }

    @Override
    public synchronized void event(Object event) {
        // Packet observations and unrelated checks cannot produce crystal samples.
        if (!(event instanceof RotationEvent || event instanceof TickEvent
                || event instanceof PlayerInteractEvent || event instanceof UseEntityEvent)) return;
        Player player = profile.getPlayer();
        updatePlayerContext(player);
        long now = System.nanoTime();
        if (event instanceof RotationEvent rotation) {
            var delta = rotation.getDelta();
            motion.rotate(delta.yaw(), delta.pitch(), rotation.getTo().yaw(), rotation.getTo().pitch(), now);
            return;
        }
        if (event instanceof TickEvent tick) {
            if (lastTick != -1 && tick.getTick() <= lastTick) return;
            if (lastTick != -1 && tick.getTick() != lastTick + 1) reset();
            lastTick = tick.getTick();
            if (combatExpired(now) && !isPredictionRunning()) {
                resetCombat();
            }
            recordTick(player, now);
            return;
        }

        CrystalAction action = resolveAction(event, player);
        if (action == null) {
            return;
        }
        if (combatExpired(now)) {
            resetCombat();
        }
        recordAction(player, action, now);
    }

    private boolean combatExpired(long now) {
        return replayLocation == null && lastAction != 0 && now - lastAction > ACTION_TIMEOUT_NANOS;
    }

    private void updatePlayerContext(Player player) {
        playerId = player.getUniqueId();
        playerName = player.getName();
        worldName = player.getWorld().getName();
        UUID currentWorld = player.getWorld().getUID();
        if (!Objects.equals(world, currentWorld)) {
            reset();
            world = currentWorld;
        }
    }

    private record CrystalAction(Location target, boolean placement) { }

    private record ActionFeatures(boolean attack, double distance, double matchedDelay, boolean matched,
                                  double errorYaw, double errorPitch, double switchYaw, double switchPitch,
                                  double attackInterval) {
        private static final ActionFeatures NONE = new ActionFeatures(false, 0, 0, false, 0, 0, 0, 0, 0);
    }

    private CrystalAction resolveAction(Object event, Player player) {
        if (event instanceof PlayerInteractEvent use
                && use.getPlayer().getUniqueId().equals(playerId)
                && use.getAction() == Action.RIGHT_CLICK_BLOCK
                && use.useItemInHand() != Event.Result.DENY) {
            // Bukkit фиксирует предмет и блок до расходования предмета или смены руки.
            if (use.getItem() == null || use.getItem().getType() != Material.END_CRYSTAL
                    || use.getClickedBlock() == null) {
                return null;
            }
            Location block = use.getClickedBlock().getLocation();
            Material material = use.getClickedBlock().getType();
            if (player.getLocation().distanceSquared(block) > 64
                    || (material != Material.OBSIDIAN && material != Material.BEDROCK)) {
                return null;
            }
            return new CrystalAction(block.add(.5, 1, .5), true);
        }
        if (event instanceof UseEntityEvent use && use.isAttack() && !use.isCancelled()
                && use.resolveTarget() instanceof EnderCrystal crystal && PlatformScheduler.isOwned(crystal)) {
            return new CrystalAction(crystal.getLocation(), false);
        }
        return null;
    }

    private void recordAction(Player player, CrystalAction action, long now) {
        Location target = action.target();
        boolean placement = action.placement();

        if (action.placement()) {
            tickPlaced = profile.tickBase;
        } else {
            tickAttacked = profile.tickBase;
        }

        placements.entrySet().removeIf(entry -> now - entry.getValue() > ACTION_TIMEOUT_NANOS);
        String key = target.getBlockX() + ":" + target.getBlockY() + ":" + target.getBlockZ();
        Long paired = placement ? null : placements.remove(key);
        if (placement) {
            if (placements.size() > 128) {
                placements.clear();
            }
            placements.put(key, now);
        }
        if (replayLocation == null) {
            if (preActionTicks.size() != PRE_ACTION_TICKS) return;
            values.addAll(preActionTicks);
            began = now;
            capturedAt = System.currentTimeMillis();
            replayTarget = UUID.randomUUID();
        }

        Location eye = player.getEyeLocation();
        Location aimTarget = target.clone().add(0, placement ? -.5 : 1, 0);
        var bearing = MathUtil.bearing(eye, aimTarget);
        var previous = previousTarget == null ? bearing : MathUtil.bearing(eye, previousTarget);
        // When actions share a tick, retain both markers and prefer attack target features.
        if (tickAction == null || !placement || !tickAction.attack()) {
            tickAction = new ActionFeatures(!placement, eye.distance(target),
                    paired == null ? 0 : (now - paired) / 1_000_000.0, paired != null,
                    MathUtil.wrapDegrees(bearing.yaw() - motion.lookYaw(eye.getYaw())),
                    bearing.pitch() - motion.lookPitch(eye.getPitch()),
                    MathUtil.wrapDegrees(bearing.yaw() - previous.yaw()), bearing.pitch() - previous.pitch(),
                    placement || lastAttack == 0 ? 0 : (now - lastAttack) / 1_000_000.0);
        }
        placedThisTick |= placement;
        previousTarget = aimTarget;
        if (!placement) {
            lastAttack = now;
            tickAttacks++;
        }
        lastAction = now;
        replayLocation = target;
        recordReplayFrame(player, target, now);
        actions.add(new ManualReplay.Action((now - began) / 1_000_000,
                placement ? ManualReplay.ActionType.SWING : ManualReplay.ActionType.ATTACK,
                placement ? ManualReplay.ActionOutcome.UNCONFIRMED : ManualReplay.ActionOutcome.HIT,
                replayTarget));
    }

    private void recordTick(Player player, long now) {
        ActionFeatures features = tickAction == null ? ActionFeatures.NONE : tickAction;
        double deltaMillis = lastTickAt == 0 ? 50 : (now - lastTickAt) / 1_000_000.0;
        var row = motion.sample(deltaMillis, placedThisTick, tickAttacks, features.distance(),
                features.matchedDelay(), features.matched(), features.errorYaw(), features.errorPitch(),
                features.switchYaw(), features.switchPitch(), features.attackInterval(), now, features.attack(), profile.tickBase - tickAttacked, profile.tickBase - tickPlaced);
        motion.endTick();
        lastTickAt = now;
        if (preActionTicks.size() == PRE_ACTION_TICKS) {
            preActionTicks.removeFirst();
        }
        preActionTicks.addLast(row);
        if (replayLocation == null) return;
        values.add(row);
        windowAttacks += tickAttacks;
        tickAttacks = 0;
        tickAction = null;
        placedThisTick = false;
        recordReplayFrame(player, replayLocation, now);
        if (values.size() != WINDOW_SIZE) {
            return;
        }

        if (windowAttacks > 0) {
            var input = CrystalInputFrame.window(values);
            boolean recording = NeuralRecording.recording(playerId, detector());
            try {
                captureWindow(input, recording);
            } finally {
                clearWindow();
            }
            if (!recording && player.getPing() <= 500) {
                queuePrediction(input, (modelId, result) ->
                        publishProbability(modelId, result.probability(), result.threshold()));
            }
        } else {
            clearWindow();
        }
    }

    private void clearWindow() {
        values.clear();
        frames.clear();
        actions.clear();
        tickAction = null;
        placedThisTick = false;
        windowAttacks = 0;
        tickAttacks = 0;
        replayLocation = null;
    }

    private void recordReplayFrame(Player player, Location target, long now) {
        frames.add(new ManualReplay.Frame((now - began) / 1_000_000,
                snapshot(player.getLocation(), player.isOnGround(), player.isSprinting(), player.isSneaking()),
                snapshot(target, false, false, false)));
    }

    private void publishProbability(String modelId, double probability, double threshold) {
        if (score(modelId, probability, threshold, true)) {
            alert("probability=" + Math.round(probability * 100) + "%", 1);
        }
    }

    private void captureWindow(NeuralWindow input, boolean recording) {
        long offset = frames.getLast().offsetMillis();
        ManualReplay replay = new ManualReplay(
                ManualReplay.CURRENT_SCHEMA_VERSION, UUID.randomUUID(), playerId, playerName,
                replayTarget, "Crystal", capturedAt, capturedAt + offset, worldName,
                List.copyOf(frames), List.copyOf(actions), List.of(input.archivedChannels(NeuralSchemas.CRYSTAL)),
                ManualReplay.Prediction.empty(), ManualReplay.InventorySnapshot.empty(), "crystal");
        if (recording) {
            NeuralRecording.capture(playerId, input, replay);
        } else {
            rememberWindow(input);
            ManualReviewService.captureDetectorReplay(replay);
        }
    }

    private static ManualReplay.Snapshot snapshot(
            Location location, boolean ground, boolean sprint, boolean sneak) {
        return new ManualReplay.Snapshot(location.getX(), location.getY(), location.getZ(),
                location.getYaw(), location.getPitch(), ground, sprint, sneak);
    }

}

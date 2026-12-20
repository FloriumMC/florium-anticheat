package dev.florium.anticheat.checks.neural.aim;

import dev.florium.anticheat.api.neural.NeuralSchemas;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.checks.neural.crystal.CrystalMLCheck;
import dev.florium.anticheat.config.ConfigCache;
import dev.florium.anticheat.events.AimFrameEvent;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.manual.ManualReviewService;
import dev.florium.anticheat.neural.NeuralCheckRegistry;
import dev.florium.anticheat.neural.NeuralRecording;
import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.platform.AsyncScheduler;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.player.rotation.Rotation;
import dev.florium.anticheat.saas.SaasClient;
import dev.florium.anticheat.utils.MessageUtils;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public final class AimMLCheck extends NeuralCheck {
    private static final long ATTACK_IDLE_MILLIS = 750L;
    private static final long SEQUENCE_GAP_MILLIS = 1_000L;
    private static final long INFERENCE_MAX_AGE_MILLIS = 5_000L;
    private static final long PRACTICE_TRACKING_MILLIS = 2_000L;
    private static final int WINDOW_SIZE = AimTickHistory.WINDOW;
    private static final Map<UUID, AimMLCheck> INSTANCES = new ConcurrentHashMap<>();

    private final Object stateLock = new Object();
    private final AimTickHistory<AimFrame> frames = new AimTickHistory<>();
    private final AimKinematics kinematics = new AimKinematics();
    private final AtomicLong sequenceGeneration = new AtomicLong();
    private CompletableFuture<Void> inferenceTail = CompletableFuture.completedFuture(null);
    private AimDatasetRecording.Session recordingSession;
    private long lastFrameAt;
    private Entity practiceTarget;
    private long practiceTargetUntil;
    private final AimAttackWindow<PendingWindow> windows = new AimAttackWindow<>();

    private PendingWindow lastAttack;

    private static final class PendingWindow {
        final int entityId;
        final long replayAttackId;
        final AimTickHistory<AimTargetFeatures> targets = new AimTickHistory<>();
        Player target;

        PendingWindow(int entityId, long replayAttackId, Player target) {
            this.entityId = entityId;
            this.replayAttackId = replayAttackId;
            this.target = target;
        }

        void append(AimFrame tick) {
            AimTargetFeatures previous = targets.isEmpty() ? AimTargetFeatures.MISSING : targets.getLast();
            targets.add(captureTarget(tick, previous, target));
        }
    }

    @Override
    public Material getGuiMaterial() {
        return Material.BOW;
    }

    public AimMLCheck(PlayerProfile profile) {
        super(profile, "aim", "Aim (ML)", "Aim check based on machine learning");

        // Checks creates one null-profile prototype to discover config.
        // Only real per-player instances belong to the live boundary registry.
        if (profile != null && profile.getPlayer() != null) {
            INSTANCES.put(profile.getPlayer().getUniqueId(), this);
        }

        experimental = true;
    }

    public static void acceptFrame(PlayerProfile profile, AimFrameEvent event) {
        AimMLCheck check = instance(profile);
        if (check != null && check.enabled && event != null) {
            synchronized (check.stateLock) {
                check.handleAimFrame(event);
            }
        }
    }

    public static void invalidateFrame(PlayerProfile profile) {
        AimMLCheck check = instance(profile);
        if (check != null) {
            synchronized (check.stateLock) {
                if (check.lastFrameAt != 0L) {
                    check.resetSequence();
                    check.resetPredictionBuffer();
                }
            }
        }
    }

    private static AimMLCheck instance(PlayerProfile profile) {
        if (profile == null || profile.getPlayer() == null) {
            return null;
        }
        AimMLCheck check = INSTANCES.get(profile.getPlayer().getUniqueId());
        return check != null && check.profile == profile ? check : null;
    }

    @Override
    public void event(Object event) {
        synchronized (stateLock) {
            if (event instanceof AimFrameEvent frame) {
                handleAimFrame(frame);
            } else if (event instanceof UseEntityEvent interaction && interaction.isAttack()) {
                handleAttack(interaction);
            }
        }
    }

    private void handleAimFrame(AimFrameEvent event) {
        AimDatasetRecording.Session recording = currentRecording();
        long now = event.capturedAt();
        if (lastFrameAt > 0L && (now < lastFrameAt || now - lastFrameAt > SEQUENCE_GAP_MILLIS)) {
            resetSequence();
            resetPredictionBuffer();
        }
        lastFrameAt = now;

        Rotation delta = sanitizeRotation(event.delta(), event.rotationChanged());
        if (delta == null) {
            resetSequence();
            return;
        }
        Location location = event.location();
        if (location == null || location.getWorld() == null) {
            resetSequence();
            return;
        }
        rememberFrame(event, delta, location);
        windows.afterMovement();
        AimAttackWindow.Entry<PendingWindow> completed;
        while ((completed = windows.pollReady()) != null) {
            submitWindow(recording, completed);
        }
    }

    private void handleAttack(UseEntityEvent event) {
        if (event.isCancelled() || !isEligibleAttack()) return;

        currentRecording();
        Entity target = event.resolveTarget();
        if (!isAimTarget(target)) {
            return;
        }
        Player geometryTarget = target instanceof Player player && isGeometryTarget(player) ? player : null;
        practiceTarget = geometryTarget != null && geometryTarget.hasMetadata("NPC") ? geometryTarget : null;
        practiceTargetUntil = lastFrameAt + PRACTICE_TRACKING_MILLIS;
        int entityId = event.getEntityId();
        kinematics.attack();
        AimFrame attackFrame = frames.isEmpty() ? null : frames.getLast();
        if (attackFrame != null) {
            if (attackFrame.attackedEntityId != null && attackFrame.attackedEntityId != entityId) {
                attackFrame.mixedTargets = true;
            }
            attackFrame.attackedEntityId = entityId;
            if (practiceTarget != null) attackFrame.practicePosition = practicePosition(practiceTarget, attackFrame.capturedAt);
        }

        if (windows.canStart(frames.size())) {
            PendingWindow window = new PendingWindow(entityId, event.getReplayAttackId(), geometryTarget);
            windows.start(window, frames.size());
            // Keep the entire prefix for the idle fallback, even if the target dies.
            for (AimFrame tick : frames) window.append(tick);
            lastAttack = window;
            AsyncScheduler.later(() -> flushIdle(window), ATTACK_IDLE_MILLIS, TimeUnit.MILLISECONDS);
        }
    }

    private void flushIdle(PendingWindow expected) {
        synchronized (stateLock) {
            if (lastAttack != expected || instance(profile) != this || !enabled) return;
            AimDatasetRecording.Session recording = currentRecording();
            lastAttack = null;
            AimAttackWindow.Entry<PendingWindow> completed;
            while ((completed = windows.pollIdle(frames.size())) != null) {
                submitWindow(recording, completed);
            }
        }
    }

    private void submitWindow(AimDatasetRecording.Session recording, AimAttackWindow.Entry<PendingWindow> entry) {
        PendingWindow window = entry.attack();
        var input = AimInputFrame.window(collectFrames(window, entry.anchor()));
        if (recording != null) {
            if (entry.primary()) recording.capture(input, 64);
            if (!ConfigCache.TEST && !AimTrainingPreview.watching(profile.getPlayer().getUniqueId())) {
                return;
            }
        }
        var replayInput = input.archivedChannels(NeuralSchemas.AIM);
        String rejection = AimSampleQuality.rejectionReason(replayInput);
        if (rejection != null) {
            profile.debug("&7AimML sample rejected: " + rejection);
            return;
        }
        queueInference(input, replayInput, frames.getLast().capturedAt, recording == null && entry.primary(), window.replayAttackId);
    }

    private AimDatasetRecording.Session currentRecording() {
        AimDatasetRecording.Session current = AimDatasetRecording.session(profile.getPlayer().getUniqueId());
        if (recordingSession != current) {
            resetSequence();
            resetPredictionBuffer();
            recordingSession = current;
        }
        return current;
    }

    private void resetSequence() {
        frames.clear();
        kinematics.clear();
        practiceTarget = null;
        windows.clear();
        lastAttack = null;
        lastFrameAt = 0L;
        resetInferenceQueue();
    }

    private void resetInferenceQueue() {
        sequenceGeneration.incrementAndGet();
        inferenceTail = CompletableFuture.completedFuture(null);
    }

    private void rememberFrame(AimFrameEvent event, Rotation delta, Location location) {
        AimFrame previous = frames.isEmpty() ? null : frames.getLast();
        long deltaMillis = previous == null ? 50L : Math.clamp(event.capturedAt() - previous.capturedAt, 1L, 250L);
        double horizontalMovement = 0.0D;
        if (previous != null && location.getWorld().equals(previous.location.getWorld())) {
            horizontalMovement = MathUtil.horizontalDistance(previous.location, location);
        }
        AimFrame frame = new AimFrame(
                delta, event.rotationChanged(), kinematics.tick(delta.yaw(), delta.pitch()),
                event.capturedAt(), deltaMillis, horizontalMovement, location.clone(), profile.isSneaking());
        if (practiceTarget != null && event.capturedAt() <= practiceTargetUntil && practiceTarget.isValid()) {
            frame.practicePosition = practicePosition(practiceTarget, event.capturedAt());
        }
        windows.forEachPending(window -> {
            if (window.target != null && !isGeometryTarget(window.target)) {
                window.targets.add(AimTargetFeatures.MISSING);
            } else {
                window.append(frame);
            }
        });
        frames.add(frame);
    }

    private static AimTargetFeatures captureTarget(AimFrame tick, AimTargetFeatures previous, Player activeTarget) {
        if (activeTarget == null) return AimTargetFeatures.MISSING;
        var practice = tick.practicePosition;
        return AimTargetFeatures.capture(tick.location, tick.sneaking, tick.capturedAt, activeTarget,
                practice != null && practice.id().equals(activeTarget.getUniqueId()) ? practice.snapshot() : null,
                previous);
    }

    private record PracticePosition(UUID id, AimPositionHistory.Snapshot snapshot) { }

    private static PracticePosition practicePosition(Entity target, long capturedAt) {
        return new PracticePosition(target.getUniqueId(), new AimPositionHistory.Snapshot(
                capturedAt, target.getLocation(), 0, target instanceof Player player && player.isSneaking()));
    }

    private boolean isEligibleAttack() {
        Player attacker = profile.getPlayer();
        return System.currentTimeMillis() - profile.getLastTeleport() >= 1_500L
                && !attacker.isDead() && !attacker.isInsideVehicle()
                && attacker.getGameMode() != GameMode.SPECTATOR && profile.transactionPing <= 300L;
    }

    private static boolean isAimTarget(Entity target) {
        return target instanceof Player || target != null && target.hasMetadata("NPC");
    }

    private boolean isGeometryTarget(Player target) {
        if (!PlatformScheduler.isOwned(target)) return false;
        Player attacker = profile.getPlayer();
        long now = System.currentTimeMillis();
        PlayerProfile targetProfile =
                Players.find(
                        target.getUniqueId());
        boolean practiceTarget = target.hasMetadata("NPC")
                || targetProfile == null && !target.isOnline();
        Location targetLocation = targetProfile == null ? null : targetProfile.getTo();
        if (targetLocation == null) {
            targetLocation = target.getLocation();
        }

        if (targetProfile != null && now - targetProfile.getLastTeleport() < 1_500L
                || !practiceTarget && target.isDead()
                || target.isInsideVehicle()
                || !practiceTarget && (target.isFlying() || target.getGameMode() == GameMode.SPECTATOR)
                || attacker.getWorld() == null
                || targetLocation == null
                || targetLocation.getWorld() == null
                || !attacker.getWorld().equals(targetLocation.getWorld())) {
            return false;
        }
        double maxDistance = 6.5D;
        return attacker.getLocation().distanceSquared(targetLocation) <= maxDistance * maxDistance;
    }

    @Override
    public CompletableFuture<RestoreResult> restore(boolean cheat) {
        if (instance(profile) != this) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "AimML history is not available for this player"));
        }
        return AimDatasetRecording.track(super.restore(cheat));
    }

    public static void clearRecordingState(UUID playerId) {
        NeuralRecording.stop(playerId);
        CrystalMLCheck.retire(playerId);
        AimDatasetRecording.stop(playerId);
        AimTrainingPreview.removePlayer(playerId);
        AimMLCheck check = INSTANCES.remove(playerId);
        if (check != null) {
            check.resetPlayerState();
        }
        handleBoundary(playerId);
    }

    public static void clearAllRecordingState() {
        NeuralRecording.stopAll();
        AimDatasetRecording.stopAll();
        INSTANCES.values().forEach(AimMLCheck::resetPlayerState);
        INSTANCES.clear();
        AimTrainingPreview.clear();
        AimPositionHistory.clear();
    }

    public static void handleBoundary(UUID playerId) {
        NeuralCheckRegistry.boundary(playerId);
        if (playerId == null) {
            return;
        }
        AimPositionHistory.remove(playerId);
        for (AimMLCheck check : INSTANCES.values()) {
            synchronized (check.stateLock) {
                if (playerId.equals(check.profile.getPlayer().getUniqueId())) {
                    check.resetPlayerState();
                } else {
                    check.windows.forEachPending(window -> {
                        if (window.target != null && playerId.equals(window.target.getUniqueId())) window.target = null;
                    });
                    if (check.practiceTarget != null && playerId.equals(check.practiceTarget.getUniqueId())) {
                        check.practiceTarget = null;
                    }
                }
            }
        }
    }

    @Override
    public void clearBuffer() {
        synchronized (stateLock) {
            resetPredictionBuffer();
        }
    }

    private void resetPlayerState() {
        synchronized (stateLock) {
            resetSequence();
            resetPredictionBuffer();
        }
    }

    private void queueInference(NeuralWindow input,
                                List<List<Double>> replayInput, long capturedAt, boolean enforce, long replayAttackId) {
        Player player = profile.getPlayer();
        rememberWindow(input);

        if (replayAttackId > 0) ManualReviewService.captureModelSample(player.getUniqueId(), replayInput, replayAttackId);
        long generation = sequenceGeneration.get();
        String requestedModel = model();
        // Serialize requests within this recording mode without blocking the scheduler on HTTP.
        inferenceTail = inferenceTail.handle((ignored, failure) -> null).thenComposeAsync(ignored -> {
            if (generation != sequenceGeneration.get() || !requestedModel.equals(model())
                    || !isFreshInference(capturedAt, System.currentTimeMillis(), INFERENCE_MAX_AGE_MILLIS)) {
                return CompletableFuture.<SaasClient.InferenceResponse>completedFuture(null);
            }
            return SaasClient.inferNeural(input, requestedModel, player.getUniqueId(), AimTrainingPreview.watching(player.getUniqueId()));
        }, AsyncScheduler::run).handleAsync((response, failure) -> {
            synchronized (stateLock) {
                if (generation != sequenceGeneration.get() || !requestedModel.equals(model())
                        || recordingSession != AimDatasetRecording.session(player.getUniqueId())) {
                    return null;
                }
                if (failure != null) {
                    profile.debug("&cAimML cloud inference failed: " + SaasClient.readableMessage(failure));
                } else if (response != null) {
                    if (isFreshInference(capturedAt, System.currentTimeMillis(), INFERENCE_MAX_AGE_MILLIS)) {
                        AimTrainingPreview.show(player, response.preview());
                    }
                    if (response.ready()) {
                        profile.debug("&7AimML probability=" + response.probability()
                                + ", threshold=" + response.threshold());
                        applyInference(response.modelIdOr(requestedModel), response.probability(), response.threshold(), capturedAt, enforce, replayAttackId);
                    } else if (response.preview() != null && response.preview().pending()) {
                        var candidate = response.preview();
                        profile.debug("&7AimML candidate probability=" + candidate.probability()
                                + ", threshold=" + candidate.threshold());
                        applyInference(response.modelIdOr(requestedModel), candidate.probability(), candidate.threshold(), capturedAt, false, replayAttackId);
                    } else {
                        profile.debug("&7AimML: SaaS returned no ready model");
                    }
                }
            }
            return null;
        }, AsyncScheduler::run);
    }

    private void applyInference(String modelId, double probability, double threshold, long capturedAt,
                                boolean enforce, long replayAttackId) {
        Player player = profile.getPlayer();
        if (replayAttackId > 0) ManualReviewService.capturePrediction(player.getUniqueId(), modelId, probability, threshold, replayAttackId);

        boolean fresh = isFreshInference(capturedAt, System.currentTimeMillis(), INFERENCE_MAX_AGE_MILLIS);
        boolean shouldEnforce = enabled && CheckEvents.isRemoteEnabled() && profile.isOnline() && fresh && enforce;
        boolean flagged = score(modelId, probability, threshold, shouldEnforce);

        String displayProbability = "&" + MessageUtils.probabilityColor(probability).asHexString()
                + Math.round(probability * 100) + "%";
        if (flagged) {
            if (replayAttackId > 0) ManualReviewService.captureFlag(player, probability, threshold);
            alert("probability=" + displayProbability, 1);
        }
    }

    static boolean isFreshInference(long capturedAt, long now, long timeout) {
        return timeout > 0L && capturedAt > 0L && now >= capturedAt
                && now - capturedAt <= timeout;
    }

    private List<AimInputFrame> collectFrames(PendingWindow window, int anchor) {
        List<AimInputFrame> rows = new ArrayList<>(WINDOW_SIZE);
        List<AimFrame> ticks = frames.snapshot();
        var targets = window.targets.snapshot();
        int from = 0, to = ticks.size();
        for (int index = 0; index < ticks.size(); index++) {
            AimFrame tick = ticks.get(index);
            if (!tick.mixedTargets && (tick.attackedEntityId == null || tick.attackedEntityId == window.entityId)) continue;
            if (index < anchor) from = index + 1;
            else if (index > anchor) { to = index; break; }
            else { from = anchor + 1; to = anchor + 1; break; }
        }
        for (int index = 0; index < ticks.size(); index++) {
            AimFrame tick = ticks.get(index);
            AimTargetFeatures features = index >= from && index < to ? targets.get(index) : AimTargetFeatures.MISSING;
            boolean attacked = tick.attackedEntityId != null;
            rows.add(new AimInputFrame(tick.location, tick.delta, tick.motion, features, tick.deltaMillis,
                    tick.horizontalMovement, tick.rotationChanged, attacked, tick.sneaking, tick.mixedTargets));
        }
        return rows;
    }

    private static final class AimFrame {
        private final Rotation delta;
        private final boolean rotationChanged;
        private final AimKinematics.Motion motion;
        private final long capturedAt;
        private final long deltaMillis;
        private final double horizontalMovement;
        private final Location location;
        private final boolean sneaking;
        private PracticePosition practicePosition;
        private Integer attackedEntityId;
        private boolean mixedTargets;

        private AimFrame(Rotation delta, boolean rotationChanged, AimKinematics.Motion motion,
                         long capturedAt, long deltaMillis, double horizontalMovement, Location location, boolean sneaking) {
            this.delta = delta;
            this.rotationChanged = rotationChanged;
            this.motion = motion;
            this.capturedAt = capturedAt;
            this.deltaMillis = deltaMillis;
            this.horizontalMovement = horizontalMovement;
            this.location = location;
            this.sneaking = sneaking;
        }
    }

    private Rotation sanitizeRotation(
            Rotation delta,
            boolean rotationChanged
    ) {
        if (delta == null
                || !Float.isFinite(delta.yaw())
                || !Float.isFinite(delta.pitch())) {
            return null;
        }
        float yaw = rotationChanged
                ? MathUtil.wrapDegrees(delta.yaw()) : 0.0F;
        float pitch = rotationChanged
                ? delta.pitch() : 0.0F;
        if (Math.abs(pitch) > 180.0F) {
            return null;
        }
        return new Rotation(yaw, pitch);
    }

}

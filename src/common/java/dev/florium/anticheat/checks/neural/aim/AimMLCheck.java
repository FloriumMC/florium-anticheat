package dev.florium.anticheat.checks.neural.aim;

import dev.florium.anticheat.api.neural.AimCapture;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.checks.neural.crystal.CrystalMLCheck;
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
import java.util.concurrent.atomic.AtomicLong;

public final class AimMLCheck extends NeuralCheck {
    private static final long SEQUENCE_GAP_MILLIS = 1_000L;
    private static final long INFERENCE_MAX_AGE_MILLIS = 5_000L;
    private static final long PRACTICE_TRACKING_MILLIS = 2_000L;
    private static final int WINDOW_SIZE = AimTickHistory.WINDOW;
    private static final Map<UUID, AimMLCheck> INSTANCES = new ConcurrentHashMap<>();

    private final Object stateLock = new Object();
    private final AimTickHistory<AimFrame> frames = new AimTickHistory<>();
    private final AimKinematics kinematics = new AimKinematics();
    private final AtomicLong sequenceGeneration = new AtomicLong();
    private final AimInferenceQueue<SaasClient.InferenceResponse> inference = new AimInferenceQueue<>(AsyncScheduler::run);
    private AimDatasetRecording.Session recordingSession;
    private long lastFrameAt;
    private Entity practiceTarget;
    private long practiceTargetUntil;
    private final AimAttackWindow<PendingWindow> windows = new AimAttackWindow<>();

    private PendingWindow beforeFirstFrame;
    private final AimTickClock clock = new AimTickClock();

    static final class PendingWindow {
        final int entityId;
        final List<Long> replayAttackIds = new ArrayList<>();
        AimDatasetRecording.Session recording;
        boolean eligible;
        boolean mixed;
        final AimTickHistory<AimTargetFeatures> targets = new AimTickHistory<>();
        Player target;

        PendingWindow(int entityId, Player target, boolean eligible) {
            this.entityId = entityId;
            this.eligible = eligible;
            this.target = target;
        }

        void attack(long replayId) {
            if (replayId > 0) replayAttackIds.add(replayId);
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
            AimMLCheck previous = INSTANCES.put(profile.getPlayer().getUniqueId(), this);
            if (previous != null) previous.resetPlayerState();
        }

        experimental = true;
    }

    public static void acceptFrame(PlayerProfile profile, AimFrameEvent event) {
        AimMLCheck check = instance(profile);
        if (check != null && check.enabled && event != null) {
            synchronized (check.stateLock) {
                check.clock.movement();
                check.handleAimFrame(event);
            }
        }
    }

    public static void endServerTick(PlayerProfile profile) {
        AimMLCheck check = instance(profile);
        if (check == null || !check.enabled) return;
        synchronized (check.stateLock) {
            check.endTick(false, System.currentTimeMillis());
        }
    }

    public static void endClientTick(PlayerProfile profile, long receivedAt) {
        AimMLCheck check = instance(profile);
        if (check == null || !check.enabled) return;
        synchronized (check.stateLock) {
            check.endTick(true, receivedAt);
        }
    }

    // Stationary clients can omit flying packets. Sample their unchanged pose
    // once at the tick boundary, never on top of a received movement frame.
    private void endTick(boolean clientEnd, long now) {
        if (!clock.needsStationaryFrame(clientEnd) || now - profile.getLastTeleport() < 500L) return;
        Location pose = profile.getTo();
        if (pose == null || pose.getWorld() == null) return;
        handleAimFrame(new AimFrameEvent(profile, Rotation.ZERO, false, false, now, pose, null));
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
                clock.movement();
                handleAimFrame(frame);
            } else if (event instanceof UseEntityEvent interaction && interaction.isAttack()) {
                handleAttack(interaction);
            }
        }
    }

    private void handleAimFrame(AimFrameEvent event) {
        currentRecording();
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
        if (beforeFirstFrame != null) {
            PendingWindow early = beforeFirstFrame;
            beforeFirstFrame = null;
            markAttack(early, early.entityId);
            if (early.mixed) frames.getLast().mixedTargets = true;
        }
        AimAttackWindow.Entry<PendingWindow> completed;
        while ((completed = windows.pollReady()) != null) {
            submitWindow(completed);
        }
    }

    private void handleAttack(UseEntityEvent event) {
        if (event.isCancelled()) return;

        currentRecording();
        Entity target = event.resolveTarget();
        if (!isAimTarget(target)) {
            return;
        }
        Player geometryTarget = target instanceof Player player && isGeometryTarget(player) ? player : null;
        practiceTarget = geometryTarget != null && geometryTarget.hasMetadata("NPC") ? geometryTarget : null;
        practiceTargetUntil = lastFrameAt + PRACTICE_TRACKING_MILLIS;
        int entityId = event.getEntityId();

        PendingWindow active = windows.active();
        if (active != null) {
            active.attack(event.getReplayAttackId());
            active.eligible |= isEligibleAttack();
            reserveRecording(active);
            markAttackFrame(entityId);
            return;
        }
        if (beforeFirstFrame != null) {
            beforeFirstFrame.attack(event.getReplayAttackId());
            beforeFirstFrame.eligible |= isEligibleAttack();
            beforeFirstFrame.mixed |= entityId != beforeFirstFrame.entityId;
            reserveRecording(beforeFirstFrame);
            return;
        }
        PendingWindow window = new PendingWindow(entityId, geometryTarget, isEligibleAttack());
        window.attack(event.getReplayAttackId());
        reserveRecording(window);
        if (frames.isEmpty()) {
            beforeFirstFrame = window;
            return;
        }
        markAttack(window, entityId);
    }

    private void reserveRecording(PendingWindow window) {
        if (window.recording != null) return;
        window.recording = AimDatasetRecording.reserve(profile.getPlayer().getUniqueId());
    }

    private void markAttack(PendingWindow window, int entityId) {
        markAttackFrame(entityId);
        windows.start(window, frames.size());
        for (AimFrame tick : frames) window.append(tick);
    }

    private void markAttackFrame(int entityId) {
        kinematics.attack();
        AimFrame frame = frames.getLast();
        frame.mark(entityId);
        if (practiceTarget != null) frame.practicePosition = practicePosition(practiceTarget, frame.capturedAt);
    }

    private void submitWindow(AimAttackWindow.Entry<PendingWindow> entry) {
        PendingWindow window = entry.attack();
        NeuralWindow input;
        try {
            input = AimInputFrame.window(collectFrames(frames.snapshot(), window, entry.anchor()));
        } catch (IllegalArgumentException invalid) {
            if (window.recording != null) window.recording.finish(null);
            profile.debug("&cAimML invalid window: " + invalid.getMessage());
            return;
        }
        boolean primary = entry.primary() && window.eligible;
        if (window.recording != null) {
            try {
                window.recording.finish(input);
            } catch (RuntimeException failure) {
                profile.debug("&cAimML dataset upload failed: " + failure.getMessage());
            }
        }
        var replayInput = input.archivedChannels(AimCapture.TICK);
        String rejection = AimSampleQuality.rejectionReason(replayInput);
        if (rejection != null) {
            profile.debug("&7AimML sample rejected: " + rejection);
            return;
        }
        queueInference(input, replayInput, frames.getLast().capturedAt, window.recording == null && recordingSession == null && primary, List.copyOf(window.replayAttackIds));
    }

    private void currentRecording() {
        AimDatasetRecording.Session current = AimDatasetRecording.session(profile.getPlayer().getUniqueId());
        if (recordingSession != current) {
            resetPredictionBuffer();
            recordingSession = current;
        }
    }

    private void resetSequence() {
        // Never join ticks across teleports or world changes. Where possible,
        // finish from the last 32 real ticks before clearing the history.
        AimAttackWindow.Entry<PendingWindow> entry;
        while ((entry = windows.pollIdle(frames.size())) != null) submitWindow(entry);
        windows.forEachPending(this::incomplete);
        if (beforeFirstFrame != null) incomplete(beforeFirstFrame);
        frames.clear();
        kinematics.clear();
        practiceTarget = null;
        windows.clear();
        beforeFirstFrame = null;
        lastFrameAt = 0L;
        sequenceGeneration.incrementAndGet();
    }

    private void incomplete(PendingWindow window) {
        if (window.recording != null) window.recording.finish(null);
        profile.debug("&7AimML interrupted before 32 ticks: " + frames.size());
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

    public static void stopRecording(UUID playerId) {
        AimDatasetRecording.stop(playerId);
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
        INSTANCES.values().forEach(AimMLCheck::resetPlayerState);
        AimDatasetRecording.stopAll();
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
                    if (check.beforeFirstFrame != null && check.beforeFirstFrame.target != null
                            && playerId.equals(check.beforeFirstFrame.target.getUniqueId())) {
                        check.beforeFirstFrame.target = null;
                    }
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
            clock.reset();
            resetSequence();
            resetPredictionBuffer();
        }
    }

    private void queueInference(NeuralWindow input,
                                List<List<Double>> replayInput, long capturedAt, boolean enforce, List<Long> replayAttackIds) {
        Player player = profile.getPlayer();
        rememberWindow(input);

        for (long replayAttackId : replayAttackIds) ManualReviewService.captureModelSample(player.getUniqueId(), replayInput, replayAttackId);
        long generation = sequenceGeneration.get();
        String requestedModel = model();
        AimDatasetRecording.Session session = recordingSession;
        UUID playerId = player.getUniqueId();
        inference.submit(() -> SaasClient.inferNeural(input, requestedModel, playerId,
                AimTrainingPreview.watching(playerId)), (response, failure) -> {
            synchronized (stateLock) {
                if (generation != sequenceGeneration.get() || !requestedModel.equals(model())
                        || session != AimDatasetRecording.session(player.getUniqueId())) {
                    return;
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
                        applyInference(response.modelIdOr(requestedModel), response.probability(), response.threshold(), capturedAt, enforce, replayAttackIds);
                    } else if (response.preview() != null && response.preview().pending()) {
                        var candidate = response.preview();
                        profile.debug("&7AimML candidate probability=" + candidate.probability()
                                + ", threshold=" + candidate.threshold());
                        applyInference(response.modelIdOr(requestedModel), candidate.probability(), candidate.threshold(), capturedAt, false, replayAttackIds);
                    } else {
                        profile.debug("&7AimML: SaaS returned no ready model");
                    }
                }
            }
        });
    }

    private void applyInference(String modelId, double probability, double threshold, long capturedAt,
                                boolean enforce, List<Long> replayAttackIds) {
        Player player = profile.getPlayer();
        for (long replayAttackId : replayAttackIds) ManualReviewService.capturePrediction(player.getUniqueId(), modelId, probability, threshold, replayAttackId);

        boolean fresh = isFreshInference(capturedAt, System.currentTimeMillis(), INFERENCE_MAX_AGE_MILLIS);
        boolean shouldEnforce = enabled && CheckEvents.isRemoteEnabled() && profile.isOnline() && fresh && enforce;
        boolean flagged = score(modelId, probability, threshold, shouldEnforce);

        String displayProbability = "&" + MessageUtils.probabilityColor(probability).asHexString()
                + Math.round(probability * 100) + "%";
        if (flagged) {
            if (!replayAttackIds.isEmpty()) ManualReviewService.captureFlag(player, probability, threshold);
            alert("probability=" + displayProbability, 1);
        }
    }

    static boolean isFreshInference(long capturedAt, long now, long timeout) {
        return timeout > 0L && capturedAt > 0L && now >= capturedAt
                && now - capturedAt <= timeout;
    }

    static List<AimInputFrame> collectFrames(List<AimFrame> ticks, PendingWindow window, int anchor) {
        List<AimInputFrame> rows = new ArrayList<>(WINDOW_SIZE);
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

    static final class AimFrame {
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

        void mark(int entityId) {
            mixedTargets |= attackedEntityId != null && attackedEntityId != entityId;
            attackedEntityId = entityId;
        }

        AimFrame(Rotation delta, boolean rotationChanged, AimKinematics.Motion motion,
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

    static Rotation sanitizeRotation(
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

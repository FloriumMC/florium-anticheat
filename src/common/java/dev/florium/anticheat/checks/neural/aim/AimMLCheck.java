package dev.florium.anticheat.checks.neural.aim;

import dev.florium.anticheat.api.neural.AimCapture;
import dev.florium.anticheat.api.config.ServerReport.Parameter;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.checks.neural.crystal.CrystalMLCheck;
import dev.florium.anticheat.events.MovementFrameEvent;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.manual.ManualReviewService;
import dev.florium.anticheat.manual.ManualReplay;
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
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class AimMLCheck extends NeuralCheck {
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
    private volatile boolean inferenceMobs;
    private Entity practiceTarget;
    private long practiceTargetUntil;
    private final AimAttackWindow<PendingWindow> windows = new AimAttackWindow<>();

    private PendingWindow beforeFirstFrame;

    static final class PendingWindow {
        final int entityId;
        final List<Long> replayAttackIds = new ArrayList<>();
        AimDatasetRecording.Session recording;
        boolean eligible;
        boolean mixed;
        final AimTickHistory<AimTargetFeatures> targets = new AimTickHistory<>();
        Entity target;
        UUID targetId;
        String targetName;
        boolean includesMob;

        PendingWindow(int entityId, Entity target, boolean eligible) {
            this.entityId = entityId;
            this.eligible = eligible;
            this.target = target;
        }

        void attack(long replayId, boolean mob) {
            includesMob |= mob;
            if (replayId > 0) replayAttackIds.add(replayId);
        }

        void append(AimFrame tick, boolean live) {
            AimTargetFeatures previous = targets.isEmpty() ? AimTargetFeatures.MISSING : targets.getLast();
            targets.add(captureTarget(tick, previous, target, live));
        }
    }

    @Override
    public Material getGuiMaterial() {
        return Material.BOW;
    }

    public AimMLCheck(PlayerProfile profile) {
        super(profile, "aim", "Aim (ML)", "Aim check based on machine learning");
        localCfg.put("inference_mobs", false);
        settingDetails.put("inference_mobs", new Parameter("Проверять удары по мобам", Parameter.Kind.BOOLEAN, null, null));

        // Checks creates one null-profile prototype to discover config.
        // Only real per-player instances belong to the live boundary registry.
        if (profile != null && profile.getPlayer() != null) {
            AimMLCheck previous = INSTANCES.put(profile.getPlayer().getUniqueId(), this);
            if (previous != null) previous.resetPlayerState();
        }

        experimental = true;
    }

    @Override
    public void applyConfig(Map<String, Object> params) {
        super.applyConfig(params);
        inferenceMobs = Boolean.TRUE.equals(params.get("inference_mobs"));
    }

    public static void invalidateFrame(PlayerProfile profile) {
        AimMLCheck check = instance(profile);
        if (check != null) {
            synchronized (check.stateLock) {
                if (check.lastFrameAt != 0L || check.beforeFirstFrame != null) {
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
            if (event instanceof MovementFrameEvent frame) {
                handleAimFrame(frame);
            } else if (event instanceof UseEntityEvent interaction && interaction.isAttack()) {
                handleAttack(interaction);
            }
        }
    }

    private void handleAimFrame(MovementFrameEvent event) {
        currentRecording();
        long now = event.capturedAt();
        // A stationary client can leave a long gap between consecutive movement packets.
        if (now < lastFrameAt) {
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
        boolean mob = target instanceof Mob && !target.hasMetadata("NPC");
        Entity geometryTarget = (target instanceof Player || mob) && isGeometryTarget(target) ? target : null;
        practiceTarget = geometryTarget instanceof Player && geometryTarget.hasMetadata("NPC") ? geometryTarget : null;
        practiceTargetUntil = lastFrameAt + PRACTICE_TRACKING_MILLIS;
        int entityId = event.getEntityId();

        PendingWindow active = windows.active();
        if (active != null) {
            active.attack(event.getReplayAttackId(), mob);
            active.eligible |= isEligibleAttack();
            reserveRecording(active);
            markAttackFrame(entityId, mob);
            return;
        }
        if (beforeFirstFrame != null) {
            beforeFirstFrame.attack(event.getReplayAttackId(), mob);
            beforeFirstFrame.eligible |= isEligibleAttack();
            beforeFirstFrame.mixed |= entityId != beforeFirstFrame.entityId;
            reserveRecording(beforeFirstFrame);
            return;
        }
        PendingWindow window = new PendingWindow(entityId, geometryTarget, isEligibleAttack());
        window.targetId = target.getUniqueId();
        window.targetName = target.getName().isBlank() ? target.getType().name() : target.getName();
        window.attack(event.getReplayAttackId(), mob);
        reserveRecording(window);
        if (frames.isEmpty()) {
            beforeFirstFrame = window;
            return;
        }
        markAttack(window, entityId);
    }

    private void reserveRecording(PendingWindow window) {
        if (window.includesMob || window.recording != null) return;
        window.recording = AimDatasetRecording.reserve(profile.getPlayer().getUniqueId());
    }

    private void markAttack(PendingWindow window, int entityId) {
        markAttackFrame(entityId, window.includesMob);
        windows.start(window, frames.size());
        for (AimFrame tick : frames) window.append(tick, tick == frames.getLast());
    }

    private void markAttackFrame(int entityId, boolean mob) {
        kinematics.attack();
        AimFrame frame = frames.getLast();
        frame.mark(entityId);
        frame.mobAttack |= mob;
        if (practiceTarget != null) frame.practicePosition = practicePosition(practiceTarget, frame.capturedAt);
    }

    private void submitWindow(AimAttackWindow.Entry<PendingWindow> entry) {
        PendingWindow window = entry.attack();
        var ticks = frames.snapshot();
        // The pre-roll can overlap the previous burst. Mob samples are for inference only.
        boolean includesMob = window.includesMob || ticks.stream().anyMatch(tick -> tick.mobAttack);
        NeuralWindow input;
        List<AimInputFrame> rows;
        try {
            rows = collectFrames(ticks, window, entry.anchor());
            input = AimInputFrame.window(rows);
        } catch (IllegalArgumentException invalid) {
            if (window.recording != null) window.recording.finish(null);
            profile.debug("&cAimML invalid window: " + invalid.getMessage());
            return;
        }
        boolean primary = entry.primary() && window.eligible;
        if (window.recording != null) {
            try {
                window.recording.finish(includesMob ? null : input);
            } catch (RuntimeException failure) {
                profile.debug("&cAimML dataset upload failed: " + failure.getMessage());
            }
        }
        var replayInput = input.archivedChannels(AimCapture.PACKETS);
        String rejection = AimSampleQuality.rejectionReason(replayInput);
        if (rejection != null) {
            profile.debug("&7AimML sample rejected: " + rejection);
            return;
        }
        if (!includesMob) rememberWindow(input);
        boolean enforce = window.recording == null && recordingSession == null && primary;
        AimEvidence evidence = null;
        if (enforce && ManualReviewService.isCapturingCombat()) {
            var player = profile.getPlayer();
            evidence = new AimEvidence(player.getUniqueId(), player.getName(), window.targetId, window.targetName,
                    ticks.getLast().capturedAt, ticks.getLast().location.getWorld().getName(), List.copyOf(rows),
                    includesMob ? List.of() : List.of(replayInput));
        }
        queueInference(input, replayInput, frames.getLast().capturedAt, enforce,
                includesMob ? List.of() : List.copyOf(window.replayAttackIds), evidence);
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

    private void rememberFrame(MovementFrameEvent event, Rotation delta, Location location) {
        AimFrame previous = frames.isEmpty() ? null : frames.getLast();
        long deltaMillis = previous == null ? 50L : Math.clamp(event.capturedAt() - previous.capturedAt, 1L, 250L);
        double horizontalMovement = 0.0D;
        if (previous != null && location.getWorld().equals(previous.location.getWorld())) {
            horizontalMovement = MathUtil.horizontalDistance(previous.location, location);
        }
        AimFrame frame = new AimFrame(
                delta, event.rotationChanged(), kinematics.tick(delta.yaw(), delta.pitch()),
                event.capturedAt(), deltaMillis, horizontalMovement, location.clone(), profile.isSneaking());
        if (practiceTarget != null && event.capturedAt() <= practiceTargetUntil
                && PlatformScheduler.isOwned(practiceTarget) && practiceTarget.isValid()) {
            frame.practicePosition = practicePosition(practiceTarget, event.capturedAt());
        }
        windows.forEachPending(window -> {
            if (window.target != null && !isGeometryTarget(window.target)) {
                window.targets.add(AimTargetFeatures.MISSING);
            } else {
                window.append(frame, true);
            }
        });
        frames.add(frame);
    }

    private static AimTargetFeatures captureTarget(AimFrame tick, AimTargetFeatures previous, Entity activeTarget, boolean live) {
        if (activeTarget == null) return AimTargetFeatures.MISSING;
        if (activeTarget instanceof Mob mob) {
            // Mobs have no packet history. Only sample the attack tick and subsequent live ticks.
            if (!live || !PlatformScheduler.isOwned(mob)) return AimTargetFeatures.MISSING;
            var snapshot = new AimPositionHistory.Snapshot(tick.capturedAt, mob.getLocation(), 0, false);
            return AimTargetFeatures.capture(tick.location, tick.sneaking, tick.capturedAt, mob, snapshot, previous);
        }
        var practice = tick.practicePosition;
        var snapshot = practice != null && practice.id().equals(activeTarget.getUniqueId()) ? practice.snapshot() : null;
        return AimTargetFeatures.capture(tick.location, tick.sneaking, tick.capturedAt, activeTarget, snapshot, previous);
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

    boolean isAimTarget(Entity target) {
        return target instanceof Player || inferenceMobs && target instanceof Mob
                || target != null && target.hasMetadata("NPC");
    }

    private boolean isGeometryTarget(Entity entity) {
        if (!PlatformScheduler.isOwned(entity)) return false;
        Player attacker = profile.getPlayer();
        if (entity instanceof Mob mob) {
            return mob.isValid() && !mob.isDead() && !mob.isInsideVehicle()
                    && attacker.getWorld().equals(mob.getWorld())
                    && attacker.getLocation().distanceSquared(mob.getLocation()) <= 6.5D * 6.5D;
        }
        if (!(entity instanceof Player target)) return false;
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
            resetSequence();
            resetPredictionBuffer();
        }
    }

    private void queueInference(NeuralWindow input,
                                List<List<Double>> replayInput, long capturedAt, boolean enforce, List<Long> replayAttackIds, AimEvidence evidence) {
        Player player = profile.getPlayer();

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
                        applyInference(response.modelIdOr(requestedModel), response.probability(), response.threshold(), capturedAt, enforce, replayAttackIds, evidence);
                    } else if (response.preview() != null && response.preview().pending()) {
                        var candidate = response.preview();
                        profile.debug("&7AimML candidate probability=" + candidate.probability()
                                + ", threshold=" + candidate.threshold());
                        applyInference(response.modelIdOr(requestedModel), candidate.probability(), candidate.threshold(), capturedAt, false, replayAttackIds, null);
                    } else {
                        profile.debug("&7AimML: SaaS returned no ready model");
                    }
                }
            }
        });
    }

    private void applyInference(String modelId, double probability, double threshold, long capturedAt,
                                boolean enforce, List<Long> replayAttackIds, AimEvidence evidence) {
        Player player = profile.getPlayer();
        for (long replayAttackId : replayAttackIds) ManualReviewService.capturePrediction(player.getUniqueId(), modelId, probability, threshold, replayAttackId);

        boolean fresh = isFreshInference(capturedAt, System.currentTimeMillis(), INFERENCE_MAX_AGE_MILLIS);
        boolean shouldEnforce = enabled && CheckEvents.isRemoteEnabled() && profile.isOnline() && fresh && enforce;
        boolean flagged = score(modelId, probability, threshold, shouldEnforce);

        String displayProbability = "&" + MessageUtils.probabilityColor(probability).asHexString()
                + Math.round(probability * 100) + "%";
        if (flagged) {
            if (evidence != null) {
                long attackId = replayAttackIds.isEmpty() ? 0 : replayAttackIds.getFirst();
                ManualReviewService.captureFlag(player, attackId, evidence.replay(probability, threshold));
            }
            alert("probability=" + displayProbability, 1);
        }
    }

    // Retain the scored packet window even if the longer combat session closes before inference returns.
    record AimEvidence(UUID playerId, String playerName, UUID targetId, String targetName, long endedAt,
                       String world, List<AimInputFrame> rows, List<List<List<Double>>> samples) {
        ManualReplay replay(double probability, double threshold) {
            var frames = new ArrayList<ManualReplay.Frame>(rows.size());
            var actions = new ArrayList<ManualReplay.Action>();
            long offset = 0;
            for (var row : rows) {
                if (!frames.isEmpty()) offset += row.deltaMillis();
                var target = row.target().location();
                frames.add(new ManualReplay.Frame(offset, snapshot(row.actor(), row.sneaking()),
                        target == null ? null : snapshot(target, false)));
                if (row.attack()) actions.add(new ManualReplay.Action(offset, ManualReplay.ActionType.ATTACK,
                        ManualReplay.ActionOutcome.UNCONFIRMED, target == null ? null : targetId));
            }
            return new ManualReplay(ManualReplay.CURRENT_SCHEMA_VERSION, UUID.randomUUID(), playerId, playerName,
                    targetId, targetName, endedAt - offset, endedAt, world, frames, actions, samples,
                    new ManualReplay.Prediction(1, probability, probability, threshold));
        }

        private static ManualReplay.Snapshot snapshot(Location loc, boolean sneaking) {
            return new ManualReplay.Snapshot(loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch(),
                    false, false, sneaking);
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
        private boolean mobAttack;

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

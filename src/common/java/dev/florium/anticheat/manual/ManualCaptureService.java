package dev.florium.anticheat.manual;

import dev.florium.anticheat.api.neural.PassiveProfile;
import dev.florium.anticheat.config.ConfigCache;
import dev.florium.anticheat.neural.PassiveProfileArchive;
import dev.florium.anticheat.platform.PlatformScheduler.Task;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * Records replay data on the game server. Nothing in this class talks to SaaS:
 * completed sessions are handed to a local repository sink.
 */
public final class ManualCaptureService {

    private static final int SCHEMA_VERSION =
            ManualReplay.CURRENT_SCHEMA_VERSION;
    private static final long TICK_MILLIS = 50L;
    private static final int MAX_QUEUED_EVENTS = 8_192;
    private static final long REPORT_SCORE_GRACE_MILLIS = 1_500L;

    private final JavaPlugin plugin;
    private final Consumer<ManualReplay> completedReplaySink;
    private final IntSupplier pendingCount;
    private final ConcurrentLinkedQueue<CaptureEvent> events =
            new ConcurrentLinkedQueue<>();
    private final AtomicInteger queuedEventCount = new AtomicInteger();
    private final AtomicBoolean queueOverflowLogged = new AtomicBoolean();
    private final Map<UUID, Deque<TimedSnapshot>> preRoll = new HashMap<>();
    private final Map<UUID, ActiveCapture> active = new HashMap<>();
    private final Map<UUID, ActiveCapture> passive = new HashMap<>();
    private final Map<Long, ActiveCapture> reportByAttack = new HashMap<>();
    private final List<ActiveCapture> closingReports = new ArrayList<>();
    private final java.util.concurrent.atomic.AtomicLong attackSequence = new java.util.concurrent.atomic.AtomicLong();
    private final Map<UUID, PlayerSnapshot> latest = new HashMap<>();
    private record PracticeTarget(Entity entity, long lastAttack) {}
    private final Map<UUID, PracticeTarget> practiceTargets = new ConcurrentHashMap<>();
    private final Map<UUID, EquipmentSnapshotCache> equipmentCaches = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<PlayerSnapshot> snapshotUpdates =
            new ConcurrentLinkedQueue<>();

    private final boolean enabled;
    private final long preRollMillis;
    private final long idleTimeoutMillis;
    private final long maxDurationMillis;
    private final int minAttacks;
    private final int maxFrames;
    private final int maxSamples;
    private final int maxPending;
    private final int preRollFrameLimit;

    private Task tickTask;
    private volatile boolean accepting;
    private boolean quotaWarningLogged;

    public ManualCaptureService(
            JavaPlugin plugin,
            Consumer<ManualReplay> completedReplaySink,
            IntSupplier pendingCount
    ) {
        this.plugin = plugin;
        this.completedReplaySink = completedReplaySink;
        this.pendingCount = pendingCount;
        enabled = plugin.getConfig().getBoolean("manual.enabled", true);
        preRollMillis = boundedLong(
                plugin.getConfig().getLong("manual.pre-roll-ms", 2_000L),
                0L,
                10_000L
        );
        idleTimeoutMillis = boundedLong(
                plugin.getConfig().getLong("manual.idle-timeout-ms", 5_000L),
                1_000L,
                30_000L
        );
        maxDurationMillis = boundedLong(
                plugin.getConfig().getLong("manual.max-duration-ms", 30_000L),
                5_000L,
                120_000L
        );
        minAttacks = boundedInt(
                plugin.getConfig().getInt("manual.min-attacks", 2),
                1,
                100
        );
        maxFrames = boundedInt(
                plugin.getConfig().getInt("manual.max-frames", 600),
                100,
                2_400
        );
        maxSamples = boundedInt(
                plugin.getConfig().getInt("manual.max-samples", 64),
                1,
                ManualReplayRepository.MAX_SAMPLES
        );
        maxPending = boundedInt(
                plugin.getConfig().getInt("manual.max-pending", 500),
                1,
                100_000
        );
        preRollFrameLimit = Math.max(
                2,
                (int) Math.ceil(preRollMillis / (double) TICK_MILLIS) + 2
        );
    }

    public void start() {
        if (!enabled || accepting) {
            return;
        }
        accepting = true;
        tickTask = PlatformScheduler.repeatGlobal(
                plugin,
                this::tick,
                1L,
                1L
        );
    }

    public boolean isAccepting() {
        return accepting;
    }

    public long recordAttack(PlayerProfile attacker, Entity target) {
        if (!accepting || attacker == null || target == null) {
            return 0;
        }
        Player actor = attacker.getPlayer();
        if (actor == null || actor.getUniqueId().equals(target.getUniqueId())) {
            return 0;
        }
        long now = System.currentTimeMillis();
        if (ConfigCache.TEST && (target.hasMetadata("NPC") || target instanceof Player p && !p.isOnline())) {
            PracticeTarget previous = practiceTargets.put(target.getUniqueId(), new PracticeTarget(target, now));
            if (previous == null || previous.entity() != target) captureFrame(target, now, true);
        } else if (!(target instanceof Player)) {
            return 0;
        }
        long attackId = attackSequence.incrementAndGet();
        queue(new CaptureEvent(
                EventType.ATTACK,
                actor.getUniqueId(),
                safeName(actor.getName()),
                target.getUniqueId(),
                safeName(target.getName()),
                now,
                null,
                Double.NaN,
                Double.NaN,
                null, attackId
        ));
        return attackId;
    }

    public void recordSwing(Player player) {
        if (!accepting || player == null) {
            return;
        }
        queue(CaptureEvent.simple(
                EventType.SWING,
                player.getUniqueId(),
                safeName(player.getName())
        ));
    }

    public void recordHit(Player attacker, Entity target, boolean critical) {
        if (!accepting || attacker == null || target == null) {
            return;
        }
        if (!(target instanceof Player) && !practiceTargets.containsKey(target.getUniqueId())) return;
        queue(new CaptureEvent(
                EventType.HIT,
                attacker.getUniqueId(),
                safeName(attacker.getName()),
                target.getUniqueId(),
                safeName(target.getName()),
                System.currentTimeMillis(),
                null,
                Double.NaN,
                Double.NaN,
                null,
                0L,
                critical
        ));
    }

    public void addModelSample(
            UUID playerId,
            List<List<Double>> sample, long attackId
    ) {
        if (!accepting || playerId == null) return;
        List<List<Double>> copy = copyAndValidateSample(sample);
        if (copy == null) {
            return;
        }
        queue(new CaptureEvent(
                EventType.MODEL_SAMPLE,
                playerId,
                "",
                null,
                "",
                System.currentTimeMillis(),
                copy,
                Double.NaN,
                Double.NaN,
                null, attackId
        ));
    }

    public void recordPrediction(
            UUID playerId,
            String modelId,
            double probability,
            double threshold, long attackId
    ) {
        if (!accepting
                || playerId == null
                || !Double.isFinite(probability)
                || !Double.isFinite(threshold)) {
            return;
        }
        queue(new CaptureEvent(
                EventType.PREDICTION,
                playerId,
                "",
                null,
                "",
                System.currentTimeMillis(),
                null,
                Math.clamp(probability, 0.0D, 1.0D),
                Math.clamp(threshold, 0.0D, 1.0D),
                null, attackId, false, modelId
        ));
    }

    /** Saves one distinct replay only when AimML emits an actual flag. */
    public void recordFlag(Player player, double probability, double threshold) {
        if (!accepting
                || player == null
                || !Double.isFinite(probability)
                || !Double.isFinite(threshold)) {
            return;
        }
        PlatformScheduler.runEntity(plugin, player, () -> {
            if (!player.isOnline()) {
                return;
            }
            queue(new CaptureEvent(
                    EventType.FLAG,
                    player.getUniqueId(),
                    safeName(player.getName()),
                    null,
                    "",
                    System.currentTimeMillis(),
                    null,
                    Math.clamp(probability, 0.0D, 1.0D),
                    Math.clamp(threshold, 0.0D, 1.0D),
                    inventory(player)
            ));
        });
    }

    /**
     * Finalizes every session in which this player participates and clears the
     * positional pre-roll. Safe to call for quit, teleport, death or world
     * changes.
     */
    public void boundary(UUID playerId) {
        if (!accepting || playerId == null) {
            return;
        }
        queue(new CaptureEvent(
                EventType.BOUNDARY,
                playerId,
                "",
                null,
                "",
                System.currentTimeMillis(),
                null,
                Double.NaN,
                Double.NaN,
                null
        ));
    }

    public void shutdown() {
        accepting = false;
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        drainSnapshotUpdates();
        drainEvents();
        long now = System.currentTimeMillis();
        List<ActiveCapture> captures = new ArrayList<>(active.values());
        active.clear();
        for (ActiveCapture capture : captures) {
            complete(capture, now);
        }
        passive.values().forEach(this::completeReport);
        closingReports.forEach(this::completeReport);
        passive.clear();
        closingReports.clear();
        preRoll.clear();
        latest.clear();
        practiceTargets.clear();
        equipmentCaches.clear();
        snapshotUpdates.clear();
        events.clear();
        queuedEventCount.set(0);
        queueOverflowLogged.set(false);
    }

    private void tick() {
        if (!accepting) {
            return;
        }
        long now = System.currentTimeMillis();
        capturePreRoll(now);
        drainSnapshotUpdates();
        drainEvents();

        tickCaptures(active, now, false);
        tickCaptures(passive, now, true);
        closingReports.removeIf(capture -> {
            if (now - capture.lastAttackAt < REPORT_SCORE_GRACE_MILLIS) return false;
            completeReport(capture);
            return true;
        });
    }

    private void tickCaptures(Map<UUID, ActiveCapture> captures, long now, boolean report) {
        var iterator = captures.values().iterator();
        List<ActiveCapture> completed = new ArrayList<>();
        while (iterator.hasNext()) {
            ActiveCapture capture = iterator.next();
            PlayerSnapshot actor = latest.get(capture.playerId);
            PlayerSnapshot target = latest.get(capture.targetId);
            boolean timedOut = now - capture.lastCombatAt >= idleTimeoutMillis;
            boolean durationReached =
                    now - capture.capturedAt >= maxDurationMillis;
            boolean invalidParticipants = actor == null
                    || target == null
                    || now - actor.at > 250L
                    || now - target.at > 250L
                    || !actor.worldId.equals(target.worldId)
                    || !actor.worldName.equals(capture.worldName);
            boolean reportComplete = report && capture.attackCount >= PassiveProfile.ATTACKS_PER_REPORT
                    && now - capture.lastAttackAt >= REPORT_SCORE_GRACE_MILLIS;
            if (timedOut || durationReached || invalidParticipants || reportComplete) {
                iterator.remove();
                completed.add(capture);
                continue;
            }
            if (capture.frames.size() < maxFrames) {
                appendLiveFrame(capture, actor, target, now);
            } else {
                iterator.remove();
                completed.add(capture);
            }
        }
        for (ActiveCapture capture : completed) {
            if (report) closingReports.add(capture);
            else complete(capture, now);
        }
    }

    private void capturePreRoll(long now) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!practiceTargets.containsKey(player.getUniqueId())) captureFrame(player, now, false);
        }
        practiceTargets.forEach((id, target) -> {
            if (!ConfigCache.TEST || now - target.lastAttack() > idleTimeoutMillis + 250L) {
                if (practiceTargets.remove(id, target)) handleBoundary(id, now);
            } else captureFrame(target.entity(), now, true);
        });
    }

    private void captureFrame(Entity entity, long now, boolean practice) {
        Runnable update = () -> {
            if (!accepting) return;
            if (practice) {
                PracticeTarget tracked = practiceTargets.get(entity.getUniqueId());
                if (tracked == null || tracked.entity() != entity || !entity.isValid()) return;
            } else if (!(entity instanceof Player player) || !player.isOnline()) return;
            Location location = entity.getLocation();
            World world = location.getWorld();
            if (world == null) return;
            var frame = entity instanceof Player player ? snapshot(player, location)
                    : new ManualReplay.Snapshot(finite(location.getX()), finite(location.getY()), finite(location.getZ()),
                    finite(location.getYaw()), finite(location.getPitch()), entity.isOnGround(), false, false);
            snapshotUpdates.add(new PlayerSnapshot(entity.getUniqueId(), now, world.getUID(), world.getName(), frame));
        };
        if (PlatformScheduler.isOwned(entity)) {
            try {
                update.run();
            } catch (RuntimeException failure) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE, "Manual replay snapshot failed", failure);
            }
        } else PlatformScheduler.runEntity(plugin, entity, update);
    }

    private void drainSnapshotUpdates() {
        PlayerSnapshot update;
        while ((update = snapshotUpdates.poll()) != null) {
            PlayerSnapshot previous = latest.get(update.playerId);
            if (previous != null && previous.at >= update.at) continue;
            latest.put(update.playerId, update);
            Deque<TimedSnapshot> snapshots = preRoll.computeIfAbsent(
                    update.playerId, ignored -> new ArrayDeque<>());
            snapshots.addLast(new TimedSnapshot(
                    update.at, update.worldId, update.snapshot));
            while (snapshots.size() > preRollFrameLimit) {
                snapshots.removeFirst();
            }
        }
    }

    private void drainEvents() {
        CaptureEvent event;
        while ((event = events.poll()) != null) {
            queuedEventCount.updateAndGet(value -> Math.max(0, value - 1));
            switch (event.type) {
                case ATTACK -> handleAttack(event);
                case SWING -> {
                    handleSwing(active.get(event.playerId), event);
                    handleSwing(passive.get(event.playerId), event);
                }
                case HIT -> {
                    handleHit(active.get(event.playerId), event);
                    handleHit(passive.get(event.playerId), event);
                }
                case MODEL_SAMPLE -> handleModelSample(event);
                case PREDICTION -> handlePrediction(event);
                case FLAG -> handleFlag(event);
                case BOUNDARY -> handleBoundary(event.playerId, event.at);
            }
        }
        if (queuedEventCount.get() < MAX_QUEUED_EVENTS / 2) {
            queueOverflowLogged.set(false);
        }
    }

    private void handleAttack(CaptureEvent event) {
        if (!latest.containsKey(event.targetId) && practiceTargets.containsKey(event.targetId)) drainSnapshotUpdates();
        PlayerSnapshot actor = latest.get(event.playerId);
        PlayerSnapshot target = latest.get(event.targetId);
        if (actor == null
                || target == null
                || !actor.worldId.equals(target.worldId)) {
            return;
        }
        ActiveCapture report = passive.get(event.playerId);
        if (report != null && (!report.targetId.equals(event.targetId)
                || report.attackCount >= PassiveProfile.ATTACKS_PER_REPORT
                || report.actions.size() >= ManualReplayRepository.MAX_ACTIONS - 2)) {
            closingReports.add(report);
            report = null;
        }
        if (report == null) {
            report = beginCapture(actor, target, event);
            passive.put(event.playerId, report);
        }
        appendAttack(report, event);
        report.attackIds.add(event.attackId);
        reportByAttack.put(event.attackId, report);

        ActiveCapture capture = active.get(event.playerId);
        if (capture != null && !capture.targetId.equals(event.targetId)) {
            active.remove(event.playerId);
            complete(capture, event.at);
            capture = null;
        }
        if (capture != null
                && capture.actions.size()
                >= ManualReplayRepository.MAX_ACTIONS - 2) {
            active.remove(event.playerId);
            complete(capture, event.at);
            capture = null;
        }
        if (capture == null) {
            if (pendingCount.getAsInt() >= maxPending) {
                if (!quotaWarningLogged) {
                    quotaWarningLogged = true;
                    plugin.getLogger().warning(
                            "Manual replay capture paused: pending quota of "
                                    + maxPending + " sessions is full");
                }
                return;
            }
            quotaWarningLogged = false;
            capture = beginCapture(actor, target, event);
            active.put(event.playerId, capture);
        }

        appendAttack(capture, event);
    }

    private static void appendAttack(ActiveCapture capture, CaptureEvent event) {
        capture.lastCombatAt = event.at;
        capture.lastAttackAt = event.at;
        capture.actions.add(new ManualReplay.Action(
                offset(capture, event.at),
                ManualReplay.ActionType.ATTACK,
                ManualReplay.ActionOutcome.UNCONFIRMED,
                event.targetId
        ));
        capture.attackCount++;
    }

    private ActiveCapture beginCapture(
            PlayerSnapshot actor,
            PlayerSnapshot target,
            CaptureEvent event
    ) {
        Deque<TimedSnapshot> actorHistory = preRoll.get(event.playerId);
        long earliest = event.at;
        if (actorHistory != null && !actorHistory.isEmpty()) {
            earliest = Math.max(
                    event.at - preRollMillis,
                    actorHistory.getFirst().at
            );
        }
        ActiveCapture capture = new ActiveCapture(
                UUID.randomUUID(),
                event.playerId,
                event.playerName,
                event.targetId,
                event.targetName,
                earliest,
                event.at,
                actor.worldName
        );
        seedPreRoll(
                capture,
                actor.worldId,
                event.at
        );
        appendLiveFrame(capture, actor, target, event.at);
        return capture;
    }

    private void seedPreRoll(
            ActiveCapture capture,
            UUID worldId,
            long attackAt
    ) {
        Deque<TimedSnapshot> actorHistory = preRoll.get(capture.playerId);
        Deque<TimedSnapshot> targetHistory = preRoll.get(capture.targetId);
        if (actorHistory == null || targetHistory == null) {
            return;
        }
        for (TimedSnapshot actor : actorHistory) {
            if (actor.at < capture.capturedAt
                    || actor.at > attackAt
                    || !actor.worldId.equals(worldId)) {
                continue;
            }
            TimedSnapshot target = nearestSnapshot(
                    targetHistory,
                    actor.at,
                    worldId
            );
            if (target == null) {
                continue;
            }
            appendOrderedFrame(
                    capture.frames,
                    offset(capture, actor.at),
                    actor.snapshot,
                    target.snapshot
            );
        }
    }

    private static TimedSnapshot nearestSnapshot(
            Deque<TimedSnapshot> candidates,
            long at,
            UUID worldId
    ) {
        TimedSnapshot nearest = null;
        long distance = Long.MAX_VALUE;
        for (TimedSnapshot candidate : candidates) {
            if (!candidate.worldId.equals(worldId)) {
                continue;
            }
            long candidateDistance = Math.abs(candidate.at - at);
            if (candidateDistance < distance) {
                distance = candidateDistance;
                nearest = candidate;
            }
        }
        return nearest;
    }

    private void appendLiveFrame(
            ActiveCapture capture,
            PlayerSnapshot actor,
            PlayerSnapshot target,
            long now
    ) {
        appendOrderedFrame(
                capture.frames,
                offset(capture, now),
                actor.snapshot,
                target.snapshot
        );
    }

    /**
     * Wall-clock timestamps from queued packet events can be a few
     * milliseconds older than the server tick that drains them. Clamp that
     * edge instead of ever emitting a backwards replay timeline.
     */
    static void appendOrderedFrame(
            List<ManualReplay.Frame> frames,
            long requestedOffset,
            ManualReplay.Snapshot actor,
            ManualReplay.Snapshot target
    ) {
        long normalizedOffset = Math.max(0L, requestedOffset);
        if (!frames.isEmpty()) {
            normalizedOffset = Math.max(
                    normalizedOffset,
                    frames.getLast().offsetMillis()
            );
        }
        frames.add(new ManualReplay.Frame(
                normalizedOffset,
                actor,
                target
        ));
    }

    private void handleSwing(ActiveCapture capture, CaptureEvent event) {
        if (capture == null
                || capture.actions.size()
                >= ManualReplayRepository.MAX_ACTIONS) {
            return;
        }
        capture.actions.add(new ManualReplay.Action(
                offset(capture, event.at),
                ManualReplay.ActionType.SWING,
                ManualReplay.ActionOutcome.NONE,
                capture.targetId
        ));
    }

    private void handleHit(ActiveCapture capture, CaptureEvent event) {
        if (capture == null || !capture.targetId.equals(event.targetId)) {
            return;
        }
        capture.lastCombatAt = event.at;
        if (capture.actions.size()
                >= ManualReplayRepository.MAX_ACTIONS) {
            return;
        }
        for (int index = capture.actions.size() - 1; index >= 0; index--) {
            ManualReplay.Action action = capture.actions.get(index);
            if (action.type() != ManualReplay.ActionType.ATTACK
                    || action.outcome()
                    != ManualReplay.ActionOutcome.UNCONFIRMED
                    || !capture.targetId.equals(action.targetId())) {
                continue;
            }
            long age = offset(capture, event.at) - action.offsetMillis();
            if (age < 0L || age > 750L) {
                break;
            }
            capture.actions.set(index, new ManualReplay.Action(
                    action.offsetMillis(),
                    action.type(),
                    ManualReplay.ActionOutcome.HIT,
                    action.targetId()
            ));
            break;
        }
        capture.actions.add(new ManualReplay.Action(
                offset(capture, event.at),
                ManualReplay.ActionType.HIT,
                ManualReplay.ActionOutcome.HIT,
                event.targetId,
                event.critical
        ));
    }

    private void queue(CaptureEvent event) {
        int queued = queuedEventCount.incrementAndGet();
        if (queued > MAX_QUEUED_EVENTS) {
            queuedEventCount.decrementAndGet();
            if (queueOverflowLogged.compareAndSet(false, true)) {
                plugin.getLogger().warning(
                        "Manual replay event queue is full; "
                                + "excess capture events are being dropped");
            }
            return;
        }
        events.add(event);
    }

    private void handleModelSample(CaptureEvent event) {
        ActiveCapture report = reportByAttack.get(event.attackId);
        if (report != null && event.sample != null && report.samples.size() < maxSamples) {
            report.samples.add(event.sample);
        }
        ActiveCapture capture = active.get(event.playerId);
        if (capture == null
                || event.sample == null
                || capture.samples.size() >= maxSamples) {
            return;
        }
        capture.samples.add(event.sample);
    }

    private void handlePrediction(CaptureEvent event) {
        ActiveCapture report = reportByAttack.get(event.attackId);
        if (report != null && report.scores.putIfAbsent(event.attackId,
                new ModelScore(event.modelId, event.probability)) == null) {
            addPrediction(report, event);
        }
        ActiveCapture capture = active.get(event.playerId);
        if (capture == null) {
            return;
        }
        addPrediction(capture, event);
    }

    private static void addPrediction(ActiveCapture capture, CaptureEvent event) {
        capture.predictionCount++;
        capture.predictionSum += event.probability;
        capture.predictionMaximum = Math.max(
                capture.predictionMaximum,
                event.probability
        );
        capture.predictionThreshold = event.threshold;
    }

    private void handleFlag(CaptureEvent event) {
        ActiveCapture capture = active.remove(event.playerId);
        if (capture == null) {
            return;
        }
        capture.flagged = true;
        capture.actorInventory = event.inventory == null
                ? ManualReplay.InventorySnapshot.empty() : event.inventory;
        // Ensure the probability shown to the moderator is the score which
        // caused this exact flag, rather than an average of unrelated attacks.
        capture.predictionCount = 1;
        capture.predictionSum = event.probability;
        capture.predictionMaximum = event.probability;
        capture.predictionThreshold = event.threshold;
        complete(capture, event.at);
    }

    private void handleBoundary(UUID playerId, long now) {
        preRoll.remove(playerId);
        latest.remove(playerId);
        equipmentCaches.remove(playerId);
        passive.values().removeIf(capture -> {
            if (!capture.playerId.equals(playerId) && !capture.targetId.equals(playerId)) return false;
            closingReports.add(capture);
            return true;
        });
        List<ActiveCapture> completed = new ArrayList<>();
        Iterator<Map.Entry<UUID, ActiveCapture>> iterator =
                active.entrySet().iterator();
        while (iterator.hasNext()) {
            ActiveCapture capture = iterator.next().getValue();
            if (!capture.playerId.equals(playerId)
                    && !capture.targetId.equals(playerId)) {
                continue;
            }
            iterator.remove();
            completed.add(capture);
        }
        for (ActiveCapture capture : completed) {
            complete(capture, now);
        }
    }

    private void complete(ActiveCapture capture, long endedAt) {
        if (!capture.flagged
                || capture.attackCount < minAttacks
                || capture.frames.size() < 2) {
            return;
        }
        // Replays are eligible for dataset review only when the packet-level
        // AimML pipeline supplied a sample matching the current Aim schema. Reconstructing samples
        // from 20 Hz Bukkit snapshots changes target-error, timing and Input
        // semantics and silently mixes two incompatible distributions.
        List<List<List<Double>>> samples =
                List.copyOf(capture.samples);
        if (samples.isEmpty()) {
            return;
        }
        completedReplaySink.accept(buildReplay(capture, endedAt, samples));
    }

    private void completeReport(ActiveCapture capture) {
        capture.attackIds.forEach(reportByAttack::remove);
        if (capture.frames.size() < 2) return;
        // Keep the selected dataset window separate from the playback payload.
        var sample = capture.samples.isEmpty() ? List.<List<Double>>of() : capture.samples.getFirst();
        var scores = capture.attackIds.stream().map(capture.scores::get)
                .filter(java.util.Objects::nonNull).toList();
        long endedAt = capture.capturedAt + Math.max(capture.frames.getLast().offsetMillis(),
                capture.actions.getLast().offsetMillis());
        PassiveProfileArchive.captureReport(buildReplay(capture, endedAt, List.of()), capture.attackCount,
                scores.stream().map(ModelScore::probability).toList(), scores.stream().map(ModelScore::modelId).toList(), sample);
    }

    private ManualReplay buildReplay(ActiveCapture capture, long endedAt, List<List<List<Double>>> samples) {
        double averageProbability = capture.predictionCount == 0
                ? 0.0D
                : Math.clamp(
                        capture.predictionSum / capture.predictionCount,
                        0.0D,
                        1.0D
                );
        ManualReplay.Prediction prediction = new ManualReplay.Prediction(
                capture.predictionCount,
                averageProbability,
                Math.max(capture.predictionMaximum, averageProbability),
                capture.predictionThreshold
        );
        return new ManualReplay(
                SCHEMA_VERSION,
                capture.replayId,
                capture.playerId,
                capture.playerName,
                capture.targetId,
                capture.targetName,
                capture.capturedAt,
                Math.max(capture.capturedAt, endedAt),
                capture.worldName,
                List.copyOf(capture.frames),
                finalizeAttackOutcomes(capture.actions),
                samples,
                prediction,
                capture.actorInventory
        );
    }

    static List<ManualReplay.Action> finalizeAttackOutcomes(
            List<ManualReplay.Action> actions
    ) {
        List<ManualReplay.Action> ordered =
                new ArrayList<>(actions);
        ordered.sort(Comparator.comparingLong(
                ManualReplay.Action::offsetMillis));
        List<ManualReplay.Action> result =
                new ArrayList<>(ordered.size());
        for (ManualReplay.Action action : ordered) {
            if (action.type() == ManualReplay.ActionType.ATTACK
                    && action.outcome()
                    == ManualReplay.ActionOutcome.UNCONFIRMED) {
                result.add(new ManualReplay.Action(
                        action.offsetMillis(),
                        action.type(),
                        ManualReplay.ActionOutcome.MISS,
                        action.targetId()
                ));
            } else {
                result.add(action);
            }
        }
        return List.copyOf(result);
    }

    private static List<List<Double>> copyAndValidateSample(
            List<List<Double>> sample
    ) {
        try {
            dev.florium.anticheat.api.neural.NeuralSchemas.AIM.validate(sample);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        return sample.stream().map(List::copyOf).toList();
    }

    private ManualReplay.Snapshot snapshot(
            Player player,
            Location location
    ) {
        return new ManualReplay.Snapshot(
                finite(location.getX()),
                finite(location.getY()),
                finite(location.getZ()),
                finite(location.getYaw()),
                finite(location.getPitch()),
                player.isOnGround(),
                player.isSprinting(),
                player.isSneaking(),
                player.isGliding(),
                player.isFlying(),
                player.isSwimming(),
                player.getInventory().getHeldItemSlot(),
                equipment(player)
        );
    }

    private ManualReplay.EquipmentSnapshot equipment(Player player) {
        var inventory = player.getInventory();
        return equipmentCaches.computeIfAbsent(player.getUniqueId(), ignored -> new EquipmentSnapshotCache())
                .snapshot(new ItemStack[]{inventory.getItemInMainHand(), inventory.getItemInOffHand(),
                        inventory.getHelmet(), inventory.getChestplate(), inventory.getLeggings(), inventory.getBoots()});
    }

    private static ManualReplay.InventorySnapshot inventory(Player player) {
        List<ManualReplay.InventoryItem> items = new ArrayList<>();
        ItemStack[] contents = player.getInventory().getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            String encoded = encode(contents[slot]);
            if (!encoded.isEmpty()) {
                items.add(new ManualReplay.InventoryItem(slot, encoded));
            }
        }
        return new ManualReplay.InventorySnapshot(
                items, player.getInventory().getHeldItemSlot());
    }

    private static String encode(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return "";
        }
        return Base64.getEncoder().encodeToString(item.serializeAsBytes());
    }

    private static double finite(double value) {
        return Double.isFinite(value) ? value : 0.0D;
    }

    private static float finite(float value) {
        return Float.isFinite(value) ? value : 0.0F;
    }

    private static long offset(ActiveCapture capture, long at) {
        return Math.max(0L, at - capture.capturedAt);
    }

    private static String safeName(String name) {
        if (name == null || name.isBlank()) {
            return "unknown";
        }
        return name.substring(0, Math.min(32, name.length()));
    }

    private static int boundedInt(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static long boundedLong(
            long value,
            long minimum,
            long maximum
    ) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private enum EventType {
        ATTACK,
        SWING,
        HIT,
        MODEL_SAMPLE,
        PREDICTION,
        FLAG,
        BOUNDARY
    }

    private record CaptureEvent(
            EventType type,
            UUID playerId,
            String playerName,
            UUID targetId,
            String targetName,
            long at,
            List<List<Double>> sample,
            double probability,
            double threshold,
            ManualReplay.InventorySnapshot inventory,
            long attackId,
            boolean critical,
            String modelId
    ) {
        private CaptureEvent(EventType type, UUID playerId, String playerName, UUID targetId, String targetName,
                             long at, List<List<Double>> sample, double probability, double threshold,
                             ManualReplay.InventorySnapshot inventory, long attackId, boolean critical) {
            this(type, playerId, playerName, targetId, targetName, at, sample, probability, threshold,
                    inventory, attackId, critical, null);
        }

        private CaptureEvent(EventType type, UUID playerId, String playerName, UUID targetId, String targetName,
                             long at, List<List<Double>> sample, double probability, double threshold,
                             ManualReplay.InventorySnapshot inventory, long attackId) {
            this(type, playerId, playerName, targetId, targetName, at, sample, probability, threshold,
                    inventory, attackId, false);
        }

        private CaptureEvent(EventType type, UUID playerId, String playerName, UUID targetId, String targetName,
                             long at, List<List<Double>> sample, double probability, double threshold,
                             ManualReplay.InventorySnapshot inventory) {
            this(type, playerId, playerName, targetId, targetName, at, sample, probability, threshold, inventory, 0);
        }

        private static CaptureEvent simple(
                EventType type,
                UUID playerId,
                String playerName
        ) {
            return new CaptureEvent(
                    type,
                    playerId,
                    playerName,
                    null,
                    "",
                    System.currentTimeMillis(),
                    null,
                    Double.NaN,
                    Double.NaN,
                    null
            );
        }
    }

    private record TimedSnapshot(
            long at,
            UUID worldId,
            ManualReplay.Snapshot snapshot
    ) {
    }

    private record PlayerSnapshot(
            UUID playerId,
            long at,
            UUID worldId,
            String worldName,
            ManualReplay.Snapshot snapshot
    ) {
    }

    private record ModelScore(String modelId, double probability) { }

    private static final class ActiveCapture {
        private final UUID replayId;
        private final UUID playerId;
        private final String playerName;
        private final UUID targetId;
        private final String targetName;
        private final long capturedAt;
        private final String worldName;
        private final List<ManualReplay.Frame> frames = new ArrayList<>();
        private final List<ManualReplay.Action> actions = new ArrayList<>();
        private final List<List<List<Double>>> samples = new ArrayList<>();
        private final List<Long> attackIds = new ArrayList<>();
        private final Map<Long, ModelScore> scores = new HashMap<>();
        private long lastCombatAt;
        private long lastAttackAt;
        private int attackCount;
        private int predictionCount;
        private double predictionSum;
        private double predictionMaximum;
        private double predictionThreshold = 0.5D;
        private boolean flagged;
        private ManualReplay.InventorySnapshot actorInventory =
                ManualReplay.InventorySnapshot.empty();

        private ActiveCapture(
                UUID replayId,
                UUID playerId,
                String playerName,
                UUID targetId,
                String targetName,
                long capturedAt,
                long lastCombatAt,
                String worldName
        ) {
            this.replayId = replayId;
            this.playerId = playerId;
            this.playerName = playerName;
            this.targetId = targetId;
            this.targetName = targetName;
            this.capturedAt = capturedAt;
            this.lastCombatAt = lastCombatAt;
            this.worldName = worldName;
        }
    }
}

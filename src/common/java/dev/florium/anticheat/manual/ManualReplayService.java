package dev.florium.anticheat.manual;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.compat.common.ServerCompatibility;
import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.network.packets.ActionBarPackets;
import dev.florium.anticheat.platform.PlatformScheduler.Task;
import dev.florium.anticheat.platform.PlatformScheduler;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Plays recorded sessions using private packet entities on every server version.
 * Playback must not depend on world spawning rules or server entity lifecycles.
 */
public final class ManualReplayService {

    private static final double ANCHOR_DISTANCE = 3.0D;
    private static final long FINISH_GRACE_MILLIS = 600L;
    private static final int HURT_TICKS = 10;
    private static final long TICK_MILLIS = 50L;
    private static final long DUPLICATE_SWING_WINDOW_MILLIS = 30L;
    private static final Map<UUID, ReplaySession> ACTIVE =
            new ConcurrentHashMap<>();
    private ManualReplayService() {
    }

    /**
     * Starts a replay for the viewer, replacing any replay they are already
     * watching. The callback is invoked after natural completion, or when
     * {@link #stop(UUID, boolean)} is called with {@code invokeFinished=true}.
     */
    public static void start(
            Player viewer,
            ManualReplay replay,
            Runnable onFinished,
            Runnable onFailure
    ) {
        Objects.requireNonNull(viewer, "viewer");
        Objects.requireNonNull(replay, "replay");
        Objects.requireNonNull(onFinished, "onFinished");
        Objects.requireNonNull(onFailure, "onFailure");

        JavaPlugin plugin = requirePlugin();
        PlatformScheduler.runEntity(
                plugin, viewer,
                () -> startSync(plugin, viewer, replay, onFinished, onFailure));
    }

    /**
     * Stops the viewer's active replay, if one exists.
     */
    public static void stop(UUID viewerId, boolean invokeFinished) {
        Objects.requireNonNull(viewerId, "viewerId");
        JavaPlugin plugin = FloriumAC.getInstance();
        if (plugin == null) {
            return;
        }
        ReplaySession session = ACTIVE.get(viewerId);
        if (session != null) {
            PlatformScheduler.runEntity(
                    plugin, session.viewer,
                    () -> session.close(invokeFinished), () -> session.close(false));
        }
    }

    /**
     * Stops every replay without invoking navigation callbacks. Intended for
     * plugin shutdown.
     */
    public static void stopAll() {
        JavaPlugin plugin = FloriumAC.getInstance();
        if (plugin == null) {
            return;
        }
        for (ReplaySession session : List.copyOf(ACTIVE.values())) {
            if (PlatformScheduler.isOwned(session.viewer)) {
                session.close(false);
            } else {
                PlatformScheduler.runEntity(
                        plugin, session.viewer, () -> session.close(false), () -> session.close(false));
            }
        }
    }

    private static void startSync(
            JavaPlugin plugin,
            Player viewer,
            ManualReplay replay,
            Runnable onFinished,
            Runnable onFailure
    ) {
        if (!viewer.isOnline()) {
            invokeFinished(plugin, onFailure);
            return;
        }

        ReplaySession previous = ACTIVE.get(viewer.getUniqueId());
        if (previous != null) {
            previous.close(false);
        }

        List<ManualReplay.Frame> frames = sortedFrames(replay.frames());
        if (frames.isEmpty() || frames.getFirst().actor() == null) {
            plugin.getLogger().warning(
                    "Cannot start manual replay " + replay.replayId()
                            + ": it has no actor frames.");
            invokeFinished(plugin, onFailure);
            return;
        }

        boolean blockTarget = "xray".equals(replay.detector()) || "anchor".equals(replay.detector());
        SceneTransform transform = SceneTransform.create(viewer, frames.getFirst().actor(), blockTarget);
        ManualReplay.Snapshot firstTarget = blockTarget ? null : firstTarget(frames);
        ReplayEntity actor = null;
        ReplayEntity target = null;
        ReplaySession session = null;
        try {
            actor = spawnReplayEntity(
                    plugin,
                    viewer,
                    transform.location(frames.getFirst().actor()),
                    replay.playerId(),
                    replay.playerName()
            );
            if (firstTarget != null) {
                target = "crystal".equals(replay.detector())
                        ? new ReplayCrystal(viewer, transform.location(firstTarget)) : spawnReplayEntity(
                        plugin,
                        viewer,
                        transform.location(firstTarget),
                        replay.targetId(),
                        replay.targetName()
                );
            }

            session = new ReplaySession(
                    plugin,
                    viewer,
                    replay,
                    frames,
                    sortedActions(replay.actions()),
                    transform,
                    actor,
                    target,
                    onFinished,
                    onFailure
            );
            ACTIVE.put(viewer.getUniqueId(), session);
            session.begin();
        } catch (RuntimeException | LinkageError exception) {
            if (session != null) {
                session.close(false);
            } else {
                remove(viewer, plugin, target);
                remove(viewer, plugin, actor);
            }
            plugin.getLogger().log(
                    Level.WARNING,
                    "Could not start manual replay " + replay.replayId()
                            + " for " + viewer.getName(),
                    exception
            );
            invokeFinished(plugin, onFailure);
        }
    }

    private static ReplayEntity spawnReplayEntity(
            JavaPlugin plugin, Player viewer, Location location, UUID profileId,
            String playerName
    ) {
        // Client-only entities cannot be cancelled by spawn listeners, unloaded
        // with a chunk, or removed by world cleanup plugins.
        return ReplayNpc.spawn(plugin, viewer, location, profileId,
                profileName(displayName(playerName)));
    }

    interface ReplayEntity {
        boolean isValid();
        void apply(Location location, ManualReplay.Snapshot snapshot);
        void setInvisible(boolean invisible);
        void swingMainHand();
        void hurt();
        Location getLocation();
        double getHeight();
        Location getEyeLocation();
        void close();
    }

    private static void remove(Player viewer, JavaPlugin plugin, ReplayEntity entity) {
        if (entity != null) entity.close();
    }

    private static String profileName(String name) {
        String sanitized = name == null
                ? ""
                : name.replaceAll("[^A-Za-z0-9_]", "");
        if (sanitized.isEmpty()) {
            return "Replay";
        }
        return sanitized.substring(0, Math.min(16, sanitized.length()));
    }

    private static String displayName(String name) {
        if (name == null || name.isBlank()) {
            return "unknown";
        }
        String trimmed = name.trim();
        return trimmed.substring(0, Math.min(64, trimmed.length()));
    }

    private static List<ManualReplay.Frame> sortedFrames(
            List<ManualReplay.Frame> source
    ) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        List<ManualReplay.Frame> frames = new ArrayList<>();
        for (ManualReplay.Frame frame : source) {
            if (frame != null) {
                frames.add(frame);
            }
        }
        frames.sort(Comparator.comparingLong(ManualReplay.Frame::offsetMillis));
        return List.copyOf(frames);
    }

    private static List<ManualReplay.Action> sortedActions(
            List<ManualReplay.Action> source
    ) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        List<ManualReplay.Action> actions = new ArrayList<>();
        for (ManualReplay.Action action : source) {
            if (action != null) {
                actions.add(action);
            }
        }
        actions.sort(Comparator.comparingLong(
                ManualReplay.Action::offsetMillis));
        return List.copyOf(actions);
    }

    private static ManualReplay.Snapshot firstTarget(
            List<ManualReplay.Frame> frames
    ) {
        for (ManualReplay.Frame frame : frames) {
            if (frame.target() != null) {
                return frame.target();
            }
        }
        return null;
    }

    private static JavaPlugin requirePlugin() {
        JavaPlugin plugin = FloriumAC.getInstance();
        if (plugin == null || !plugin.isEnabled()) {
            throw new IllegalStateException("Florium is not enabled");
        }
        return plugin;
    }

    private static void invokeFinished(JavaPlugin plugin, Runnable callback) {
        try {
            callback.run();
        } catch (RuntimeException exception) {
            plugin.getLogger().log(
                    Level.WARNING,
                    "Manual replay completion callback failed",
                    exception
            );
        }
    }

    private static long offset(long offsetMillis) {
        return Math.max(0L, offsetMillis);
    }

    private static final class ReplaySession {

        private final JavaPlugin plugin;
        private final Player viewer;
        private final UUID viewerId;
        private final ManualReplay replay;
        private final List<ManualReplay.Frame> frames;
        private final List<ManualReplay.Action> actions;
        private final SceneTransform transform;
        private final ReplayEntity actor;
        private final ReplayEntity target;
        private final ReplayMiningTrail miningTrail;
        private final Runnable onFinished;
        private final Runnable onFailure;
        private final long durationMillis;

        private Task task;
        private long startedAtNanos;
        private long lastSwingOffset = Long.MIN_VALUE;
        private int frameIndex;
        private int actionIndex;
        private boolean closed;
        private String actionStatus = "";
        private long actionStatusUntil;
        private long lastHitOffset = -1L;
        private Component combatStatus = Component.empty();

        private ReplaySession(
                JavaPlugin plugin,
                Player viewer,
                ManualReplay replay,
                List<ManualReplay.Frame> frames,
                List<ManualReplay.Action> actions,
                SceneTransform transform,
                ReplayEntity actor,
                ReplayEntity target,
                Runnable onFinished,
                Runnable onFailure
        ) {
            this.plugin = plugin;
            this.viewer = viewer;
            this.viewerId = viewer.getUniqueId();
            this.replay = replay;
            this.frames = frames;
            this.actions = actions;
            this.transform = transform;
            this.actor = actor;
            this.target = target;
            this.miningTrail = switch (replay.detector()) {
                case "anchor", "xray" -> new ReplayMiningTrail(viewer);
                default -> null;
            };
            this.onFinished = onFinished;
            this.onFailure = onFailure;
            this.durationMillis = duration(replay, frames, actions);
        }

        private void begin() {
            startedAtNanos = System.nanoTime();
            applyFrame(frames.getFirst());
            showBlockMarker(frames.getFirst());
            frameIndex = 1;
            playDueActions(0L);
            showCombatStatus(0L);
            task = ServerCompatibility.get().supportsSimulation()
                    ? PlatformScheduler.repeatEntity(plugin, viewer, this::tickSafely, 1L, 1L)
                    : PlatformScheduler.repeatGlobal(plugin, this::tickSafely, 1L, 1L);
        }

        private void tickSafely() {
            if (closed) {
                return;
            }
            try {
                tick();
            } catch (RuntimeException | LinkageError exception) {
                plugin.getLogger().log(
                        Level.WARNING,
                        "Manual replay " + replay.replayId()
                                + " failed during playback",
                        exception
                );
                fail();
            }
        }

        private void tick() {
            if (!viewer.isOnline()
                    || viewer.getWorld() != transform.world
                    || !actor.isValid()
                    || (target != null && !target.isValid())) {
                fail();
                return;
            }

            long elapsedMillis =
                    (System.nanoTime() - startedAtNanos) / 1_000_000L;
            ManualReplay.Frame latest = null;
            while (frameIndex < frames.size()
                    && offset(frames.get(frameIndex).offsetMillis())
                    <= elapsedMillis) {
                latest = frames.get(frameIndex++);
                showBlockMarker(latest);
            }
            if (latest != null) {
                applyFrame(latest);
            }
            playDueActions(elapsedMillis);
            showCombatStatus(elapsedMillis);

            if (frameIndex >= frames.size()
                    && actionIndex >= actions.size()
                    && elapsedMillis >= durationMillis
                    + (miningTrail == null ? FINISH_GRACE_MILLIS : 1800L)) {
                close(true);
            }
        }

        private void showBlockMarker(ManualReplay.Frame frame) {
            if (miningTrail == null || frame.target() == null) return;
            if ("anchor".equals(replay.detector())) {
                miningTrail.showAnchor(transform.location(frame.target()));
                return;
            }
            ManualReplay.Frame ore = frames.getLast();
            if (frame == ore || !frame.target().equals(ore.target())) {
                miningTrail.show(transform.location(frame.target()), frame == ore);
            }
        }

        private void applyFrame(ManualReplay.Frame frame) {
            applySnapshot(actor, frame.actor());
            if (target != null && frame.target() != null) {
                applySnapshot(target, frame.target());
                target.setInvisible(false);
            } else if (target != null) {
                target.setInvisible(true);
            }
        }

        private void applySnapshot(ReplayEntity entity, ManualReplay.Snapshot snapshot) {
            if (snapshot != null) entity.apply(transform.location(snapshot), snapshot);
        }

        private void showCombatStatus(long elapsedMillis) {
            int hurtTime = lastHitOffset < 0L ? 0
                    : (int) Math.max(0L, HURT_TICKS - (elapsedMillis - lastHitOffset) / TICK_MILLIS);
            Component message = Component.empty();
            if (elapsedMillis <= actionStatusUntil && !actionStatus.isEmpty()) {
                message = Component.text(actionStatus,
                        "MISS".equals(actionStatus) ? NamedTextColor.RED : NamedTextColor.GREEN);
                if (target instanceof ReplayNpc) {
                    message = message.append(Component.text(" | hurtTime: " + hurtTime, NamedTextColor.GRAY));
                }
            }
            if (!message.equals(combatStatus)) {
                ActionBarPackets.send(viewer, message);
                combatStatus = message;
            }
        }

        private void playDueActions(long elapsedMillis) {
            while (actionIndex < actions.size()
                    && offset(actions.get(actionIndex).offsetMillis())
                    <= elapsedMillis) {
                playAction(actions.get(actionIndex++));
            }
        }

        private void playAction(ManualReplay.Action action) {
            ManualReplay.ActionType type = action.type();
            ManualReplay.ActionOutcome outcome = action.outcome();
            long actionOffset = offset(action.offsetMillis());

            if (type == ManualReplay.ActionType.SWING
                    || type == ManualReplay.ActionType.ATTACK) {
                swing(actionOffset);
            }

            if (type == ManualReplay.ActionType.HIT
                    && isReplayTarget(action.targetId())) {
                playHit(actionOffset, action.critical());
            } else if (type == ManualReplay.ActionType.ATTACK
                    && outcome == ManualReplay.ActionOutcome.MISS) {
                playMiss(actionOffset);
            } else if (type == ManualReplay.ActionType.ATTACK
                    && outcome == ManualReplay.ActionOutcome.HIT && target instanceof ReplayCrystal) {
                playAttackSound("strong");
                setActionStatus("HIT", actionOffset);
            }
        }

        private void swing(long actionOffset) {
            if (lastSwingOffset != Long.MIN_VALUE
                    && Math.abs(actionOffset - lastSwingOffset)
                    <= DUPLICATE_SWING_WINDOW_MILLIS) {
                return;
            }
            actor.swingMainHand();
            lastSwingOffset = actionOffset;
        }

        private boolean isReplayTarget(UUID actionTargetId) {
            return target != null
                    && (actionTargetId == null
                    || replay.targetId() == null
                    || replay.targetId().equals(actionTargetId));
        }

        private void playHit(long actionOffset, boolean critical) {
            target.hurt();
            lastHitOffset = actionOffset;
            playAttackSound(critical ? "crit" : "strong");
            setActionStatus(critical ? "CRIT" : "HIT", actionOffset);
            Location centre = target.getLocation().add(
                    0.0D, target.getHeight() * 0.55D, 0.0D);
            viewer.spawnParticle(
                    critical ? Particle.CRIT : Particle.DAMAGE_INDICATOR,
                    centre,
                    6,
                    0.25D,
                    0.4D,
                    0.25D,
                    0.05D
            );
        }

        private void playMiss(long actionOffset) {
            playAttackSound("nodamage");
            setActionStatus("MISS", actionOffset);
            Location end = actor.getEyeLocation();
            Vector direction = end.getDirection();
            if (direction.lengthSquared() > 1.0E-8D) {
                end.add(direction.normalize().multiply(2.75D));
            }
            viewer.spawnParticle(
                    Particle.SWEEP_ATTACK,
                    end,
                    1,
                    0.0D,
                    0.0D,
                    0.0D,
                    0.0D
            );
        }

        private void playAttackSound(String variant) {
            viewer.playSound(actor.getLocation(), "minecraft:entity.player.attack." + variant, 0.8F, 1.0F);
        }

        private void setActionStatus(String status, long actionOffset) {
            actionStatus = status;
            actionStatusUntil = actionOffset + FINISH_GRACE_MILLIS;
        }

        private void close(boolean invokeCallback) {
            if (closed) {
                return;
            }
            closed = true;
            ACTIVE.remove(viewerId, this);
            if (task != null) {
                task.cancel();
                task = null;
            }
            remove(viewer, plugin, target);
            remove(viewer, plugin, actor);
            if (miningTrail != null) miningTrail.close();
            if (viewer.isOnline() && !combatStatus.equals(Component.empty())) {
                ActionBarPackets.send(viewer, Component.empty());
            }
            if (invokeCallback) {
                invokeFinished(plugin, onFinished);
            }
        }

        private void fail() {
            close(false);
            invokeFinished(plugin, onFailure);
        }

        private static long duration(
                ManualReplay replay,
                List<ManualReplay.Frame> frames,
                List<ManualReplay.Action> actions
        ) {
            long lastFrame = frames.isEmpty()
                    ? 0L
                    : offset(frames.getLast().offsetMillis());
            long lastAction = actions.isEmpty()
                    ? 0L
                    : offset(actions.getLast().offsetMillis());
            // Some stored/remote replays can contain only an initial frame or
            // zeroed frame offsets. Their capture timestamps still describe
            // the real session length, so do not finish them after the 600 ms
            // grace period and immediately open the verdict GUI.
            long capturedDuration = Math.max(
                    0L,
                    replay.endedAt() - replay.capturedAt()
            );
            return Math.max(capturedDuration, Math.max(lastFrame, lastAction));
        }
    }

    static ItemStack decode(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return null;
        }
        try {
            return ItemStack.deserializeBytes(
                    Base64.getDecoder().decode(encoded));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static final class SceneTransform {

        private final World world;
        private final double anchorX;
        private final double anchorY;
        private final double anchorZ;
        private final double originX;
        private final double originY;
        private final double originZ;
        private final double sin;
        private final double cos;
        private final float yawOffset;

        private SceneTransform(
                World world,
                double anchorX,
                double anchorY,
                double anchorZ,
                ManualReplay.Snapshot origin,
                float yawOffset
        ) {
            this.world = world;
            this.anchorX = anchorX;
            this.anchorY = anchorY;
            this.anchorZ = anchorZ;
            this.originX = origin.x();
            this.originY = origin.y();
            this.originZ = origin.z();
            double radians = Math.toRadians(yawOffset);
            this.sin = Math.sin(radians);
            this.cos = Math.cos(radians);
            this.yawOffset = yawOffset;
        }

        private static SceneTransform create(
                Player viewer,
                ManualReplay.Snapshot origin,
                boolean alignToBlocks
        ) {
            Location eye = viewer.getLocation();
            Vector forward = eye.getDirection().setY(0.0D);
            if (forward.lengthSquared() < 1.0E-8D) {
                forward = new Vector(0.0D, 0.0D, 1.0D);
            } else {
                forward.normalize();
            }
            Location anchor = eye.clone().add(
                    forward.multiply(ANCHOR_DISTANCE));
            float yawOffset = MathUtil.wrapDegrees(eye.getYaw() - origin.yaw());
            if (alignToBlocks) yawOffset = Math.round(yawOffset / 90.0F) * 90.0F;
            return new SceneTransform(
                    eye.getWorld(),
                    anchor.getX(),
                    anchor.getY(),
                    anchor.getZ(),
                    origin,
                    yawOffset
            );
        }

        private Location location(ManualReplay.Snapshot snapshot) {
            double relativeX = snapshot.x() - originX;
            double relativeZ = snapshot.z() - originZ;
            double rotatedX = relativeX * cos - relativeZ * sin;
            double rotatedZ = relativeX * sin + relativeZ * cos;
            return new Location(
                    world,
                    anchorX + rotatedX,
                    anchorY + snapshot.y() - originY,
                    anchorZ + rotatedZ,
                    MathUtil.wrapDegrees(snapshot.yaw() + yawOffset),
                    Math.max(-90.0F, Math.min(90.0F, snapshot.pitch()))
            );
        }
    }
}

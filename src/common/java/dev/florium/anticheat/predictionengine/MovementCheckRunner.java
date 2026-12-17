package dev.florium.anticheat.predictionengine;

import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.compat.common.ServerCompatibility;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.events.PredictionCompleteEvent;
import dev.florium.anticheat.network.NetworkDiagnostics;
import dev.florium.anticheat.platform.AsyncScheduler;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

public final class MovementCheckRunner {
    private static final int MAX_FRAMES = 8;
    private static final long MAX_AGE_NANOS = 500_000_000L;
    private final PlayerProfile profile;
    private volatile boolean enabled;
    private volatile Pipeline pipeline;
    private boolean movedThisTick;
    private long confirmed, nextErrorReport;
    private SimulationResult lastResult = SimulationResult.unavailable("initializing");

    public MovementCheckRunner(PlayerProfile profile) { this.profile = profile; }

    public SimulationResult getLastResult() { return lastResult; }

    public void setEnabled(boolean configured) {
        enabled = configured && ServerCompatibility.get().supportsSimulation();
        if (!enabled) reset();
    }

    public boolean active() {
        return enabled && profile.isOnline() && CheckEvents.isRemoteEnabled();
    }

    public void reset() {
        var old = pipeline;
        pipeline = null;
        if (old != null) old.queue.close();
        movedThisTick = false;
        confirmed = 0;
        lastResult = SimulationResult.unavailable("reset");
    }

    private Pipeline current() {
        if (pipeline == null) pipeline = new Pipeline(profile.getPlayer());
        return pipeline;
    }

    private void update(Consumer<MovementSimulation> change) {
        if (!active()) return;
        var state = current();
        if (state.changes.size() >= 64) reset();
        else state.changes.add(change);
    }

    public void confirm(long sequence) { if (active()) confirmed = sequence; }
    public void impulse(long sequence, Vector value, boolean additive) {
        if (!active()) return;
        var copy = value.clone();
        update(state -> state.impulse(sequence, copy, additive));
    }
    public void startRocket(UUID id, int duration) { update(state -> state.startRocket(id, duration)); }
    public void stopRocket(UUID id) { update(state -> state.stopRocket(id)); }
    public void requestGlide() { update(MovementSimulation::requestGlide); }
    public void attack() { update(MovementSimulation::attack); }
    public void itemUse(double factor) { update(state -> state.itemUse(factor)); }
    public void piston(Vector direction) {
        if (!active()) return;
        var copy = direction.clone();
        update(state -> state.piston(copy));
    }

    /** Current packet support, or null when no reliable snapshot is available. */
    public Boolean movement(boolean position, boolean reportedGround, ClientVersion version) {
        if (!active()) return null;
        movedThisTick = true;
        return capture(profile.getFrom(), profile.getTo(), position, reportedGround, false, version);
    }

    public void tickEnd(ClientVersion version) {
        if (!active()) return;
        var state = pipeline;
        if (!movedThisTick && state != null && state.started)
            capture(profile.getTo(), profile.getTo(), false, false, true, version);
        movedThisTick = false;
    }

    private void failure(Throwable error) {
        reset();
        long now = System.currentTimeMillis();
        if (now >= nextErrorReport) {
            nextErrorReport = now + 30_000;
            NetworkDiagnostics.failure(profile.getPlayer(), "Player movement prediction failed", error);
        }
    }

    // All reads of the player, inventory, blocks and pending acknowledgements happen here.
    private Boolean capture(Location from, Location to, boolean position, boolean reportedGround,
                         boolean tickEnd, ClientVersion version) {
        try {
            var previous = pipeline;
            if (previous != null && previous.queue.closed()) reset();
            var state = current();
            Player player = state.player;
            if (state.outstanding >= MAX_FRAMES || player.isInsideVehicle() || player.isDead() || player.isSleeping()
                    || player.getGameMode() == GameMode.SPECTATOR || from == null || to == null
                    || from.getWorld() != to.getWorld() || to.getWorld() != player.getWorld()) {
                reset();
                return null;
            }
            if (!state.started && !position) return null;
            Location feet = state.started ? from : to;
            Vector actual = to.toVector().subtract(feet.toVector());
            if (actual.lengthSquared() > 32 * 32 || Math.abs(feet.getX()) > 3.0e7
                    || Math.abs(feet.getZ()) > 3.0e7 || Math.abs(feet.getY()) > 2.0e7) {
                reset();
                return null;
            }
            var input = profile.getMovementInputState().snapshot();
            boolean modern = version != null && version != ClientVersion.UNKNOWN
                    && version.isNewerThanOrEquals(ClientVersion.V_1_21_5);
            var bounds = player.getBoundingBox();
            double width = bounds.getWidthX();
            boolean gliding = player.isGliding();
            var chest = player.getInventory().getChestplate();
            double height = gliding ? width * 3 : bounds.getHeight();
            if (profile.isSneaking() && !player.isFlying()) height = Math.min(height, width * 2.5);
            var space = new CollisionResolver(feet, width, height, player.hasPotionEffect(PotionEffectType.WEAVING));
            var tick = new PredictionEngine(space, modern, to.getYaw(), to.getPitch());
            tick.reportedGround = reportedGround;
            tick.serverGliding = gliding;
            tick.read(player, input, profile.isSneaking(), modern && version.isNewerThanOrEquals(ClientVersion.V_1_21_11));
            if (!space.capture(feet.getWorld(), actual, tick.step)) {
                reset();
                return null;
            }
            String exemption = profile.getSyncState().pendingBlocks(confirmed, space.path(actual)) ? "pending-blocks" : null;
            var frame = new MovementSimulation.Frame(tick, input, actual, position, tickEnd,
                    player.isFlying() || player.getAllowFlight() && input.flying(),
                    chest != null && chest.getType() == Material.ELYTRA, profile.isSprinting(), player.isSprinting(),
                    tick.useFactor != 1 && player.getActiveItemRemainingTime() <= MovementSimulation.ITEM_TRANSITION_TICKS,
                    Math.max(profile.getTransactionPing(), player.getPing()), exemption, confirmed,
                    List.copyOf(state.changes));
            Location destination = to.clone();
            long created = System.nanoTime();
            Boolean contact = state.started && exemption == null ? space.supportedAt(actual) : null;
            state.changes.clear();
            state.started = true;
            state.outstanding++;
            state.queue.submit(() -> state.simulation.advance(frame),
                    result -> state.apply(destination, created, result));
            return contact;
        } catch (RuntimeException | LinkageError error) {
            failure(error);
            return null;
        }
    }

    // A reset retires the whole queue. An already running calculation owns only its old state.
    private final class Pipeline {
        final Player player;
        final MovementSimulation simulation = new MovementSimulation();
        final List<Consumer<MovementSimulation>> changes = new ArrayList<>();
        final PredictionQueue queue;
        boolean started;
        int outstanding;

        Pipeline(Player player) {
            this.player = player;
            var plugin = FloriumAC.getInstance();
            queue = new PredictionQueue(MAX_FRAMES, () -> pipeline == this && active(), AsyncScheduler::run,
                    (task, retired) -> plugin != null && PlatformScheduler.runEntity(plugin, player, task, retired),
                    MovementCheckRunner.this::failure);
        }

        void apply(Location destination, long created, SimulationResult result) {
            outstanding--;
            if (System.nanoTime() - created > MAX_AGE_NANOS || profile.getPlayer() != player || !player.isOnline()
                    || player.getWorld() != destination.getWorld() || player.isDead() || player.isSleeping()
                    || player.isInsideVehicle() || player.getGameMode() == GameMode.SPECTATOR) {
                reset();
                return;
            }
            lastResult = result;
            profile.run(new PredictionCompleteEvent(profile, result, destination));
        }
    }
}

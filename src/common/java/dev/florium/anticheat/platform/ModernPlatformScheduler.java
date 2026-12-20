package dev.florium.anticheat.platform;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Scheduler facade shared by Paper and Folia.
 *
 * <p>Folia has no server-wide "main thread". Code touching an entity must run
 * on that entity's scheduler, code touching blocks/world state must run on the
 * owning region, and coordination-only work belongs on the global scheduler.
 */
public final class ModernPlatformScheduler {

    static PlatformScheduler.Task wrap(ScheduledTask task) { return task == null ? null : task::cancel; }

    private static final Set<TrackedTask> TASKS = ConcurrentHashMap.newKeySet();
    private static volatile boolean stopping;

    private ModernPlatformScheduler() {
    }

    /** Re-enables scheduling after a previous disable/reload called {@link #cancelAll(Plugin)}. */
    public static synchronized void start() {
        stopping = false;
    }

    public static void runGlobal(Plugin plugin, Runnable action) {
        schedule(registration -> Bukkit.getGlobalRegionScheduler().run(
                plugin, task -> registration.runOnce(action)));
    }

    public static ScheduledTask runGlobalLater(
            Plugin plugin, Runnable action, long delayTicks
    ) {
        return schedule(registration -> Bukkit.getGlobalRegionScheduler().runDelayed(
                plugin, task -> registration.runOnce(action), normalizeDelay(delayTicks)));
    }

    public static ScheduledTask repeatGlobal(
            Plugin plugin, Runnable action, long initialDelayTicks, long periodTicks
    ) {
        return schedule(registration -> Bukkit.getGlobalRegionScheduler().runAtFixedRate(
                plugin,
                ignored -> guarded(action).run(),
                normalizeDelay(initialDelayTicks),
                Math.max(1L, periodTicks)));
    }

    public static void runEntity(Plugin plugin, Entity entity, Runnable action) {
        runEntity(plugin, entity, action, null);
    }

    /**
     * Schedules work on an entity and reports whether the task was accepted.
     * The retired callback is important for callers that own resources tied
     * to the scheduled action (for example a retained Netty buffer).
     */
    public static boolean runEntity(
            Plugin plugin,
            Entity entity,
            Runnable action,
            Runnable retired
    ) {
        if (entity == null) {
            return false;
        }
        return schedule(registration -> entity.getScheduler().run(
                plugin,
                task -> registration.runOnce(action),
                () -> {
                    registration.finish();
                    if (retired != null) guarded(retired).run();
                })) != null;
    }

    public static ScheduledTask runEntityLater(
            Plugin plugin, Entity entity, Runnable action, long delayTicks
    ) {
        if (entity == null) {
            return null;
        }
        return schedule(registration -> entity.getScheduler().runDelayed(
                plugin,
                scheduled -> registration.runOnce(action),
                registration::finish,
                normalizeDelay(delayTicks)));
    }

    public static ScheduledTask repeatEntity(
            Plugin plugin,
            Entity entity,
            Runnable action,
            long initialDelayTicks,
            long periodTicks
    ) {
        if (entity == null) {
            return null;
        }
        return schedule(registration -> entity.getScheduler().runAtFixedRate(
                plugin,
                ignored -> guarded(action).run(),
                registration::finish,
                normalizeDelay(initialDelayTicks),
                Math.max(1L, periodTicks)));
    }

    public static void runRegion(Plugin plugin, Location location, Runnable action) {
        if (location == null || location.getWorld() == null) {
            return;
        }
        schedule(registration -> Bukkit.getRegionScheduler().run(
                plugin, location, task -> registration.runOnce(action)));
    }

    public static ScheduledTask repeatRegion(
            Plugin plugin,
            Location location,
            Runnable action,
            long initialDelayTicks,
            long periodTicks
    ) {
        if (location == null || location.getWorld() == null) {
            return null;
        }
        return schedule(registration -> Bukkit.getRegionScheduler().runAtFixedRate(
                plugin,
                location,
                ignored -> guarded(action).run(),
                normalizeDelay(initialDelayTicks),
                Math.max(1L, periodTicks)));
    }

    public static ScheduledTask runAsync(
            Plugin plugin, Runnable action
    ) {
        return schedule(registration -> Bukkit.getAsyncScheduler().runNow(
                plugin, task -> registration.runOnce(action)));
    }

    public static ScheduledTask runAsyncLater(
            Plugin plugin, Runnable action, long delayTicks
    ) {
        return schedule(registration -> Bukkit.getAsyncScheduler().runDelayed(
                plugin,
                task -> registration.runOnce(action),
                Math.max(1L, delayTicks) * 50L,
                TimeUnit.MILLISECONDS));
    }

    public static ScheduledTask repeatAsync(
            Plugin plugin, Runnable action, long initialDelayTicks, long periodTicks
    ) {
        return schedule(registration -> Bukkit.getAsyncScheduler().runAtFixedRate(
                plugin,
                ignored -> guarded(action).run(),
                Math.max(1L, initialDelayTicks) * 50L,
                Math.max(1L, periodTicks) * 50L,
                TimeUnit.MILLISECONDS));
    }

    public static void runForSender(
            Plugin plugin, CommandSender sender, Runnable action
    ) {
        if (sender instanceof Entity entity) {
            runEntity(plugin, entity, action);
        } else {
            runGlobal(plugin, action);
        }
    }

    public static boolean isOwned(Entity entity) {
        return entity != null && Bukkit.isOwnedByCurrentRegion(entity);
    }

    public static boolean isOwned(Location location) {
        return location != null && location.getWorld() != null
                && Bukkit.isOwnedByCurrentRegion(location);
    }

    public static void cancelAll(Plugin plugin) {
        stopping = true;
        for (TrackedTask task : TASKS) {
            if (task.getOwningPlugin().equals(plugin)) {
                task.cancel();
            }
        }
        Bukkit.getGlobalRegionScheduler().cancelTasks(plugin);
        Bukkit.getAsyncScheduler().cancelTasks(plugin);
    }

    private static ScheduledTask schedule(Function<TrackedTask, ScheduledTask> factory) {
        if (stopping) return null;
        TrackedTask registration = new TrackedTask();
        ScheduledTask task = factory.apply(registration);
        if (task == null) return null;
        registration.bind(task);
        if (stopping) {
            registration.cancel();
            return null;
        }
        return registration;
    }

    /** Completion can run before the scheduler returns its handle. */
    static final class TrackedTask implements ScheduledTask {
        private ScheduledTask task;
        private boolean finished;

        synchronized void bind(ScheduledTask task) {
            this.task = task;
            if (!finished) TASKS.add(this);
        }

        synchronized void finish() {
            finished = true;
            TASKS.remove(this);
        }

        void runOnce(Runnable action) {
            try {
                if (!stopping) guarded(action).run();
            } finally {
                finish();
            }
        }

        @Override
    public Plugin getOwningPlugin() { return task.getOwningPlugin(); }
        @Override
    public boolean isRepeatingTask() { return task.isRepeatingTask(); }
        @Override
    public ExecutionState getExecutionState() { return task.getExecutionState(); }
        @Override
    public CancelledState cancel() {
            try {
                return task.cancel();
            } finally {
                finish();
            }
        }
    }

    private static Runnable guarded(Runnable action) {
        return () -> {
            if (stopping) return;
            try {
                action.run();
            } catch (Throwable throwable) {
                Bukkit.getLogger().log(java.util.logging.Level.SEVERE, "Florium scheduled task failed", throwable);
            }
        };
    }

    private static long normalizeDelay(long ticks) {
        return Math.max(1L, ticks);
    }
}

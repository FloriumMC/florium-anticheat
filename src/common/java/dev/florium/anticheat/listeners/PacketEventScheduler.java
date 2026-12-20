package dev.florium.anticheat.listeners;

import com.github.retrooper.packetevents.event.ProtocolPacketEvent;
import dev.florium.anticheat.platform.BatchingTaskQueue;
import dev.florium.anticheat.platform.PlatformScheduler;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Schedules cloned PacketEvents events without leaking their retained buffer. */
public final class PacketEventScheduler {

    private static final Map<UUID, BatchingTaskQueue> QUEUES = new ConcurrentHashMap<>();
    private static boolean stopping;

    public static synchronized void start() {
        stopping = false;
        dev.florium.anticheat.platform.ModernPlatformScheduler.start();
    }

    public static void retire(UUID playerId) {
        BatchingTaskQueue queue = QUEUES.remove(playerId);
        if (queue != null) queue.close();
    }

    /** Finish already received observations before Bukkit commits the player's action. */
    public static void beforeServerAction(Entity player) {
        BatchingTaskQueue queue = QUEUES.get(player.getUniqueId());
        if (queue != null && PlatformScheduler.isOwned(player)) queue.flushCurrent();
    }

    public static void shutdown() {
        List<BatchingTaskQueue> queues;
        synchronized (PacketEventScheduler.class) {
            stopping = true;
            queues = List.copyOf(QUEUES.values());
            QUEUES.clear();
        }
        queues.forEach(BatchingTaskQueue::close);
    }

    private PacketEventScheduler() {
    }

    static void runEntity(
            Plugin plugin,
            Entity entity,
            ProtocolPacketEvent event,
            Runnable handler
    ) {
        AtomicBoolean cleaned = new AtomicBoolean();
        Runnable cleanup = () -> {
            if (cleaned.compareAndSet(false, true)) {
                event.cleanUp();
            }
        };

        enqueue(plugin, entity, handler, cleanup);
    }

    static void enqueue(Plugin plugin, Entity entity, Runnable handler, Runnable cleanup) {
        if (plugin == null || !plugin.isEnabled() || entity == null) {
            cleanup.run();
            return;
        }

        UUID id = entity.getUniqueId();
        BatchingTaskQueue queue = queueFor(id, () -> new BatchingTaskQueue(128,
                (action, retired) -> schedule(plugin, entity, action, retired),
                failure -> plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "Queued packet handler failed", failure)));
        if (queue == null) cleanup.run();
        else queue.submit(() -> {
            if (entity instanceof org.bukkit.entity.Player player
                    && dev.florium.anticheat.player.Players.getProfile(player) == null) return;
            handler.run();
        }, cleanup);
    }

    private static boolean schedule(Plugin plugin, Entity entity, Runnable action, Runnable retired) {
        if (!plugin.isEnabled()) return false;
        try {
            return PlatformScheduler.runEntity(plugin, entity, action, retired);
        } catch (org.bukkit.plugin.IllegalPluginAccessException
                | java.util.concurrent.RejectedExecutionException failure) {
            // Bukkit may disable the plugin between the check and task registration.
            if (!plugin.isEnabled()) return false;
            throw failure;
        }
    }

    static synchronized BatchingTaskQueue queueFor(UUID id, Supplier<BatchingTaskQueue> factory) {
        // Share the lifecycle lock with shutdown so late Netty callbacks cannot
        // recreate queues after their retained buffers have been released.
        if (stopping) return null;
        // A player can be temporarily invalid during login/respawn. A retired
        // scheduler closes its batch, but must not disable future packets.
        return QUEUES.compute(id, (ignored, existing) ->
                existing == null || existing.isClosed() ? factory.get() : existing);
    }
}

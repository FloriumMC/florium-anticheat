package dev.florium.anticheat.network;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.handler.timeout.ReadTimeoutException;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.FileHandler;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

/** Observes transport errors without changing packet contents or connection decisions. */
public final class NetworkDiagnostics implements Listener {
    private static final String HANDLER = "florium-network-diagnostics";
    private static final Map<Channel, Trace> CHANNELS = new ConcurrentHashMap<>();
    private static final Map<UUID, Trace> PLAYERS = new ConcurrentHashMap<>();
    private static final Logger FILE_LOG = Logger.getAnonymousLogger();
    private static volatile JavaPlugin plugin;
    private static FileHandler file;
    private static volatile java.util.concurrent.ThreadPoolExecutor logWriter;
    private static java.util.concurrent.ScheduledExecutorService watchdog;
    private static dev.florium.anticheat.platform.PlatformScheduler.Task heartbeat;
    private static volatile long heartbeatAt, lastHeartbeatWarning;
    private static volatile Thread heartbeatThread;

    static { FILE_LOG.setUseParentHandlers(false); }

    public static void start(JavaPlugin owner) {
        plugin = owner;
        logWriter = new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
                java.util.concurrent.TimeUnit.MILLISECONDS, new java.util.concurrent.ArrayBlockingQueue<>(512),
                Thread.ofPlatform().daemon().name("Florium-Network-Log").factory(),
                new java.util.concurrent.ThreadPoolExecutor.DiscardPolicy());
        try {
            Files.createDirectories(owner.getDataFolder().toPath());
            file = new FileHandler(owner.getDataFolder().toPath().resolve("network-%g.log").toString(),
                    2 * 1024 * 1024, 3, true);
            file.setEncoding("UTF-8");
            file.setFormatter(new SimpleFormatter());
            FILE_LOG.addHandler(file);
        } catch (IOException | SecurityException failure) {
            owner.getLogger().log(Level.WARNING, "Could not open Florium network diagnostics", failure);
        }
        NetworkDiagnostics listener = new NetworkDiagnostics();
        owner.getServer().getPluginManager().registerEvents(listener, owner);
        for (Player player : Bukkit.getOnlinePlayers()) watch(player);
        heartbeatAt = System.nanoTime();
        lastHeartbeatWarning = 0L;
        heartbeat = dev.florium.anticheat.platform.PlatformScheduler.repeatGlobal(owner, () -> {
            heartbeatThread = Thread.currentThread();
            heartbeatAt = System.nanoTime();
        }, 1, 20);
        watchdog = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("Florium-Network-Watchdog").factory());
        watchdog.scheduleWithFixedDelay(NetworkDiagnostics::checkStalls, 1, 1,
                java.util.concurrent.TimeUnit.SECONDS);
    }

    private static void checkStalls() {
        if (plugin == null) return;
        long now = System.nanoTime();
        long limit = java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        long cooldown = java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        if (now - heartbeatAt > limit && now - lastHeartbeatWarning > cooldown) {
            lastHeartbeatWarning = now;
            record(Level.WARNING, "[network] server/global scheduler heartbeat stalled for "
                    + (now - heartbeatAt) / 1_000_000 + "ms" + stack(heartbeatThread), null);
        }
        for (Trace trace : CHANNELS.values()) {
            if (!trace.channel.isOpen()) continue;
            if (trace.probePending) {
                if (now - trace.probeAt > limit && now - trace.lastStallWarning > cooldown) {
                    trace.lastStallWarning = now;
                    record(Level.WARNING, trace.identity() + " Netty event loop stalled for "
                            + (now - trace.probeAt) / 1_000_000 + "ms" + trace.traffic()
                            + stack(trace.eventLoopThread), null);
                }
                continue;
            }
            trace.probeAt = now;
            trace.probePending = true;
            try {
                // An executor probe only: does not write a packet or hold network traffic.
                trace.channel.eventLoop().execute(() -> {
                    trace.eventLoopThread = Thread.currentThread();
                    trace.probePending = false;
                });
            } catch (java.util.concurrent.RejectedExecutionException stopped) {
                trace.probePending = false;
            }
        }
    }

    private static String stack(Thread thread) {
        if (thread == null) return "; thread not yet observed";
        StringBuilder text = new StringBuilder("; thread=").append(thread.getName())
                .append(" state=").append(thread.getState());
        for (StackTraceElement frame : thread.getStackTrace()) text.append("\n    at ").append(frame);
        return text.toString();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) { watch(event.getPlayer()); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onKick(PlayerKickEvent event) {
        Trace trace = PLAYERS.get(event.getPlayer().getUniqueId());
        if (trace != null && !event.isCancelled()) trace.disconnectPacket = true;
        record(Level.INFO, identity(event.getPlayer()) + " Bukkit kick; cancelled="
                + event.isCancelled() + "; reason=" + safe(event.getReason()), null);
    }

    private static void watch(Player player) {
        Channel channel = PlayerChannels.current(player.getUniqueId());
        if (channel != null) install(channel, player.getUniqueId(), player.getName());
    }

    static void install(Channel channel, UUID id, String name) {
        JavaPlugin owner = plugin;
        Runnable attach = () -> {
            if (owner == null || plugin != owner || !channel.isActive()) return;
            Trace trace = new Trace(channel, id, name);
            var previous = channel.pipeline().get(HANDLER);
            if (previous != null) channel.pipeline().remove(previous);
            if (channel.pipeline().get("packet_handler") != null) {
                channel.pipeline().addBefore("packet_handler", HANDLER, trace);
            } else channel.pipeline().addLast(HANDLER, trace);
            CHANNELS.put(channel, trace);
            PLAYERS.put(id, trace);
        };
        if (channel.eventLoop().inEventLoop()) attach.run();
        else {
            try { channel.eventLoop().execute(attach); }
            catch (java.util.concurrent.RejectedExecutionException ignored) { }
        }
    }

    public static void received(Object channel, PacketTypeCommon type) {
        Trace trace = CHANNELS.get(channel);
        if (trace != null) {
            trace.lastIn = type.toString();
            trace.lastInAt = System.nanoTime();
        }
    }

    public static void sent(Object channel, PacketTypeCommon type) {
        Trace trace = CHANNELS.get(channel);
        if (trace != null) {
            trace.lastOut = type.toString();
            trace.lastOutAt = System.nanoTime();
            if (type == PacketType.Play.Server.DISCONNECT) {
                trace.disconnectPacket = true;
                record(Level.INFO, trace.identity() + " server DISCONNECT packet", null);
            }
        }
    }

    public static void failure(Player player, String message, Throwable failure) {
        record(Level.WARNING, (player == null ? "[network]" : identity(player)) + " " + safe(message), failure);
    }

    private static String identity(Player player) {
        return "[network] " + player.getName() + " (" + player.getUniqueId() + ")";
    }

    private static void record(Level level, String message, Throwable failure) {
        var writer = logWriter;
        JavaPlugin owner = plugin;
        if (writer == null) return;
        // FileHandler and the console can block on storage. Never run them on Netty.
        // A bounded queue drops excess diagnostics rather than blocking gameplay.
        writer.execute(() -> {
            FILE_LOG.log(level, message, failure);
            if (owner != null) owner.getLogger().log(level, message, failure);
        });
    }

    private static String safe(String value) {
        if (value == null) return "<none>";
        return value.replaceAll("[\\p{Cntrl}]", " ").substring(0, Math.min(value.length(), 512));
    }

    public static void shutdown() {
        plugin = null;
        if (watchdog != null) { watchdog.shutdownNow(); watchdog = null; }
        if (heartbeat != null) { heartbeat.cancel(); heartbeat = null; }
        heartbeatThread = null;
        for (Trace trace : List.copyOf(CHANNELS.values())) {
            Runnable detach = () -> {
                if (trace.channel.pipeline().context(trace) != null) trace.channel.pipeline().remove(trace);
            };
            if (trace.channel.eventLoop().inEventLoop()) detach.run();
            else {
                try { trace.channel.eventLoop().execute(detach); }
                catch (java.util.concurrent.RejectedExecutionException ignored) { }
            }
        }
        CHANNELS.clear();
        PLAYERS.clear();
        var writer = logWriter;
        logWriter = null;
        if (writer != null) {
            writer.shutdown();
            try {
                if (!writer.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS)) writer.shutdownNow();
            } catch (InterruptedException interrupted) {
                writer.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        if (file != null) {
            FILE_LOG.removeHandler(file);
            file.close();
            file = null;
        }
    }

    private static final class Trace extends ChannelDuplexHandler {
        private final Channel channel;
        private final UUID id;
        private final String name;
        private volatile String lastIn = "none", lastOut = "none";
        private volatile long lastInAt = System.nanoTime(), lastOutAt = lastInAt;
        private volatile boolean disconnectPacket;
        private boolean closeReported;
        private volatile Thread eventLoopThread;
        private volatile boolean probePending;
        private long probeAt, lastStallWarning;

        private Trace(Channel channel, UUID id, String name) {
            this.channel = channel; this.id = id; this.name = name;
            this.eventLoopThread = Thread.currentThread();
        }

        private String identity() { return "[network] " + name + " (" + id + ")"; }
        private String traffic() {
            long now = System.nanoTime();
            return "; lastIn=" + lastIn + " " + (now - lastInAt) / 1_000_000 + "ms ago"
                    + "; lastOut=" + lastOut + " " + (now - lastOutAt) / 1_000_000 + "ms ago";
        }

        @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            if (cause instanceof ReadTimeoutException) {
                // Minecraft closes the channel synchronously when the timeout is forwarded.
                closeReported = true;
                record(Level.WARNING, identity() + " read timeout (ReadTimeoutException)" + traffic(), null);
            } else {
                record(Level.WARNING, identity() + " transport exception" + traffic(), cause);
            }
            ctx.fireExceptionCaught(cause);
        }

        @Override public void close(ChannelHandlerContext ctx, ChannelPromise promise) {
            if (!disconnectPacket && !closeReported) {
                closeReported = true;
                record(Level.WARNING, identity() + " local channel close without DISCONNECT" + traffic(),
                        new Throwable("Channel close origin"));
            }
            ctx.close(promise);
        }

        @Override public void channelInactive(ChannelHandlerContext ctx) {
            record(Level.INFO, identity() + " channel inactive; serverDisconnect=" + disconnectPacket + traffic(), null);
            CHANNELS.remove(channel, this);
            PLAYERS.remove(id, this);
            ctx.fireChannelInactive();
        }
    }
}

package dev.florium.anticheat.network.packets;

import io.github.retrooper.packetevents.bstats.bukkit.Metrics;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.util.concurrent.GenericFutureListener;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Owns vendor resources which PacketEvents.terminate() does not close. */
public final class PacketEventsLifecycle {
    private static final Set<Metrics> METRICS = ConcurrentHashMap.newKeySet();
    private static final Map<Channel, CloseRegistration> CLOSE_LISTENERS = new ConcurrentHashMap<>();
    private static boolean stopping;

    private PacketEventsLifecycle() {}

    public static void start() {
        synchronized (CLOSE_LISTENERS) {
            stopping = false;
        }
    }

    // Called by the build-time PacketEvents override immediately after construction.
    public static void trackMetrics(Object metrics) {
        synchronized (CLOSE_LISTENERS) {
            if (stopping) ((Metrics) metrics).shutdown();
            else METRICS.add((Metrics) metrics);
        }
    }

    /** Replaces the vendor's untracked closeFuture listener at build time. */
    public static ChannelFuture trackCloseListener(ChannelFuture future, GenericFutureListener<?> listener) {
        Channel channel = future.channel();
        synchronized (channel) {
            CloseRegistration registration = new CloseRegistration(future, (ChannelFutureListener) listener);
            CloseRegistration previous;
            synchronized (CLOSE_LISTENERS) {
                if (stopping) return future;
                previous = CLOSE_LISTENERS.put(channel, registration);
            }
            if (previous != null) previous.detach();
            try {
                return future.addListener(registration);
            } catch (RuntimeException | Error failure) {
                registration.detach();
                throw failure;
            }
        }
    }

    public static void shutdown() {
        List<CloseRegistration> listeners;
        List<Metrics> metrics;
        synchronized (CLOSE_LISTENERS) {
            stopping = true;
            listeners = List.copyOf(CLOSE_LISTENERS.values());
            metrics = List.copyOf(METRICS);
            METRICS.clear();
        }
        // Never hold the registry lock while acquiring a channel lock: initChannel
        // already holds that channel lock when it registers its close listener.
        for (CloseRegistration listener : listeners) listener.detach();
        for (Metrics metric : metrics) metric.shutdown();
    }

    private static final class CloseRegistration implements ChannelFutureListener {
        private final ChannelFuture future;
        private ChannelFutureListener listener;

        private CloseRegistration(ChannelFuture future, ChannelFutureListener listener) {
            this.future = future;
            this.listener = listener;
        }

        @Override
        public void operationComplete(ChannelFuture completed) throws Exception {
            synchronized (future.channel()) {
                try {
                    if (listener != null) listener.operationComplete(completed);
                } finally {
                    detach();
                }
            }
        }

        private void detach() {
            synchronized (future.channel()) {
                listener = null;
                future.removeListener(this);
                CLOSE_LISTENERS.remove(future.channel(), this);
            }
        }
    }
}

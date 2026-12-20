package dev.florium.anticheat.services;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import dev.florium.anticheat.compat.common.ServerCompatibility;
import dev.florium.anticheat.network.NetworkDiagnostics;
import dev.florium.anticheat.network.PlayerChannels;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.platform.VersionUtil;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import io.netty.channel.Channel;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Periodic wire-order fences confirm client state without delaying gameplay packets. */
public final class PlayerSyncService {
    private static volatile boolean stopping;
    private static final Set<Channel> scheduled = ConcurrentHashMap.newKeySet();
    private PlayerSyncService() {}
    public static long now() { return System.nanoTime() / 1_000_000L; }

    public static void start(Plugin plugin) {
        stopping = false;
        PlatformScheduler.repeatAsync(plugin, () -> {
            for (PlayerProfile profile : Players.all()) {
                if (profile.isOnline() && !profile.transactionBoot) sendTransaction(profile);
            }
        }, 1, 1);
    }

    /** Replays vanilla tracking for clients that were connected before the packet listener started. */
    public static void restoreOnlineViews(Plugin plugin, List<? extends Player> players) {
        for (Player target : players) {
            // Profile initialization is already queued for these players. Wait until it has run
            // before sending the packets that will populate each observer's new CWorld.
            PlatformScheduler.runEntityLater(plugin, target, () -> restoreTrackedPlayer(plugin, target), 2);
        }
    }

    @SuppressWarnings("deprecation") // Paper 1.16 exposes tracking through Player#getTrackedPlayers.
    private static void restoreTrackedPlayer(Plugin plugin, Player target) {
        if (stopping || !target.isOnline()) return;
        PlayerProfile targetProfile = Players.getProfile(target);
        if (targetProfile == null || targetProfile.getPlayer() != target) return;
        if (targetProfile.transactionBoot) startChecking(targetProfile);

        Set<Player> observers = ServerCompatibility.get().supportsSimulation()
                ? target.getTrackedBy() : target.getTrackedPlayers();
        for (Player observer : observers) {
            // Folia may assign the two players to different regions. Visibility and tracker
            // operations must run on a thread that owns both entities.
            if (observer == target || !PlatformScheduler.isOwned(observer) || !observer.canSee(target)) continue;
            PlayerProfile profile = Players.getProfile(observer);
            if (profile == null || profile.getPlayer() != observer
                    || profile.getSyncState().tracksPlayer(target.getEntityId())) continue;

            // Let the server send its real spawn, metadata and attributes through PacketEvents.
            // Releasing this plugin's visibility change leaves other plugins' hides intact.
            try {
                observer.hidePlayer(plugin, target);
            } finally {
                observer.showPlayer(plugin, target);
            }
        }
    }

    public static void startChecking(PlayerProfile profile) {
        profile.transactionBoot = false;
        sendTransaction(profile);
    }

    public static void sendTransaction(PlayerProfile profile) {
        if (stopping) return;
        Player player = profile.getPlayer();
        Channel channel = PlayerChannels.current(player.getUniqueId());
        if (channel == null) return;
        // A stalled event loop must not accumulate one task per server tick.
        if (!scheduled.add(channel)) return;
        Runnable pump = () -> {
            try {
                // A retained offline profile can already belong to a new connection.
                if (profile.getPlayer() == player) pump(profile, channel);
            } finally {
                scheduled.remove(channel);
            }
        };
        if (channel.eventLoop().inEventLoop()) pump.run();
        else {
            try { channel.eventLoop().execute(pump); }
            catch (java.util.concurrent.RejectedExecutionException failure) {
                scheduled.remove(channel);
                if (!stopping && channel.isOpen()) {
                    NetworkDiagnostics.failure(player, "transaction dispatch failed", failure);
                }
            }
        }
    }

    static void pump(PlayerProfile profile, Channel channel) {
        if (stopping || !profile.isOnline() || profile.transactionBoot || !channel.isActive()) return;
        var protocol = PacketEvents.getAPI().getProtocolManager();
        if (protocol.getChannel(profile.getPlayer().getUniqueId()) != channel) return;
        var user = protocol.getUser(channel);
        if (user == null || user.getChannel() != channel) return;
        var state = profile.getSyncState();
        state.expireUnsent(now());
        if (state.timedOut(now())) state.invalidateAcknowledgements();
        ClientVersion client = user.getClientVersion();
        boolean shortId = !VersionUtil.is1_17orAbove() || client == null
                || client.isOlderThan(ClientVersion.V_1_17);
        Integer id = state.reserve(now(), shortId);
        if (id == null) return;
        // The marker follows updates already written on this channel.
        // Several fences may be in flight, so high RTT never holds entity traffic.
        PacketWrapper<?> packet = VersionUtil.is1_17orAbove()
                ? new WrapperPlayServerPing(id)
                : VersionUtil.is1_12orAbove()
                ? new WrapperPlayServerWindowConfirmation(0, id.shortValue(), false)
                : new WrapperPlayServerKeepAlive(id);
        try {
            user.sendPacket(packet);
        } catch (RuntimeException failure) {
            state.failed(id);
            NetworkDiagnostics.failure(profile.getPlayer(), "transaction send failed", failure);
        }
    }

    public static void shutdown() {
        stopping = true;
        RecentBlockPlacements.clear();
        for (PlayerProfile profile : Players.all()) {
            profile.transactionBoot = true;
            profile.getSyncState().reset();
        }
    }
}

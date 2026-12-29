package dev.florium.anticheat.player;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.neural.NeuralCheckRegistry;
import dev.florium.anticheat.neural.NeuralRecording;
import dev.florium.anticheat.network.EntityCache;
import dev.florium.anticheat.neural.PassiveProfileArchive;
import dev.florium.anticheat.platform.LogUtils;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.services.AnimatedPunishService;
import dev.florium.anticheat.saas.SaasClient;
import dev.florium.anticheat.society.Society;
import dev.florium.anticheat.utils.MessageUtils;
import dev.florium.anticheat.utils.config.Translation;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class Players {

    private static final Map<UUID, PlayerProfile> profiles = new ConcurrentHashMap<>();

    private Players() {}

    public static Collection<PlayerProfile> all() {
        return Collections.unmodifiableCollection(profiles.values());
    }

    @Nullable
    public static PlayerProfile find(UUID playerId) {
        return profiles.get(playerId);
    }

    public static void init(Player player) {
        SaasClient.rosterChanged();
        Society.join(player);
        PlayerProfile profile = profiles.get(player.getUniqueId());
        if (profile != null) {
            profile.setOnline(false);
            profile.getSociety().clear();
            profile.getSyncState().reset();
            profile.getUseEntityCancellation().clear();
            profile.getLatencyTracker().reset();
            profile.getMovementCheckRunner().reset();
            profile.getMovementInputState().reset();
            profile.transactionBoot = true;
            profile.setPlayer(player);
            profile.setTo(player.getLocation());
            profile.setFrom(profile.getTo().clone());
            profile.setSneaking(false);
            profile.setSprinting(false);
            profile.getSyncState().creative(player.getGameMode() == org.bukkit.GameMode.CREATIVE);
            profile.setOnline(true);
            profile.reloadChecks();
            return;
        }
        profile = new PlayerProfile(player);
        profile.getSyncState().creative(player.getGameMode() == org.bukkit.GameMode.CREATIVE);
        profile.initChecks();
        profiles.put(player.getUniqueId(), profile);
        EntityCache.track(player);
    }

    public static void unload(Player player) {
        SaasClient.rosterChanged();
        NeuralRecording.stop(player.getUniqueId());
        NeuralCheckRegistry.boundary(player.getUniqueId());
        PlayerProfile profile = profiles.get(player.getUniqueId());
        if (profile != null) {
            profile.setExemptAtQuit(player.hasPermission("florium.admin"));
            AnimatedPunishService.onQuit(profile, player);
            profile.setOnline(false);
            profile.getSociety().clear();
            profile.getUseEntityCancellation().clear();
            profile.getCWorld().unload();
            profile.getLatencyTracker().reset();
            profile.getMovementCheckRunner().reset();
            profile.getMovementInputState().reset();
            profile.leaveTime = System.currentTimeMillis();
            PassiveProfileArchive.remember(profile);
            for (PlayerProfile spec : profile.spectators.toArray(PlayerProfile[]::new)) {
                spec.stopSpec();
                MessageUtils.sendPlayer(spec.getPlayer(), Translation.get("spec.left"));
            }
            profile.spectators.clear();

            if (profile.isSpectating()) {
                profile.stopSpec();
            }
        }
    }

    public static void shutdown() {
        try {
            for (PlayerProfile profile : profiles.values()) {
                profile.setOnline(false);
                PassiveProfileArchive.remember(profile);
                persistLogs(profile);
            }
        } finally {
            NeuralCheckRegistry.shutdown();
            profiles.clear();
        }
    }

    public static void evictOffline(long now) {
        profiles.forEach((id, profile) -> {
            if (!profile.isOnline() && now - profile.leaveTime > 350_000) {
                evict(id, profile);
            }
        });
    }

    private static void evict(UUID playerId, PlayerProfile profile) {
        if (profile.isOnline() || !profiles.remove(playerId, profile)) return;
        NeuralCheckRegistry.retire(playerId);
        EntityCache.untrack(profile.getPlayer().getEntityId());
        PassiveProfileArchive.remember(profile);
        // Log flushing touches the disk; keep it off the server/global tick thread.
        PlatformScheduler.runAsync(FloriumAC.getInstance(), () -> persistLogs(profile));
    }

    private static void persistLogs(PlayerProfile profile) {
        if (!profile.getLogs().isEmpty()) {
            final StringBuilder logBuilder = new StringBuilder();
            LogUtils.createLog(profile.getPlayer().getName());
            for (final String l : profile.getLogs()) logBuilder.append("\n").append(l);
            LogUtils.addLog(profile.getPlayer().getName(), logBuilder.toString());
            profile.getLogs().clear();
        }
    }

    @Nullable
    public static PlayerProfile getProfile(Player player) {
        PlayerProfile profile = profiles.get(player.getUniqueId());
        return profile != null && profile.isOnline() && profile.getPlayer() == player ? profile : null;
    }

    @Nullable
    public static PlayerProfile getProfileByName(String name) {
        for (PlayerProfile profile : profiles.values()) {
            if (profile.getPlayer().getName().equalsIgnoreCase(name)) {
                return profile;
            }
        }
        return null;
    }
}

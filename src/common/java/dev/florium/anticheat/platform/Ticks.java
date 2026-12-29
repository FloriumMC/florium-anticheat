package dev.florium.anticheat.platform;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.events.ServerTickEvent;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.services.PlayerSyncService;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

import java.util.function.BiConsumer;
import java.util.function.Predicate;

public final class Ticks {
    private static final System.Logger LOGGER = System.getLogger(Ticks.class.getName());
    public static volatile long tick;

    private Ticks() {}

    public static void init() {
        var plugin = FloriumAC.getInstance();
        // One scheduler task per tick on Paper. Folia still routes entity work to its owning region.
        BiConsumer<Player, Runnable> enqueue = (player, action) -> PlatformScheduler.runEntity(plugin, player, action);
        PlatformScheduler.repeatGlobal(plugin, () -> {
            var event = new ServerTickEvent(++tick);
            dispatch(Players.all(), event, PlatformScheduler::isOwned, enqueue);
            if (tick % 100 == 0) Players.evictOffline(System.currentTimeMillis());
        }, 1L, 1L);
    }

    static void dispatch(Iterable<PlayerProfile> profiles, ServerTickEvent event,
                         Predicate<Player> owned, BiConsumer<Player, Runnable> enqueue) {
        for (PlayerProfile profile : profiles) {
            if (!profile.isOnline()) continue;
            Player player = profile.getPlayer();
            try {
                if (owned.test(player)) tickPlayer(profile, player, event);
                else enqueue.accept(player, () -> tickPlayer(profile, player, event));
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.log(System.Logger.Level.ERROR, "Florium player tick failed", failure);
            }
        }
    }

    private static void tickPlayer(PlayerProfile profile, Player player, ServerTickEvent event) {
        // A scheduled region task may belong to a previous connection for the same UUID.
        if (!profile.isOnline() || profile.getPlayer() != player || !player.isOnline()) return;
        profile.getSyncState().serverTick(PlayerSyncService.now());
        profile.run(event);
        profile.getSociety().tick(event.tick);
        if (profile.isSpectating()) {
            var target = profile.getSpectateTarget();
            if (target != null && PlatformScheduler.isOwned(target) && player.getWorld() != target.getWorld()) {
                player.teleport(target);
            }
            if (player.getGameMode() != GameMode.SPECTATOR) player.setGameMode(GameMode.SPECTATOR);
        }
    }
}

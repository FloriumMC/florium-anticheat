package dev.florium.anticheat.platform;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.events.ServerTickEvent;
import dev.florium.anticheat.checks.neural.aim.AimMLCheck;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.services.PlayerSyncService;
import lombok.experimental.UtilityClass;
import org.bukkit.GameMode;

@UtilityClass
public class Ticks {
    public void init() {
        PlatformScheduler.repeatAsync(
                FloriumAC.getInstance(), Ticks::tick, 1L, 1L);
    }
    public long tick = 0;

    private void tick() {
        tick++;

        ServerTickEvent evt = new ServerTickEvent(tick);
        Players.all().forEach(profile -> {
            Runnable action = () -> {
                if (!profile.getPlayer().isOnline()) return;
                profile.getSyncState().serverTick(PlayerSyncService.now());
                profile.run(evt);
                AimMLCheck.endServerTick(profile);
                if (profile.isSpectating()) {
                    if (profile.getPlayer().getLocation().getWorld() != profile.getSpectateTarget().getLocation().getWorld()) {
                        profile.getPlayer().teleport(profile.getSpectateTarget());
                    }
                    if (profile.getPlayer().getGameMode() != GameMode.SPECTATOR) {
                        profile.getPlayer().setGameMode(GameMode.SPECTATOR);
                    }
                }
            };
            if (PlatformScheduler.isOwned(profile.getPlayer())) {
                try {
                    action.run();
                } catch (Throwable failure) {
                    FloriumAC.getInstance().getLogger().log(java.util.logging.Level.SEVERE,
                            "Florium player tick failed", failure);
                }
            } else PlatformScheduler.runEntity(FloriumAC.getInstance(), profile.getPlayer(), action);
        });

        if (tick % 100 == 0) {
            Players.evictOffline(System.currentTimeMillis());
        }
    }
}

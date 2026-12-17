package dev.florium.anticheat.checks;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.api.config.PluginConfig.*;
import dev.florium.anticheat.config.ConfigCache;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import org.bukkit.GameMode;
import org.bukkit.event.inventory.InventoryType;

import java.util.concurrent.ThreadLocalRandom;

public final class SuppressionEffects {
    private SuppressionEffects() {}

    public static void onFlag(PlayerProfile profile, int localCut, boolean neural, boolean localShuffle, String check) {
        if (ConfigCache.TEST) return;
        var policy = Checks.getPluginConfig().suppression();
        if (policy.mode() == Mode.OFF) return;
        if (policy.mode() == Mode.LOCAL) {
            if (neural) profile.processDamageCut();
            profile.damageCutter = Math.clamp(profile.damageCutter + localCut / 100.0f, 0f, 1f);
            if (localShuffle) schedule(profile, policy, Shuffle.HOTBAR, false);
            return;
        }
        if (!policy.checks().isEmpty() && !policy.checks().contains(check)) return;
        Stage stage = profile.suppression.flag(policy, System.currentTimeMillis());
        if (stage != null && (stage.shuffle() != Shuffle.NONE || stage.switchSlot()))
            schedule(profile, policy, stage.shuffle(), stage.switchSlot());
    }

    private static void schedule(PlayerProfile profile, Suppression policy, Shuffle shuffle, boolean switchSlot) {
        var player = profile.getPlayer();
        PlatformScheduler.runEntity(FloriumAC.getInstance(), player, () -> {
            if (!CheckEvents.isRemoteEnabled() || ConfigCache.TEST
                    || Checks.getPluginConfig().suppression() != policy
                    || !player.isOnline() || player.isDead() || Players.getProfile(player) != profile
                    || player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) return;
            if (FloriumAC.inventoryTop(player).getType() != InventoryType.CRAFTING
                    || !player.getItemOnCursor().getType().isAir()
                    || !profile.suppression.allowInventory(System.currentTimeMillis())) return;
            var inventory = player.getInventory();
            if (shuffle != Shuffle.NONE) {
                var storage = inventory.getStorageContents();
                SuppressionState.shuffle(storage, shuffle);
                inventory.setStorageContents(storage);
            }
            if (switchSlot) inventory.setHeldItemSlot((inventory.getHeldItemSlot() + ThreadLocalRandom.current().nextInt(1, 9)) % 9);
        });
    }

    public static double multiplier(PlayerProfile profile, long now, boolean outgoing) {
        if (profile == null || ConfigCache.TEST) return 1;
        var policy = Checks.getPluginConfig().suppression();
        if (policy.mode() == Mode.LOCAL)
            return outgoing ? Math.max(0.1, 1 - profile.damageCutter) : 1 + profile.damageCutter * 0.5;
        return profile.suppression.multiplier(policy, now, outgoing);
    }
}

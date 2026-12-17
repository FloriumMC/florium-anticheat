package dev.florium.anticheat.checks.neural.aim;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.saas.SaasClient.InferencePreview;
import dev.florium.anticheat.utils.MessageUtils;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class AimTrainingPreview {
    private record Subscription(CommandSender viewer, UUID target) { }
    private static final long ALERT_INTERVAL_MILLIS = 5_000;
    private static final ConcurrentHashMap<String, Subscription> viewers = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, Long> nextAlert = new ConcurrentHashMap<>();

    private AimTrainingPreview() { }

    public static void watch(CommandSender viewer, Player target) {
        viewers.put(key(viewer), new Subscription(viewer, target.getUniqueId()));
    }

    public static void watchAll(CommandSender viewer) {
        viewers.put(key(viewer), new Subscription(viewer, null));
    }

    public static void stop(CommandSender viewer) {
        viewers.remove(key(viewer));
    }

    public static void removePlayer(UUID playerId) {
        viewers.entrySet().removeIf(entry -> playerId.equals(entry.getValue().target)
                || entry.getKey().equals(playerId.toString()));
        nextAlert.remove(playerId);
    }

    static void clear() {
        viewers.clear();
        nextAlert.clear();
    }

    static boolean watching(UUID target) {
        return viewers.values().stream().anyMatch(subscription -> subscription.target == null || subscription.target.equals(target));
    }

    static void show(Player target, InferencePreview preview) {
        if (preview == null) return;
        var plugin = FloriumAC.getInstance();
        if (plugin == null || !plugin.isEnabled()) return;
        boolean marked = preview.probability() >= preview.threshold();
        boolean sendToGlobalViewers = marked && viewers.values().stream().anyMatch(subscription -> subscription.target == null)
                && allowAlert(target.getUniqueId(), System.currentTimeMillis());
        String scope = preview.pending() ? "candidate" : "active";
        if (!preview.heldOut()) scope += ", unvalidated";
        String message = String.format(Locale.US, "&7[Aim preview] &f%s &7%s &f%.1f%% &7/ %.1f%% (%s)",
                target.getName(), marked ? "CHEAT" : "LEGIT",
                100 * preview.probability(), 100 * preview.threshold(), scope);
        viewers.forEach((key, subscription) -> {
            if (target.getUniqueId().equals(subscription.target) || (subscription.target == null && sendToGlobalViewers)) {
                PlatformScheduler.runForSender(plugin, subscription.viewer, () -> {
                    if (viewers.get(key) == subscription && subscription.viewer.hasPermission(FloriumAC.permission)) {
                        subscription.viewer.sendMessage(MessageUtils.wrapColors(message));
                    }
                });
            }
        });
    }

    private static boolean allowAlert(UUID target, long now) {
        Long next = nextAlert.putIfAbsent(target, now + ALERT_INTERVAL_MILLIS);
        return next == null || (now >= next && nextAlert.replace(target, next, now + ALERT_INTERVAL_MILLIS));
    }

    private static String key(CommandSender viewer) {
        return viewer instanceof Player player ? player.getUniqueId().toString() : viewer.getName();
    }
}

package dev.florium.anticheat.neural;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.saas.SaasClient.InferencePreview;
import dev.florium.anticheat.utils.MessageUtils;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class TrainingPreview {
    private record Subscription(String detector, CommandSender viewer, UUID target) { }
    private record AlertKey(String detector, UUID target) { }
    private static final long ALERT_INTERVAL_MILLIS = 5_000;
    private static final ConcurrentHashMap<String, Subscription> viewers = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<AlertKey, Long> nextAlert = new ConcurrentHashMap<>();

    private TrainingPreview() { }

    public static void watch(String detector, CommandSender viewer, Player target) {
        viewers.put(key(viewer), new Subscription(detector, viewer, target.getUniqueId()));
    }

    public static void watchAll(String detector, CommandSender viewer) {
        viewers.put(key(viewer), new Subscription(detector, viewer, null));
    }

    public static void stop(CommandSender viewer) {
        viewers.remove(key(viewer));
    }

    public static void removePlayer(UUID playerId) {
        viewers.entrySet().removeIf(entry -> playerId.equals(entry.getValue().target)
                || entry.getKey().equals(playerId.toString()));
        nextAlert.keySet().removeIf(key -> key.target.equals(playerId));
    }

    public static void clear() {
        viewers.clear();
        nextAlert.clear();
    }

    public static boolean watching(String detector, UUID target) {
        return !viewers.isEmpty() && viewers.values().stream().anyMatch(subscription ->
                subscription.detector.equals(detector) && (subscription.target == null || subscription.target.equals(target)));
    }

    public static void show(String detector, Player target, InferencePreview preview) {
        if (preview == null || viewers.isEmpty()) return;
        var plugin = FloriumAC.getInstance();
        if (plugin == null || !plugin.isEnabled()) return;
        boolean marked = preview.probability() >= preview.threshold();
        boolean sendToGlobalViewers = marked && viewers.values().stream().anyMatch(subscription -> subscription.detector.equals(detector) && subscription.target == null)
                && allowAlert(new AlertKey(detector, target.getUniqueId()), System.currentTimeMillis());
        String scope = preview.pending() ? "candidate" : "active";
        if (!preview.heldOut()) scope += ", unvalidated";
        String message = String.format(Locale.US, "&7[%s preview] &f%s &7%s &f%.1f%% &7/ %.1f%% (%s)",
                detector, target.getName(), marked ? "CHEAT" : "LEGIT",
                100 * preview.probability(), 100 * preview.threshold(), scope);
        viewers.forEach((key, subscription) -> {
            if (!subscription.detector.equals(detector)) return;
            if (target.getUniqueId().equals(subscription.target) || (subscription.target == null && sendToGlobalViewers)) {
                PlatformScheduler.runForSender(plugin, subscription.viewer, () -> {
                    if (viewers.get(key) == subscription && subscription.viewer.hasPermission(FloriumAC.permission)) {
                        subscription.viewer.sendMessage(MessageUtils.wrapColors(message));
                    }
                });
            }
        });
    }

    private static boolean allowAlert(AlertKey target, long now) {
        Long next = nextAlert.putIfAbsent(target, now + ALERT_INTERVAL_MILLIS);
        return next == null || (now >= next && nextAlert.replace(target, next, now + ALERT_INTERVAL_MILLIS));
    }

    private static String key(CommandSender viewer) {
        return viewer instanceof Player player ? player.getUniqueId().toString() : viewer.getName();
    }
}

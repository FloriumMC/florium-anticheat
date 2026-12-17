package dev.florium.anticheat.neural;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.saas.SaasClient;
import dev.florium.anticheat.utils.MessageUtils;
import dev.florium.anticheat.utils.config.Translation;

import java.util.Map;
import java.util.stream.Collectors;

/** Shared staff and console notifications for all dataset recording sessions. */
public final class DatasetRecordingMessages {
    private static final System.Logger LOG = System.getLogger(DatasetRecordingMessages.class.getName());

    private DatasetRecordingMessages() { }

    public static void captured(String detector, String player, boolean cheat, int windows) {
        if (!milestone(windows)) return;
        String message = Translation.format("dataset-record", "type", cheat ? "cheat" : "legit",
                "player", displayName(player), "samples", String.valueOf(windows));
        publish(System.Logger.Level.INFO, detector, message);
    }

    public static void uploaded(String detector, String player, int submitted, SaasClient.DatasetSubmission result) {
        String key = result.discarded ? "dataset.upload-discarded"
                : result.pendingReview ? "dataset.upload-pending" : "dataset.upload-accepted";
        String reasons = result.rejectionReasons == null || result.rejectionReasons.isEmpty() ? ""
                : result.rejectionReasons.entrySet().stream()
                        .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry::getKey))
                        .limit(3)
                        .map(entry -> entry.getKey() + "=" + entry.getValue())
                        .collect(Collectors.joining(", ", " &8[&7", "&8]"));
        publish(System.Logger.Level.INFO, detector, Translation.format(key,
                "player", displayName(player), "submitted", String.valueOf(submitted),
                "accepted", String.valueOf(result.samples), "rejected", String.valueOf(result.rejectedSamples),
                "reasons", reasons));
    }

    public static void failed(String detector, String player, Throwable failure) {
        publish(System.Logger.Level.WARNING, detector, Translation.format("dataset.upload-failed",
                "player", displayName(player), "error", SaasClient.readableMessage(failure)));
    }

    static boolean milestone(int windows) {
        return windows == 1 || windows % 16 == 0;
    }

    private static void publish(System.Logger.Level level, String detector, String message) {
        String prefix = "%prefix% &d[" + detector + "]&r";
        String formatted = message.contains("%prefix%")
                ? message.replace("%prefix%", prefix) : prefix + " " + message;
        var plugin = FloriumAC.getInstance();
        if (plugin != null && plugin.isEnabled()) {
            MessageUtils.sendMessagesToAdmins(formatted);
        } else if (level == System.Logger.Level.WARNING) {
            LOG.log(level, "[" + detector + "] " + message.replace("%prefix% ", ""));
        }
    }

    private static String displayName(String player) {
        return player == null || player.isBlank() ? "unknown" : player;
    }
}

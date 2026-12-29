package dev.florium.anticheat.commands.impl;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;
import static dev.florium.anticheat.utils.config.Translation.format;
import static dev.florium.anticheat.utils.config.Translation.get;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.neural.NeuralCheckRegistry;
import dev.florium.anticheat.neural.NeuralRecording;
import dev.florium.anticheat.saas.SaasClient;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class DatasetCommand extends Command {

    public DatasetCommand() {
        super("dataset");
    }

    @Override
    public String getDescription() {
        return "Record legit or cheat dataset";
    }

    @Override
    public String getUsage() {
        return "/" + FloriumAC.command
                + " dataset <legit|cheat|off> <player|all> <check> [context] | "
                + "dataset <status|audit <check> [model]|clean <check> [model] [confirm]> | "
                + "dataset remove <check> <player> [confirm] | "
                + "dataset remove-session <check> <id> [confirm]";
    }

    @Override
    public int getMinArgs() {
        return 1;
    }

    @Override
    public int getMaxArgs() {
        return 4;
    }

    @Override
    public boolean onlyPlayerCanUse() {
        return false;
    }

    @Override
    public String getPermission() {
        return FloriumAC.permission;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender, String[] args) {
        String mode = args[0].toLowerCase(Locale.ROOT);
        if ("status".equals(mode) && args.length == 1) {
            showStatus(sender);
            return true;
        }
        if (List.of("audit", "clean", "remove", "remove-session").contains(mode)) {
            String detector = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "";
            if (NeuralCheckRegistry.find(detector) == null) {
                sender.sendMessage(wrapColors(format("dataset.invalid-check", "checks", String.join(", ", detectorIds()))));
                return true;
            }
            boolean confirm = args.length >= 3 && "confirm".equalsIgnoreCase(args[args.length - 1]);
            int count = args.length - (confirm ? 1 : 0);
            if (count > 3 || (confirm && "audit".equals(mode)) || (mode.startsWith("remove") && count != 3)) {
                sender.sendMessage(wrapColors(format("command.usage", "usage", getUsage())));
                return true;
            }
            if ("remove".equals(mode)) removePlayerDataset(sender, detector, args[2], confirm);
            else if ("remove-session".equals(mode)) removeDatasetSession(sender, detector, args[2], confirm);
            else {
                int model = 0;
                if (count == 3) {
                    try {
                        model = Integer.parseInt(args[2]);
                        if (model < 0) throw new NumberFormatException();
                    } catch (NumberFormatException invalid) {
                        sender.sendMessage(wrapColors(get("dataset.invalid-model")));
                        return true;
                    }
                }
                var operation = "audit".equals(mode) ? SaasClient.auditDataset(detector, model)
                        : SaasClient.cleanDataset(detector, model, confirm, SaasClient.DatasetActor.of(sender));
                operation.whenComplete((result, failure) -> showOperation(sender, result, failure));
            }
            return true;
        }
        if (!recordingMode(mode)) {
            sender.sendMessage(wrapColors(get("dataset.invalid-mode")));
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage(wrapColors(format(
                    "command.usage", "usage", getUsage())));
            return true;
        }
        String detector = args[2].toLowerCase(Locale.ROOT);
        if (NeuralCheckRegistry.find(detector) == null) {
            sender.sendMessage(wrapColors(format("dataset.invalid-check", "checks",
                    String.join(", ", detectorIds()))));
            return true;
        }

        Boolean cheat = "cheat".equals(mode)
                ? Boolean.TRUE
                : "legit".equals(mode) ? Boolean.FALSE : null;
        String context = args.length >= 4 ? args[3] : mode;
        if ("all".equalsIgnoreCase(args[1])
                || "*".equals(args[1])) {
            int count = 0;
            for (Player player : Bukkit.getOnlinePlayers()) {
                setRecording(sender, player, detector, cheat, context);
                count++;
            }
            sender.sendMessage(wrapColors(format("dataset.applied-all",
                    "mode", mode.toUpperCase(Locale.ROOT),
                    "check", detector,
                    "count", String.valueOf(count))));
            return true;
        }

        Player target = Bukkit.getPlayer(args[1]);
        if (target == null) {
            sender.sendMessage(wrapColors(get("common.player-not-found")));
            return true;
        }
        setRecording(sender, target, detector, cheat, context);
        sender.sendMessage(wrapColors(format(
                cheat == null ? "dataset.stopped" : "dataset.started",
                "mode", mode.toUpperCase(Locale.ROOT),
                "check", detector,
                "player", target.getName())));
        return true;
    }

    private static void setRecording(CommandSender sender, Player target, String detector, Boolean cheat, String context) {
        var actor = SaasClient.DatasetActor.of(sender);
        NeuralRecording.set(target.getUniqueId(), detector, cheat, context, target.getName(), actor);
        SaasClient.recordingAction(detector, target.getUniqueId(), target.getName(), cheat, context, actor)
                .whenComplete((result, failure) -> {
                    if (failure != null) SaasCommandSupport.sendFailure(sender, failure);
                });
    }

    private static boolean recordingMode(String mode) {
        return "legit".equals(mode) || "cheat".equals(mode) || "off".equals(mode);
    }

    private static List<String> detectorIds() {
        return NeuralCheckRegistry.all().stream().map(NeuralCheckRegistry.Definition::id).toList();
    }

    private static void showStatus(CommandSender sender) {
        sender.sendMessage(wrapColors("&d[Neural] &7Queued upload windows: "
                + NeuralRecording.queuedWindows()));
        for (var progress : NeuralRecording.progress()) {
            sender.sendMessage(wrapColors("&d[" + progress.detector() + "] &f" + progress.name()
                    + " &7captured=" + progress.captured() + ", uploaded=" + progress.uploaded() + ", queued=" + progress.queued()));
        }
        SaasClient.getDatasetStats().whenComplete((all, failure) -> {
            if (failure != null) {
                SaasCommandSupport.sendFailure(sender, failure);
                return;
            }
            all.forEach((detector, stats) -> showStats(sender, detector, stats));
        });
    }

    private static void showStats(CommandSender sender, String detector, SaasClient.DatasetStats stats) {
        SaasCommandSupport.send(sender, "&d[" + detector + "]");
        if (!stats.indexReady) {
            SaasCommandSupport.send(sender, "&eИндекс датасетов строится. Повторите status чуть позже.");
            return;
        }
        if (stats.refreshing) SaasCommandSupport.send(sender, "&7Индекс обновляется; показан последний готовый снимок.");
        if (stats.indexError != null) SaasCommandSupport.send(sender, "&cОшибка обновления индекса: " + stats.indexError);
        SaasCommandSupport.send(
                sender,
                format("dataset.status",
                        "legit", String.valueOf(stats.legit),
                        "cheat", String.valueOf(stats.cheats),
                        "total", String.valueOf(stats.total),
                        "legit_sessions", String.valueOf(stats.legitGroups),
                        "cheat_sessions", String.valueOf(stats.cheatGroups),
                        "legit_players", String.valueOf(stats.legitPlayers),
                        "cheat_players", String.valueOf(stats.cheatPlayers)));
        SaasCommandSupport.send(
                sender,
                format("dataset.recording-count", "count",
                        String.valueOf(NeuralRecording.activeCount(detector))));
    }

    private static void removePlayerDataset(CommandSender sender, String detector, String playerName, boolean confirm) {
        OfflinePlayer player = Bukkit.getOfflinePlayer(playerName);
        sender.sendMessage(wrapColors(get(confirm
                ? "dataset.quarantine-player" : "dataset.search-player")));
        SaasClient.removeDatasetPlayer(detector,
                        player.getUniqueId(), playerName, confirm, SaasClient.DatasetActor.of(sender))
                .whenComplete((result, failure) ->
                        showOperation(sender, result, failure));
    }

    private static void removeDatasetSession(CommandSender sender, String detector, String sessionId, boolean confirm) {
        sender.sendMessage(wrapColors(get(confirm
                ? "dataset.quarantine-session" : "dataset.search-session")));
        SaasClient.removeDatasetSession(detector, sessionId, confirm, SaasClient.DatasetActor.of(sender))
                .whenComplete((result, failure) ->
                        showOperation(sender, result, failure));
    }

    private static void showOperation(
            CommandSender sender,
            SaasClient.OperationResponse result,
            Throwable failure
    ) {
        if (failure != null) {
            SaasCommandSupport.sendFailure(sender, failure);
            return;
        }
        SaasCommandSupport.send(
                sender, ChatColor.YELLOW + result.message);
        if (result.refreshing && result.indexReady) SaasCommandSupport.send(sender,
                "&7Аудит обновляется; показан последний готовый результат.");
        if (result.indexError != null) SaasCommandSupport.send(sender, "&cОшибка индекса: " + result.indexError);
        if (result.details != null) {
            for (String detail : result.details) {
                SaasCommandSupport.send(
                        sender, ChatColor.GRAY + "  " + detail);
            }
        }
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, String[] args) {
        if (args.length == 1) {
            return Arrays.asList(
                    "legit", "cheat", "off",
                    "status", "audit", "clean", "remove",
                    "remove-session");
        }
        String mode = args[0].toLowerCase(Locale.ROOT);
        if (List.of("audit", "clean", "remove", "remove-session").contains(mode)) {
            if (args.length == 2) return detectorIds();
            if (args.length == 3 && mode.equals("remove"))
                return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
            if (args.length == 3 && (mode.equals("audit") || mode.equals("clean"))) {
                List<String> indices = new ArrayList<>();
                for (SaasClient.ModelInfo model : SaasClient.getCachedModels()) {
                    if (args[1].equalsIgnoreCase(model.detector)) indices.add(String.valueOf(model.index));
                }
                if (mode.equals("clean")) indices.add("confirm");
                return indices;
            }
            return args.length == 4 && !mode.equals("audit") ? List.of("confirm") : List.of();
        }
        if (args.length == 2
                && !"status".equalsIgnoreCase(args[0])) {
            List<String> players = new ArrayList<>();
            players.add("all");
            for (Player player : Bukkit.getOnlinePlayers()) {
                players.add(player.getName());
            }
            return players;
        }
        if (args.length == 3 && recordingMode(args[0].toLowerCase(Locale.ROOT))) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            return detectorIds().stream().filter(detector -> detector.startsWith(prefix)).toList();
        }
        if (args.length == 4 && NeuralCheckRegistry.find(args[2].toLowerCase(Locale.ROOT)) != null
                && ("legit".equalsIgnoreCase(args[0])
                || "cheat".equalsIgnoreCase(args[0]))) {
            return Arrays.asList(
                    "legit_pvp",
                    "cheat_smooth",
                    "cheat_snap",
                    "cheat_randomized");
        }
        return List.of();
    }
}

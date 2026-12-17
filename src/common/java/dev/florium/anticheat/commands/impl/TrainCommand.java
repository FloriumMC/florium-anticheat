package dev.florium.anticheat.commands.impl;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;
import static dev.florium.anticheat.utils.config.Translation.format;
import static dev.florium.anticheat.utils.config.Translation.get;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.api.neural.TrainingOptions;
import dev.florium.anticheat.checks.neural.aim.AimDatasetRecording;
import dev.florium.anticheat.checks.neural.aim.AimTrainingPreview;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.neural.NeuralCheckRegistry;
import dev.florium.anticheat.neural.NeuralRecording;
import dev.florium.anticheat.platform.AsyncScheduler;
import dev.florium.anticheat.saas.SaasClient;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

public final class TrainCommand extends Command {

    public TrainCommand() {
        super("train");
    }

    @Override
    public String getDescription() {
        return "Starts a SaaS model training";
    }

    @Override
    public String getUsage() {
        return "/" + FloriumAC.command
                + " train <" + String.join("|", detectorIds()) + "> <model-id> [retrain] [epochs|auto]"
                + " | train status [detector]"
                + " | train aim preview <player|all|off>";
    }

    @Override
    public int getMinArgs() {
        return 1;
    }

    @Override
    public int getMaxArgs() {
        return Integer.MAX_VALUE;
    }

    @Override
    public boolean onlyPlayerCanUse() {
        return false;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender, String[] args) {
        if (args.length == 3 && "aim".equalsIgnoreCase(args[0]) && "preview".equalsIgnoreCase(args[1])) {
            if ("off".equalsIgnoreCase(args[2])) {
                AimTrainingPreview.stop(sender);
                sender.sendMessage(wrapColors("&7Aim preview stopped."));
            } else if ("all".equalsIgnoreCase(args[2])) {
                AimTrainingPreview.watchAll(sender);
                sender.sendMessage(wrapColors("&7Aim preview shows suspicious attack windows for all players."));
            } else {
                var target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    sender.sendMessage(wrapColors("&cPlayer is offline: " + args[2]));
                } else {
                    AimTrainingPreview.watch(sender, target);
                    sender.sendMessage(wrapColors("&7Aim preview for &f" + target.getName() + "&7. Scores appear after attack windows."));
                }
            }
            return true;
        }
        TrainingOptions options;
        try {
            options = TrainingOptions.parse(args, TrainCommand::isDetector);
        } catch (NumberFormatException exception) {
            sender.sendMessage(wrapColors(get("train.invalid-number")));
            return true;
        } catch (IllegalArgumentException exception) {
            sender.sendMessage(wrapColors("epochs".equals(exception.getMessage())
                    ? get("train.invalid-epochs")
                    : format("command.usage", "usage", getUsage())));
            return true;
        }
        if (options.status()) {
            SaasClient.training(options.detector(), null)
                    .whenComplete((states, failure) -> showAll(sender, states, failure));
            return true;
        }

        long activeRecordings = "aim".equals(options.detector()) ? AimDatasetRecording.activeCount()
                : NeuralRecording.activeCount(options.detector());
        if (activeRecordings > 0) {
            sender.sendMessage(wrapColors(format("train.recording-active",
                    "count", String.valueOf(activeRecordings))));
            return true;
        }

        sender.sendMessage(wrapColors(get("train.flushing")));
        flushSelected(sender, options.detector())
                .thenCompose(ignored -> SaasClient.training(
                        options.detector(), options.epochs(), options.model(), options.retrain()))
                .whenComplete((status, failure) -> {
                    showAll(sender, status, failure);
                    if (failure == null) {
                        for (SaasClient.TrainingStatus state : status) {
                            if (state.active) {
                                followTraining(sender, state, 0);
                            }
                        }
                    }
                });
        return true;
    }

    private static CompletableFuture<Void> flushSelected(CommandSender sender, String detector) {
        if ("aim".equals(detector)) {
            return AimDatasetRecording.flush()
                .thenCompose(flush -> {
                    if (flush.pendingReview()) {
                        return java.util.concurrent.CompletableFuture
                                .failedFuture(new IllegalStateException(
                                get("train.pending-review")));
                    }
                    if (flush.submitted() > 0) {
                        SaasCommandSupport.send(
                                sender,
                                format("train.uploaded",
                                        "accepted", String.valueOf(flush.accepted()),
                                        "submitted", String.valueOf(flush.submitted()),
                                        "rejected", String.valueOf(flush.rejected())));
                    }
                    return CompletableFuture.<Void>completedFuture(null);
                });
        }
        return NeuralRecording.flush(detector).thenAccept(pending -> {
            if (pending) throw new IllegalStateException(get("train.pending-review"));
        });
    }

    private static boolean isDetector(String value) {
        return detectorIds().stream().anyMatch(id -> id.equalsIgnoreCase(value));
    }

    private static List<String> detectorIds() {
        return NeuralCheckRegistry.all().stream().map(NeuralCheckRegistry.Definition::id).toList();
    }

    private static void showAll(CommandSender sender, List<SaasClient.TrainingStatus> states, Throwable failure) {
        if (failure != null) { SaasCommandSupport.sendFailure(sender, failure); return; }
        for (SaasClient.TrainingStatus state : states) {
            SaasCommandSupport.send(sender, "&7[" + state.detector + "]");
            showStatus(sender, state, null);
        }
    }

    private static void followTraining(CommandSender sender, SaasClient.TrainingStatus previous, int failures) {
        try {
            AsyncScheduler.later(() -> {
                SaasClient.training(previous.detector, null).whenComplete((states, failure) -> {
                    if (failure != null) {
                        if (failures < 2) followTraining(sender, previous, failures + 1);
                        else SaasCommandSupport.sendFailure(sender, failure);
                        return;
                    }
                    if (states.isEmpty()) return;
                    SaasClient.TrainingStatus current = states.getFirst();
                    if (current.startedAt != previous.startedAt) return;
                    if (!current.active || current.completedEpochs != previous.completedEpochs) {
                        showStatus(sender, current, null);
                    }
                    if (current.active) followTraining(sender, current, 0);
                });
            }, 2, TimeUnit.SECONDS);
        } catch (RejectedExecutionException shutdown) {
            // Plugin shutdown ends the chat subscription.
        }
    }

    private static void showStatus(
            CommandSender sender,
            SaasClient.TrainingStatus status,
            Throwable failure
    ) {
        if (failure != null) {
            SaasCommandSupport.sendFailure(sender, failure);
            return;
        }
        String progress = status.maximumEpochs > 0
                ? status.completedEpochs + "/" + status.maximumEpochs
                : String.valueOf(status.completedEpochs);
        String[] lines = status.message.split("\\R");
        SaasCommandSupport.send(
                sender,
                format(status.active ? "train.status-active" : "train.status-idle",
                        "stage", status.stage,
                        "model", String.valueOf(status.modelIndex),
                        "model_name", status.modelName,
                        "progress", progress,
                        "message", lines.length == 0 ? "" : lines[0]));
        for (int index = 1; index < lines.length; index++) {
            SaasCommandSupport.send(sender, "&7" + lines[index]);
        }
    }

    public static void shutdown() {
        // Training belongs to the SaaS process and survives plugin shutdown.
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, String[] args) {
        List<String> suggestions;
        if (args.length == 1) suggestions = java.util.stream.Stream.concat(detectorIds().stream(),
                java.util.stream.Stream.of("status")).toList();
        else if (args.length == 2 && "aim".equalsIgnoreCase(args[0])) suggestions = List.of("default", "status", "preview");
        else if (args.length == 2 && isDetector(args[0])) suggestions = List.of("default", "status");
        else if (args.length == 2 && "status".equalsIgnoreCase(args[0])) suggestions = detectorIds();
        else if (args.length == 3 && "aim".equalsIgnoreCase(args[0]) && "preview".equalsIgnoreCase(args[1]))
            suggestions = java.util.stream.Stream.concat(java.util.stream.Stream.of("all", "off"),
                    Bukkit.getOnlinePlayers().stream().map(org.bukkit.entity.Player::getName)).toList();
        else if (args.length >= 3 && isDetector(args[0])) {
            String[] completed = Arrays.copyOf(args, args.length - 1);
            try {
                TrainingOptions options = TrainingOptions.parse(completed, TrainCommand::isDetector);
                if (options.status()) return List.of();
                int enteredOptions = completed.length - TrainingOptions.modelEnd(completed);
                boolean epochsSpecified = enteredOptions > (options.retrain() ? 1 : 0);
                suggestions = new java.util.ArrayList<>();
                if (!options.retrain()) suggestions.add("retrain");
                if (!epochsSpecified) suggestions.addAll(List.of("auto", "25", "50", "100"));
            } catch (IllegalArgumentException incomplete) {
                return List.of();
            }
        }
        else return List.of();
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        return suggestions.stream().filter(value -> value.startsWith(prefix)).toList();
    }
}

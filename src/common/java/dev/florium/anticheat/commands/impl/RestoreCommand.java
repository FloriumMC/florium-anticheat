package dev.florium.anticheat.commands.impl;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;
import static dev.florium.anticheat.utils.config.Translation.format;
import static dev.florium.anticheat.utils.config.Translation.get;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.neural.NeuralCheckRegistry;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Locale;

public class RestoreCommand extends Command {
    public RestoreCommand() {
        super("restore");
    }

    @Override
    public String getDescription() {
        return "Upload recent neural samples as legit or cheat";
    }

    @Override
    public String getUsage() {
        return "/" + FloriumAC.command + " restore <cheat|legit> <player> <check>";
    }

    @Override
    public int getMinArgs() {
        return 3;
    }

    @Override
    public int getMaxArgs() {
        return 3;
    }

    @Override
    public boolean onlyPlayerCanUse() {
        return false;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, String[] args) {
        if (args.length != getMinArgs()) {
            sender.sendMessage(wrapColors(format(
                    "command.usage", "usage", getUsage())));
            return true;
        }
        boolean cheat = "cheat".equalsIgnoreCase(args[0]);
        if (!cheat && !"legit".equalsIgnoreCase(args[0])) {
            sender.sendMessage(wrapColors(get("restore.invalid-mode", "%prefix% &cUse cheat or legit.")));
            return true;
        }
        String component = args[2].toLowerCase(Locale.ROOT);
        try { NeuralCheckRegistry.require(component); }
        catch (IllegalArgumentException unknown) {
            sender.sendMessage(wrapColors(get("restore.invalid-component", "%prefix% &cUnknown neural check. Available: %components%")
                    .replace("%components%", String.join(", ", NeuralCheckRegistry.all().stream().map(NeuralCheckRegistry.Definition::id).toList()))));
            return true;
        }
        PlayerProfile profile = Players.getProfileByName(args[1]);
        if (profile == null) {
            sender.sendMessage(wrapColors(get("common.player-not-found")));
            return true;
        }
        String playerName = profile.getPlayer().getName();
        NeuralCheckRegistry.restore(profile, component, cheat).whenComplete((result, failure) -> {
            if (failure != null) {
                SaasCommandSupport.sendFailure(sender, failure);
                return;
            }
            String key = result.pendingReview() ? "restore.pending-review" : "restore.uploaded";
            String fallback = "%prefix% &7%player% (%mode%): %accepted%/%submitted% windows, rejected=%rejected%"
                    + (result.pendingReview() ? "; pending review" : "; uploaded");
            SaasCommandSupport.send(sender, "&7[" + component + "] " + get(key, fallback)
                    .replace("%player%", playerName).replace("%mode%", cheat ? "cheat" : "legit")
                    .replace("%component%", component).replace("%accepted%", String.valueOf(result.accepted()))
                    .replace("%submitted%", String.valueOf(result.submitted())).replace("%rejected%", String.valueOf(result.rejected())));
        });
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return List.of("cheat", "legit").stream()
                    .filter(mode -> mode.startsWith(prefix)).toList();
        } else if (args.length == 2) return null;
        else if (args.length == 3) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            return NeuralCheckRegistry.all().stream().map(NeuralCheckRegistry.Definition::id).filter(id -> id.startsWith(prefix)).toList();
        }
        return List.of();
    }
}

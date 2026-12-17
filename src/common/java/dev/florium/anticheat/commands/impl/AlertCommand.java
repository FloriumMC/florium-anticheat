package dev.florium.anticheat.commands.impl;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;

import com.google.common.collect.ImmutableList;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.utils.config.Translation;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public final class AlertCommand extends Command {
    public AlertCommand() {
        super("alert");
    }

    public static boolean consoleEnabled = true;

    @Override
    public String getDescription() {
        return "Toggle the alerts";
    }

    @Override
    public int getMinArgs() {
        return 0;
    }

    @Override
    public int getMaxArgs() {
        return 0;
    }

    @Override
    public boolean onlyPlayerCanUse() {
        return false;
    }

    @Override
    public String getPermission() {
        return FloriumAC.permissionStaff;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, String[] args) {
        if (sender instanceof ConsoleCommandSender) {
            consoleEnabled = !consoleEnabled;
            sender.sendMessage(wrapColors(consoleEnabled ? Translation.get("alerts-on") : Translation.get("alerts-off")));
            return true;
        }
        Player player = (Player) sender;
        PlayerProfile profile = Players.getProfile(player);
        if (profile == null) {
            sender.sendMessage(wrapColors(
                    Translation.get("common.profile-not-initialized")));
            return true;
        }
        sender.sendMessage(wrapColors(profile.toggleAlerts() ? Translation.get("alerts-on") : Translation.get("alerts-off")));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        return ImmutableList.of(); // return empty list
    }
}

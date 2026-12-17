package dev.florium.anticheat.commands.impl;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;
import static dev.florium.anticheat.utils.config.Translation.get;

import com.google.common.collect.ImmutableList;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public final class InfoCommand extends Command {
    public InfoCommand() {
        super("info");
    }

    @Override
    public String getDescription() {
        return "Get info about a player";
    }

    @Override
    public String getUsage() {
        return "/" + FloriumAC.command + " " + getName() + " <player>";
    }

    @Override
    public int getMinArgs() {
        return 1;
    }

    @Override
    public int getMaxArgs() {
        return 1;
    }

    @Override
    public boolean onlyPlayerCanUse() {
        return false;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, String[] args) {
        PlayerProfile playerProfile = Players.getProfileByName(args[0]);
        if (playerProfile == null) {
            sender.sendMessage(wrapColors(get("common.player-not-found")));
            return true;
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) return null;
        return ImmutableList.of(); // return empty list
    }
}
